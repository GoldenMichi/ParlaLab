/*
 * Evaluación fonética sin conexión, sobre PocketSphinx.
 *
 * 1. Alinea la grabación con la pronunciación esperada (alineación forzada).
 * 2. En el tramo de cada sonido compara, en su mismo contexto, qué tan bien
 *    explica el audio el sonido esperado y cada uno de los demás sonidos del inglés.
 *
 * La interpretación (puntuaciones, sustituciones, acento) está en PhoneticScorer.kt.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <pocketsphinx.h>
#include "pocketsphinx_internal.h"
#include "ps_alignment_internal.h"
#include "phonetic.h"

struct phonetic_s {
    ps_config_t *config;
    ps_decoder_t *ps;
};

typedef struct { char *data; size_t len, cap; int failed; } text_t;

static void put(text_t *t, const char *s)
{
    size_t n = strlen(s);
    if (t->failed) return;
    if (t->len + n + 1 > t->cap) {
        size_t cap = (t->cap ? t->cap * 2 : 4096) + n;
        char *grown = realloc(t->data, cap);
        if (grown == NULL) { t->failed = 1; return; }
        t->data = grown;
        t->cap = cap;
    }
    memcpy(t->data + t->len, s, n + 1);
    t->len += n;
}

phonetic_t *phonetic_open(const char *model_dir)
{
    phonetic_t *p = calloc(1, sizeof(*p));
    if (p == NULL) return NULL;
    err_set_loglevel(ERR_FATAL);
    p->config = ps_config_init(NULL);
    ps_config_set_str(p->config, "hmm", model_dir);
    ps_config_set_str(p->config, "dict", NULL);
    ps_config_set_str(p->config, "lm", NULL);
    /* Todos los sonidos se puntúan en cada instante: hacen falta para comparar. */
    ps_config_set_bool(p->config, "compallsen", 1);
    ps_config_set_str(p->config, "cmn", "batch");
    ps_config_set_bool(p->config, "bestpath", 0);
    ps_config_set_float(p->config, "beam", 1e-80);
    ps_config_set_float(p->config, "pbeam", 1e-80);
    ps_config_set_float(p->config, "wbeam", 1e-60);
    p->ps = ps_init(p->config);
    if (p->ps == NULL) { phonetic_close(p); return NULL; }
    return p;
}

void phonetic_close(phonetic_t *p)
{
    if (p == NULL) return;
    if (p->ps) ps_free(p->ps);
    if (p->config) ps_config_free(p->config);
    free(p);
}

static int decode(ps_decoder_t *ps, const int16 *pcm, size_t n)
{
    if (ps_start_utt(ps) < 0) return -1;
    if (ps_process_raw(ps, pcm, n, FALSE, TRUE) < 0) { ps_end_utt(ps); return -1; }
    return ps_end_utt(ps);
}

/* Mejor reparto de los T instantes entre los 3 estados del sonido. Más alto es mejor. */
static double fit(const int16 *scores, int n_sen, int first, int frames, const uint16 *senones)
{
    double s0 = 0, s1 = -1e30, s2 = -1e30;
    int t;
    for (t = first; t < first + frames; t++) {
        const int16 *row = scores + (size_t)t * n_sen;
        double a = -row[senones[0]], b = -row[senones[1]], c = -row[senones[2]];
        double n2 = (s1 > s2 ? s1 : s2) + c;
        double n1 = (t == first ? -1e30 : (s0 > s1 ? s0 : s1)) + b;
        s2 = t == first ? -1e30 : n2;
        s1 = n1;
        s0 += a;
    }
    if (frames < 3) return (s0 > s1 ? s0 : s1) / frames;
    return s2 / frames;
}

static int16 *score_frames(acmod_t *acmod, const int16 *pcm, size_t n, int n_sen, int *out_frames)
{
    const int16 *audio = pcm;
    size_t left = n;
    int frames = 0, cap = (int)(n / 160) + 16;
    int16 *all = malloc((size_t)cap * n_sen * sizeof(int16));
    if (all == NULL) return NULL;
    acmod_set_grow(acmod, TRUE);
    acmod_start_utt(acmod);
    acmod_process_raw(acmod, &audio, &left, TRUE);
    acmod_end_utt(acmod);
    while (acmod->n_feat_frame > 0 && frames < cap) {
        const int16 *senscr = acmod_score(acmod, NULL);
        if (senscr == NULL) break;
        memcpy(all + (size_t)frames * n_sen, senscr, n_sen * sizeof(int16));
        frames++;
        if (acmod_advance(acmod) < 0) break;
    }
    *out_frames = frames;
    return all;
}

/*
 * lexicon: una línea por palabra de la frase, "id<TAB>PRON" con PRON separada por
 *          espacios; las variantes repiten el id. words: los id en orden.
 * Devuelve texto que se libera con free(), o NULL si la frase no encaja con el audio:
 *   F <instantes>
 *   W <id> <inicio> <duración>
 *   P <sonido> <inicio> <duración> <sonido>=<ajuste> ...
 */
