/* chat_test MODELO BIBLIOTECA_CPU INSTRUCCIONES TEMA.txt...: conversa con un modelo dentro de un archivo mayor, como en el APK.
   chat_test MODELO BIBLIOTECA_CPU --servir: completa los textos que recibe por la entrada, para tools/chat/Medir.kt. */
#include <chrono>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <iostream>
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>

#include "chat_engine.h"

int main(int argc, char **argv) {
    if (argc < 4) return 2;
    // Tramo desalineado a propósito: en un APK el modelo empieza en cualquier múltiplo de 4
    std::ifstream model(argv[1], std::ios::binary);
    const std::string packed = std::string(argv[1]) + ".paquete";
    { std::ofstream out(packed, std::ios::binary); out << "relleno....."; out << model.rdbuf(); out << "cola"; }
    struct stat info;
    stat(argv[1], &info);
    const int fd = open(packed.c_str(), O_RDONLY);
    std::atomic<float> progress{0};
    auto now = [] { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); };
    double t = now();
    ChatEngine *engine = ChatEngine::open(fd, 12, info.st_size, argv[2], 4096, progress);
    if (engine == nullptr) { puts("NO ABRE"); return 1; }
    if (std::string(argv[3]) == "--servir") {
        for (int tokens, size; scanf("%d %d", &tokens, &size) == 2;) {
            getchar();
            std::string prompt((size_t)size, 0), answer;
            if (fread(&prompt[0], 1, prompt.size(), stdin) != prompt.size()) return 1;
            engine->generate(prompt, abs(tokens), 4, answer, [](const std::string &so_far) { return so_far.back() != '\n'; }, tokens < 0);
            printf("%zu\n", answer.size());
            fwrite(answer.data(), 1, answer.size(), stdout);
            fflush(stdout);
        }
        return 0;
    }
    printf("abierto en %.1f s, progreso %.2f\n", now() - t, progress.load());

    std::stringstream start;
    start << std::ifstream(argv[3]).rdbuf();
    std::string first_part = start.str();
    while (isspace((unsigned char)first_part.back())) first_part.pop_back();
    t = now();
    if (!engine->prepare(first_part, 4, true)) return 1;
    printf("instrucciones leídas en %.2f s\n", now() - t);

    for (int file = 4; file < argc; file++) {
    std::ifstream lines(argv[file]);
    std::string line;
    std::getline(lines, line);
    printf("--- %s\n", line.c_str());
    std::string prompt = first_part + " " + line + "<|im_end|>\n";
    while (std::getline(lines, line)) {
        prompt += "<|im_start|>user\n" + line + "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n";
        std::string answer;
        double first = 0;
        t = now();
        int steps = 0;
        const bool ok = engine->generate(prompt, 120, 4, answer, [&](const std::string &so_far) {
            if (first == 0) first = now() - t;
            steps++;
            int sentences = 0; // Las mismas reglas que ChatPrompt.isComplete
            for (size_t i = 0; i + 1 < so_far.size(); i++) if (strchr(".!?", so_far[i]) && isspace((unsigned char)so_far[i + 1])) sentences++;
            return so_far.back() != '\n' && so_far.back() != '?' && sentences < 4;
        });
        while (!answer.empty() && isspace((unsigned char)answer.back())) answer.pop_back();
        printf("YO: %s\nIA: %s  [%s, 1.a palabra %.2f s, total %.2f s, %d tokens]\n", line.c_str(), answer.c_str(), ok ? "ok" : "FALLO", first, now() - t, steps);
        if (!ok) return 1;
        prompt += answer + "<|im_end|>\n";
    }
    }
    delete engine;
    unlink(packed.c_str());
}
