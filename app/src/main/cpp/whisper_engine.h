#ifndef PARLA_WHISPER_ENGINE_H
#define PARLA_WHISPER_ENGINE_H

#include <atomic>
#include <string>
#include <vector>

struct whisper_context;

/** Transcripción con Whisper, ajustada a frases cortas. */
struct WhisperEngine {
    whisper_context *context = nullptr;
    std::atomic<bool> cancelled{false};

    /** Texto oído; vacío si no hay voz. false si falló o se canceló. */
    bool transcribe(const std::vector<float> &pcm, int threads, std::string &text);
    bool run(const std::vector<float> &pcm, int threads, int margin, std::string &text);
    ~WhisperEngine();
};

#endif