char *phonetic_assess(phonetic_t *p, const int16_t *pcm, size_t n, const char *lexicon, const char *words)
{
    ps_decoder_t *ps = p->ps;
    acmod_t *acmod = ps->acmod;
    bin_mdef_t *mdef = acmod->mdef;
    int n_sen = bin_mdef_n_sen(mdef), n_ci = bin_mdef_n_ciphone(mdef), frames = 0, q;
    text_t out = {0};
    char line[512], *copy, *row, *save = NULL;
    int16 *scores = NULL;
    ps_alignment_t *al;
    ps_alignment_iter_t *w;
    int *cis = NULL, n_ph = 0, i;

    /* Las búsquedas de la frase anterior apuntan al diccionario que se va a cambiar. */
    ps_remove_search(ps, "_state_align");
    ps_remove_search(ps, "_align");
    /* Diccionario nuevo en cada frase: solo contiene lo que se va a evaluar. */
    if (ps_load_dict(ps, NULL, NULL, NULL) < 0) return NULL;
    if ((copy = strdup(lexicon)) == NULL) return NULL;
    for (row = strtok_r(copy, "\n", &save); row; row = strtok_r(NULL, "\n", &save)) {
        char *tab = strchr(row, '\t'), name[96];
        int variant = 1;
        if (tab == NULL) continue;
        *tab = 0;
        snprintf(name, sizeof name, "%s", row);
        while (dict_wordid(ps->dict, name) != BAD_S3WID) snprintf(name, sizeof name, "%s(%d)", row, ++variant);
        if (ps_add_word(ps, name, tab + 1, FALSE) < 0) { free(copy); return NULL; }
    }
    free(copy);

    if (ps_set_align_text(ps, words) < 0) return NULL;
    if (decode(ps, pcm, n) < 0 || ps_get_hyp(ps, NULL) == NULL) return NULL;
    if (ps_set_alignment(ps, NULL) < 0) return NULL;
    if (decode(ps, pcm, n) < 0 || (al = ps_get_alignment(ps)) == NULL) return NULL;

    if ((scores = score_frames(acmod, pcm, n, n_sen, &frames)) == NULL) return NULL;
    snprintf(line, sizeof line, "F %d\n", frames);
    put(&out, line);

    n_ph = ps_alignment_n_phones(al);
    cis = malloc(sizeof(int) * (n_ph + 2));
    if (cis == NULL) { free(scores); return NULL; }
    for (i = 0; i < n_ph; i++) cis[i] = al->sseq.seq[i].id.pid.cipid;

    i = 0;
    for (w = ps_alignment_words(al); w; w = ps_alignment_iter_next(w)) {
        ps_alignment_iter_t *ph;
        int start, dur, in_word = 0, first = i, count = 0;
        ps_alignment_iter_seg(w, &start, &dur);
        snprintf(line, sizeof line, "W %s %d %d\n", ps_alignment_iter_name(w), start, dur);
        put(&out, line);
        for (ph = ps_alignment_iter_children(w); ph; ph = ps_alignment_iter_next(ph)) count++;
        for (ph = ps_alignment_iter_children(w); ph; ph = ps_alignment_iter_next(ph), in_word++, i++) {
            int ps_, pd, left, right, pos;
            ps_alignment_iter_seg(ph, &ps_, &pd);
            if (bin_mdef_is_fillerphone(mdef, cis[i]) || pd <= 0 || ps_ + pd > frames) continue;
            left = i > 0 ? cis[i - 1] : bin_mdef_silphone(mdef);
            right = i + 1 < n_ph ? cis[i + 1] : bin_mdef_silphone(mdef);
            pos = count == 1 ? WORD_POSN_SINGLE : in_word == 0 ? WORD_POSN_BEGIN
                : i == first + count - 1 ? WORD_POSN_END : WORD_POSN_INTERNAL;
            snprintf(line, sizeof line, "P %s %d %d", bin_mdef_ciphone_str(mdef, cis[i]), ps_, pd);
            put(&out, line);
            for (q = 0; q < n_ci; q++) {
                int pid;
                if (bin_mdef_is_fillerphone(mdef, q)) continue;
                pid = bin_mdef_phone_id_nearest(mdef, q, left, right, pos);
                if (pid < 0) pid = q;
                snprintf(line, sizeof line, " %s=%.1f", bin_mdef_ciphone_str(mdef, q),
                         fit(scores, n_sen, ps_, pd, mdef->sseq[bin_mdef_pid2ssid(mdef, pid)]));
                put(&out, line);
            }
            put(&out, "\n");
        }
    }
    free(cis);
    free(scores);
    if (out.failed) { free(out.data); return NULL; }
    return out.data;
}
