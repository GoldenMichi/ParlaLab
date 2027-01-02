#include "chat_engine.h"

#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <memory>
#include <mutex>
#include <sstream>
#include <vector>

#include <unistd.h>

#include "ggml-backend.h"
#include "llama.h"

#if defined(__ANDROID__) && !defined(__OPTIMIZE__)
#error "El motor de la IA se está compilando sin optimizar: iría unas 20 veces más lento."
#endif

namespace {

constexpr int BATCH = 256;

/** Vista de un tramo de un archivo como si fuera un archivo completo. */
struct Slice {
    int fd;
    int64_t base, length, position;

    int read(char *out, size_t n) {
        n = (size_t)std::min<int64_t>((int64_t)std::min<size_t>(n, 1u << 30), std::max<int64_t>(0, length - position));
        ssize_t got;
        do got = pread64(fd, out, n, base + position); while (got < 0 && errno == EINTR);
        if (got > 0) position += got;
        return (int)got;
    }
    int64_t seek(int64_t offset, int whence) {
        const int64_t target = offset + (whence == SEEK_SET ? 0 : whence == SEEK_CUR ? position : length);
        if (target < 0) { errno = EINVAL; return -1; }
        return position = target;
    }
};

FILE *open_slice(Slice *slice) {
#ifdef __ANDROID__
    return funopen64(
        slice, [](void *s, char *out, int n) { return static_cast<Slice *>(s)->read(out, (size_t)n); }, nullptr,
        [](void *s, fpos64_t offset, int whence) -> fpos64_t { return static_cast<Slice *>(s)->seek(offset, whence); }, nullptr);
#else
    cookie_io_functions_t io = {};
    io.read = [](void *s, char *out, size_t n) -> ssize_t { return static_cast<Slice *>(s)->read(out, n); };
    io.seek = [](void *s, off64_t *offset, int whence) -> int {
        const int64_t at = static_cast<Slice *>(s)->seek(*offset, whence);
        if (at < 0) return -1;
        *offset = at;
        return 0;
    };
    return fopencookie(slice, "rb", io);
#endif
}

/** Bytes de [text] que forman caracteres UTF-8 completos: un token puede traer medio carácter. */
size_t complete_utf8(const std::string &text) {
    size_t start = text.size();
    for (int back = 0; start > 0 && back < 4; back++) {
        const auto c = (unsigned char)text[--start];
        if ((c & 0xC0) == 0x80) continue;
        const size_t need = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
        return start + need <= text.size() ? text.size() : start;
    }
    return text.size();
}

} // namespace

std::string ChatEngine::backend_name;

ChatEngine *ChatEngine::open(int fd, int64_t offset, int64_t length, const char *backends, int context_size, std::atomic<float> &progress) {
    static std::mutex loading;
    std::lock_guard<std::mutex> lock(loading);
    llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    std::stringstream options(backends);
    std::string library;
    while (ggml_backend_reg_by_name("CPU") == nullptr && std::getline(options, library, ',')) if (ggml_backend_load(library.c_str())) backend_name = library;
    if (ggml_backend_reg_by_name("CPU") == nullptr) return nullptr;

    Slice slice{fd, offset, length, 0};
    std::unique_ptr<FILE, int (*)(FILE *)> file(open_slice(&slice), fclose);
    if (!file) return nullptr;
    std::unique_ptr<ChatEngine> engine(new ChatEngine());

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_NONE; // No hay un archivo propio que asignar a memoria
    mp.progress_callback = [](float p, void *out) { *static_cast<std::atomic<float> *>(out) = p; return true; };
    mp.progress_callback_user_data = &progress;
    engine->model = llama_model_load_from_file_ptr(file.get(), mp);
    if (engine->model == nullptr) return nullptr;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t)context_size;
    cp.n_batch = cp.n_ubatch = BATCH;
    cp.n_seq_max = 1;
    cp.no_perf = true;
    cp.abort_callback = [](void *e) { return static_cast<ChatEngine *>(e)->cancelled.load(); };
    cp.abort_callback_data = engine.get();
    engine->context = llama_init_from_model(engine->model, cp);
    if (engine->context == nullptr) return nullptr;

    engine->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_penalties(llama_vocab_n_tokens(llama_model_get_vocab(engine->model)), 64, 1.0f, 0.0f, 1.0f)); // Evita repetirse
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_top_p(0.8f, 1));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    return engine.release();
}

