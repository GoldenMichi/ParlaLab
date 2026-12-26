#ifndef PARLA_PHONETIC_H
#define PARLA_PHONETIC_H
#include <stddef.h>
#include <stdint.h>

typedef struct phonetic_s phonetic_t;

phonetic_t *phonetic_open(const char *model_dir);
void phonetic_close(phonetic_t *p);
char *phonetic_assess(phonetic_t *p, const int16_t *pcm, size_t n, const char *lexicon, const char *words);

#endif
