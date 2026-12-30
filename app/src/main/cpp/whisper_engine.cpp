#include "whisper_engine.h"

#include <algorithm>
#include <cmath>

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
static int window_for(size_t samples)
{
    const double seconds = (double)samples / WHISPER_SAMPLE_RATE;
    if (seconds > 26) return 0;
    const int frames = (int)std::ceil(seconds * FRAMES_PER_SECOND) + 64;
    return std::min(FULL_WINDOW, std::max(192, (frames + 63) / 64 * 64));
}

bool WhisperEngine::transcribe(const std::vector<float> &pcm, int threads, std::string &text)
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
    p.audio_ctx = window_for(audio.size());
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