ChatEngine::~ChatEngine() {
    if (sampler) llama_sampler_free(sampler);
    if (context) llama_free(context);
    if (model) llama_model_free(model);
}

void ChatEngine::forget() {
    llama_memory_clear(llama_get_memory(context), true);
    seen.clear();
    used = 0;
}

/** Vuelve a las instrucciones ya calculadas, si [prompt] empieza por ellas. */
void ChatEngine::rewind(const std::string &prompt) {
    forget();
    if (start.empty() || prompt.compare(0, start.size(), start) != 0) return;
    if (llama_state_seq_set_data(context, start_state.data(), start_state.size(), 0) == 0) { forget(); return; }
    seen = start;
    used = start_used;
}

bool ChatEngine::process(llama_token *tokens, int count) {
    // Mientras calcula, lo procesado queda a medias: solo se anota al terminar cada paso.
    for (int at = 0; at < count; at += BATCH) {
        if (cancelled || llama_decode(context, llama_batch_get_one(tokens + at, std::min(BATCH, count - at))) != 0) { forget(); return false; }
    }
    used += count;
    return true;
}

bool ChatEngine::read(const std::string &prompt, int reserve) {
    const llama_vocab *vocab = llama_model_get_vocab(model);
    const int capacity = (int)llama_n_ctx(context);
    auto tokenize = [&](size_t from) {
        std::vector<llama_token> tokens(prompt.size() - from + 8);
        const int n = llama_tokenize(vocab, prompt.data() + from, (int32_t)(prompt.size() - from), tokens.data(), (int32_t)tokens.size(), from == 0, true);
        tokens.resize((size_t)std::max(0, n));
        return tokens;
    };
    // Con reserva hay que calcular algo: la primera palabra sale del último token leído.
    const bool continues = prompt.compare(0, seen.size(), seen) == 0 && (prompt.size() > seen.size() || (reserve == 0 && !seen.empty()));
    if (!continues) rewind(prompt);
    std::vector<llama_token> pending = tokenize(seen.size());
    if (used + (int)pending.size() + reserve > capacity) {
        rewind(prompt);
        pending = tokenize(seen.size());
        if (used + (int)pending.size() + std::min(reserve, 1) > capacity) return false;
    }
    if (!pending.empty() && !process(pending.data(), (int)pending.size())) return false;
    seen = prompt;
    return true;
}

bool ChatEngine::prepare(const std::string &text, int threads, bool keep) {
    cancelled = false;
    llama_set_n_threads(context, threads, threads);
    if (!read(text, 0)) return cancelled;
    if (keep) {
        start_state.resize(llama_state_seq_get_size(context, 0));
        const bool ok = !start_state.empty() && llama_state_seq_get_data(context, start_state.data(), start_state.size(), 0) == start_state.size();
        start = ok ? text : "";
        start_used = used;
    }
    return true;
}

bool ChatEngine::generate(const std::string &prompt, int max_tokens, int threads, std::string &out, const std::function<bool(const std::string &)> &on_text, bool exact) {
    out.clear();
    cancelled = false;
    llama_set_n_threads(context, threads, threads);
    if (max_tokens <= 0) return false;
    if (!read(prompt, max_tokens)) return cancelled;
    max_tokens = std::min(max_tokens, (int)llama_n_ctx(context) - used);

    const llama_vocab *vocab = llama_model_get_vocab(model);
    std::string raw;
    for (int i = 0; i < max_tokens && !cancelled; i++) {
        llama_token token;
        if (exact) {
            const float *logits = llama_get_logits_ith(context, -1);
            token = (llama_token)(std::max_element(logits, logits + llama_vocab_n_tokens(vocab)) - logits);
        } else token = llama_sampler_sample(sampler, context, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[256];
        const int n = llama_token_to_piece(vocab, token, piece, sizeof piece, 0, false);
        if (n > 0) raw.append(piece, (size_t)n);
        out.assign(raw, 0, complete_utf8(raw));
        // Si termina aquí, este token no entra en memoria: el siguiente turno lo trae en su texto.
        if (!on_text(out)) break;
        if (!process(&token, 1)) return cancelled;
        if (n > 0) seen.append(piece, (size_t)n);
    }
    return true;
}
