#include "whisper_engine.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <sstream>

#include <cstdio>
#include "whisper.h"

namespace {
constexpr int FRAMES_PER_SECOND = 50;   // Instantes de audio que ve el modelo por segundo
constexpr int FULL_WINDOW = 1500;       // 30 s
}

/*
 * Whisper analiza siempre ventanas de 30 s, aunque se hable 3. Aquí la ventana se
 * recorta a lo que dura la frase más un margen: en las mediciones da el mismo texto
 * y tarda entre 4 y 5 veces menos.
 */
static int window_for(size_t samples, int margin)
{
    const double seconds = (double)samples / WHISPER_SAMPLE_RATE;
    if (seconds > 26) return 0;
    const int frames = (int)std::ceil(seconds * FRAMES_PER_SECOND) + margin;
    return std::min(FULL_WINDOW, std::max(192, (frames + 63) / 64 * 64));
}

static int option(const char *name, int normal) { const char *v = getenv(name); return v ? atoi(v) : normal; }

/* Quita el silencio de los extremos: deja 0.3 s antes y 0.5 s después de la voz. */
static std::vector<float> speech_only(const std::vector<float> &pcm)
{
    const size_t frame = WHISPER_SAMPLE_RATE / 50;
    std::vector<float> level;
    for (size_t at = 0; at + frame <= pcm.size(); at += frame) {
        double sum = 0;
        for (size_t i = at; i < at + frame; i++) sum += (double)pcm[i] * pcm[i];
        level.push_back((float)(10 * std::log10(sum / frame + 1e-10)));
    }
    if (level.size() < 25) return pcm;
    std::vector<float> sorted(level);
    std::sort(sorted.begin(), sorted.end());
    const float quiet = sorted[sorted.size() / 20], loud = sorted[sorted.size() * 97 / 100];
    if (loud - quiet < 12) return pcm; // Sin diferencia clara entre voz y fondo
    const float threshold = std::max(quiet + (loud - quiet) * 0.35f, loud - 35);
    int first = -1, last = -1;
    for (int i = 0; i + 2 < (int)level.size(); i++) {
        if (level[i] > threshold && level[i + 1] > threshold && level[i + 2] > threshold) { if (first < 0) first = i; last = i + 2; }
    }
    if (first < 0) return pcm;
    const size_t from = (size_t)std::max(0, first - 15) * frame, to = std::min(pcm.size(), (size_t)(last + 25) * frame);
    return std::vector<float>(pcm.begin() + from, pcm.begin() + to);
}

/* Veces que se repite seguida una misma serie de 2 palabras o más; 1 si no hay repetición. */
static int repeats(const std::string &text)
{
    std::vector<std::string> w;
    std::string word;
    for (char c : text + " ") {
        if (isalnum((unsigned char)c) || c == '\'') word += (char)tolower((unsigned char)c);
        else if (!word.empty()) { w.push_back(word); word.clear(); }
    }
    int most = 1;
    for (size_t n = 2; n <= w.size() / 2; n++) for (size_t at = 0; at + 2 * n <= w.size(); at++) {
        int times = 1;
        while (at + (times + 1) * n <= w.size() && std::equal(w.begin() + at, w.begin() + at + n, w.begin() + at + times * n)) times++;
        most = std::max(most, times);
    }
    return most;
}

bool WhisperEngine::transcribe(const std::vector<float> &pcm, int threads, std::string &text)
{
    const std::vector<float> audio = option("RECORTA", 0) ? speech_only(pcm) : pcm;
    if (!run(audio, threads, option("MARGEN", 64), text)) return false;
    if (option("REPITE", 0) && repeats(text) > 1) { fprintf(stderr, "  bucle: %s\n", text.c_str()); return run(audio, threads, 1500, text); }
    return true;
}

bool WhisperEngine::run(const std::vector<float> &pcm, int threads, int margin, std::string &text)
{
    text.clear();
    if (context == nullptr || pcm.empty()) return false;
    cancelled = false;

    std::vector<float> audio(pcm);
    audio.resize(std::max<size_t>(audio.size(), WHISPER_SAMPLE_RATE * 11 / 10), 0.0f);

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = "en";
    p.translate = false;
    p.no_context = true;
    p.no_timestamps = true;
    p.suppress_blank = true;
    p.suppress_nst = true;          // Sin "[música]", "♪" y similares
    p.greedy.best_of = 1;
    p.temperature = 0.0f;
    p.temperature_inc = 0.0f;       // Sin reintentos: no debe inventar cuando duda
    p.audio_ctx = window_for(audio.size(), margin);
    // Nadie dice más de 8 palabras por segundo: corta las repeticiones en bucle.
    p.max_tokens = 16 + (int)(8.0 * audio.size() / WHISPER_SAMPLE_RATE * 1.5);
    p.print_progress = p.print_realtime = p.print_special = p.print_timestamps = false;
    p.abort_callback = [](void *self) { return static_cast<WhisperEngine *>(self)->cancelled.load(); };
    p.abort_callback_user_data = this;

    if (whisper_full(context, p, audio.data(), (int)audio.size()) != 0 || cancelled) return false;

    const int segments = whisper_full_n_segments(context);
    for (int s = 0; s < segments; s++) {
        double sum = 0;
        int count = 0;
        for (int t = 0; t < whisper_full_n_tokens(context, s); t++) {
            if (whisper_full_get_token_id(context, s, t) >= whisper_token_eot(context)) continue;
            sum += whisper_full_get_token_p(context, s, t);
            count++;
        }
        // Con ruido o silencio, Whisper tiende a escribir "Thank you." con poca seguridad.
        const double sure = count ? sum / count : 0;
        const float silence = whisper_full_get_segment_no_speech_prob(context, s);
        if (count == 0 || sure < 0.30 || (silence > 0.6f && sure < 0.60)) continue;
        text += whisper_full_get_segment_text(context, s);
    }
    return true;
}

WhisperEngine::~WhisperEngine()
{
    if (context) whisper_free(context);
}
