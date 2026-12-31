/* whisper_test MODELO a.wav b.wav...: escribe por cada archivo «nombre<TAB>milisegundos<TAB>texto». */
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <iterator>

#include "whisper.h"
#include "whisper_engine.h"

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    WhisperEngine engine;
    engine.context = whisper_init_from_file_with_params(argv[1], params);
    if (engine.context == nullptr) return 1;
    for (int i = 2; i < argc; i++) {
        std::ifstream file(argv[i], std::ios::binary);
        const std::vector<char> bytes((std::istreambuf_iterator<char>(file)), {});
        std::vector<float> pcm; // Cabecera WAV de 44 bytes y muestras de 16 bits a 16 kHz
        for (size_t at = 44; at + 1 < bytes.size(); at += 2) pcm.push_back((int16_t)((uint8_t)bytes[at] | bytes[at + 1] << 8) / 32768.0f);
        const auto start = std::chrono::steady_clock::now();
        std::string text;
        const bool ok = engine.transcribe(pcm, 4, text);
        const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
        printf("%s\t%lld\t%s\n", argv[i], (long long)ms, ok ? text.c_str() : "FALLO");
        fflush(stdout);
    }
}
