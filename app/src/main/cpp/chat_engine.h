/* Conversación con un modelo de lenguaje local, mediante llama.cpp. */
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>

struct llama_context;
struct llama_model;
struct llama_sampler;

class ChatEngine {
public:
    /** Lee el modelo desde un tramo de un archivo abierto (el APK), sin copiarlo. [backends] son las bibliotecas de cálculo separadas por comas: se usa la primera que admita este procesador. */
    static ChatEngine *open(int fd, int64_t offset, int64_t length, const char *backends, int context_size, std::atomic<float> &progress);
    ~ChatEngine();

    /**
     * Continúa [prompt]. Si empieza por lo que ya se procesó, solo calcula lo nuevo.
     * [on_text] recibe la respuesta acumulada, siempre con caracteres UTF-8 completos; devuelve false para terminar ahí.
     * Devuelve false si falló; una cancelación no es un fallo.
     */
    bool generate(const std::string &prompt, int max_tokens, int threads, std::string &out, const std::function<bool(const std::string &)> &on_text);

    std::atomic<bool> cancelled{false};

private:
    ChatEngine() = default;
    void forget();

    llama_model *model = nullptr;
    llama_context *context = nullptr;
    llama_sampler *sampler = nullptr;
    /** Texto que ya está en la memoria del modelo, y cuántos tokens ocupa. */
    std::string seen;
    int used = 0;
};
