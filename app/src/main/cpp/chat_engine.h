/* Conversación con un modelo de lenguaje local, mediante llama.cpp. */
#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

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
    bool generate(const std::string &prompt, int max_tokens, int threads, std::string &out, const std::function<bool(const std::string &)> &on_text, bool exact = false);

    /** Lee [text] por adelantado, para que la respuesta empiece antes. Con [keep] se guarda como punto de partida de las conversaciones. */
    bool prepare(const std::string &text, int threads, bool keep);

    std::atomic<bool> cancelled{false};
    /** Biblioteca de cálculo que admitió este procesador. */
    static std::string backend_name;

private:
    ChatEngine() = default;
    void forget();
    void rewind(const std::string &prompt);
    bool process(int32_t *tokens, int count);
    bool read(const std::string &prompt, int reserve);

    llama_model *model = nullptr;
    llama_context *context = nullptr;
    llama_sampler *sampler = nullptr;
    /** Texto que ya está en la memoria del modelo, y cuántos tokens ocupa. */
    std::string seen;
    int used = 0;
    /** Las instrucciones comunes a todas las conversaciones, ya calculadas. */
    std::string start;
    std::vector<uint8_t> start_state;
    int start_used = 0;
};
