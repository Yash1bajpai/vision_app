// The native surface of the on-device engine: load a model, release a model, answer
// one question.
//
// The Java side owns every rule about what may be loaded and what may be asked (see
// LlamaEngine and LocalModelRuntime). This file reports failure by returning 0 or null,
// so the Java layer turns it into a typed refusal instead of a crash.
//
// Generation is bounded twice over, because a slow phone must never hang the screen:
// at most max_tokens new tokens, and a wall-clock deadline checked before every token.
// The deadline is checked between tokens, so one slow decode can still overshoot it;
// the Java side measures the elapsed time as well and says so when the answer was cut.

#include <jni.h>

#include <algorithm>
#include <chrono>
#include <new>
#include <string>
#include <vector>

#include "llama.h"

namespace {

struct LoadedModel {
    llama_model * model = nullptr;
    llama_context * context = nullptr;
};

struct StreamSink {
    JNIEnv * env = nullptr;
    jobject callback = nullptr;
    jmethodID on_token = nullptr;
};

bool backend_ready() {
    static bool ready = false;
    if (!ready) {
        llama_backend_init();
        ready = true;
    }
    return ready;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_vision_app_LlamaEngine_nativeOpen(
        JNIEnv * env, jclass, jstring path, jint context_tokens, jint threads) {
    if (env == nullptr || path == nullptr) return 0;
    if (context_tokens <= 0 || threads <= 0) return 0;

    const char * chars = env->GetStringUTFChars(path, nullptr);
    if (chars == nullptr) return 0;
    std::string model_path(chars);
    env->ReleaseStringUTFChars(path, chars);
    if (model_path.empty()) return 0;

    backend_ready();

    // Defaults are what we want: mmap on, no GPU offload, all layers resident.
    llama_model_params model_params = llama_model_default_params();
    llama_model * model = llama_model_load_from_file(model_path.c_str(), model_params);
    if (model == nullptr) return 0;

    llama_context_params context_params = llama_context_default_params();
    context_params.n_ctx = static_cast<uint32_t>(context_tokens);
    context_params.n_threads = threads;
    context_params.n_threads_batch = threads;
    llama_context * context = llama_init_from_model(model, context_params);
    if (context == nullptr) {
        llama_model_free(model);
        return 0;
    }

    LoadedModel * loaded = new (std::nothrow) LoadedModel();
    if (loaded == nullptr) {
        llama_free(context);
        llama_model_free(model);
        return 0;
    }
    loaded->model = model;
    loaded->context = context;
    return reinterpret_cast<jlong>(loaded);
}

namespace {

// One question, one answer. With a sink, every piece is handed to Java as it is produced;
// the full text comes back either way. A Java exception during the callback ends the
// answer where it stands rather than continuing into a UI that has given up.
std::string answer_question(JNIEnv * env, LoadedModel * loaded, const std::string & text,
        int32_t max_tokens, int32_t timeout_millis, StreamSink * sink, bool * failed) {
    *failed = false;
    if (loaded->model == nullptr || loaded->context == nullptr) { *failed = true; return ""; }

    const llama_vocab * vocab = llama_model_get_vocab(loaded->model);
    if (vocab == nullptr) { *failed = true; return ""; }

    const int32_t n_ctx = static_cast<int32_t>(llama_n_ctx(loaded->context));
    if (n_ctx <= 0) { *failed = true; return ""; }

    // Tokenize, growing once if the first guess was too small.
    std::vector<llama_token> tokens(std::max<size_t>(32, text.size() + 8));
    int32_t n_tokens = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()),
            tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    if (n_tokens < 0) {
        const size_t needed = static_cast<size_t>(-n_tokens);
        if (needed == 0 || needed > static_cast<size_t>(n_ctx)) { *failed = true; return ""; }
        tokens.resize(needed);
        n_tokens = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()),
                tokens.data(), static_cast<int32_t>(tokens.size()), true, true);
    }
    if (n_tokens <= 0) { *failed = true; return ""; }
    // Refuse rather than silently truncate the question or overflow the context.
    if (n_tokens + max_tokens > n_ctx) { *failed = true; return ""; }

    // Each answer starts clean: no tokens from an earlier question stay in the cache.
    llama_memory_t memory = llama_get_memory(loaded->context);
    if (memory != nullptr) llama_memory_clear(memory, true);

    llama_sampler * chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (chain == nullptr) { *failed = true; return ""; }
    llama_sampler_chain_add(chain, llama_sampler_init_greedy());

    const auto deadline = std::chrono::steady_clock::now()
            + std::chrono::milliseconds(timeout_millis);
    std::string answer;
    bool first = true;
    llama_token token = 0;

    for (int32_t generated = 0; generated < max_tokens; generated++) {
        if (std::chrono::steady_clock::now() >= deadline) break;
        llama_batch batch = first
                ? llama_batch_get_one(tokens.data(), n_tokens)
                : llama_batch_get_one(&token, 1);
        first = false;
        if (llama_decode(loaded->context, batch) != 0) { *failed = true; break; }
        token = llama_sampler_sample(chain, loaded->context, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[256];
        const int32_t length = llama_token_to_piece(vocab, token, piece,
                static_cast<int32_t>(sizeof(piece)), 0, false);
        if (length <= 0) continue;
        answer.append(piece, static_cast<size_t>(length));
        if (sink != nullptr && sink->callback != nullptr && sink->on_token != nullptr) {
            jstring pushed = env->NewStringUTF(std::string(piece, static_cast<size_t>(length)).c_str());
            if (pushed == nullptr) { *failed = true; break; }
            env->CallVoidMethod(sink->callback, sink->on_token, pushed);
            env->DeleteLocalRef(pushed);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                break;
            }
        }
    }

    llama_sampler_free(chain);
    return answer;
}

StreamSink make_sink(JNIEnv * env, jobject callback) {
    StreamSink sink;
    if (env == nullptr || callback == nullptr) return sink;
    jclass cls = env->GetObjectClass(callback);
    if (cls == nullptr) return sink;
    jmethodID method = env->GetMethodID(cls, "onToken", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(cls);
    if (method == nullptr) {
        env->ExceptionClear();
        return sink;
    }
    sink.env = env;
    sink.callback = callback;
    sink.on_token = method;
    return sink;
}

std::string prompt_text(JNIEnv * env, jstring prompt) {
    if (env == nullptr || prompt == nullptr) return std::string();
    const char * chars = env->GetStringUTFChars(prompt, nullptr);
    if (chars == nullptr) return std::string();
    std::string text(chars);
    env->ReleaseStringUTFChars(prompt, chars);
    return text;
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_vision_app_LlamaEngine_nativeGenerate(
        JNIEnv * env, jclass, jlong handle, jstring prompt, jint max_tokens, jint timeout_millis) {
    if (env == nullptr || handle == 0 || prompt == nullptr) return nullptr;
    if (max_tokens <= 0 || timeout_millis <= 0) return nullptr;
    std::string text = prompt_text(env, prompt);
    if (text.empty()) return nullptr;

    bool failed = false;
    std::string answer = answer_question(env, reinterpret_cast<LoadedModel *>(handle), text,
            max_tokens, timeout_millis, nullptr, &failed);
    if (failed) return nullptr;
    return env->NewStringUTF(answer.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_vision_app_LlamaEngine_nativeGenerateStream(
        JNIEnv * env, jclass, jlong handle, jstring prompt, jint max_tokens, jint timeout_millis,
        jobject callback) {
    if (env == nullptr || handle == 0 || prompt == nullptr || callback == nullptr) return nullptr;
    if (max_tokens <= 0 || timeout_millis <= 0) return nullptr;
    std::string text = prompt_text(env, prompt);
    if (text.empty()) return nullptr;

    StreamSink sink = make_sink(env, callback);
    bool failed = false;
    std::string answer = answer_question(env, reinterpret_cast<LoadedModel *>(handle), text,
            max_tokens, timeout_millis, &sink, &failed);
    if (failed) return nullptr;
    return env->NewStringUTF(answer.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_vision_app_LlamaEngine_nativeClose(JNIEnv *, jclass, jlong handle) {
    if (handle == 0) return;
    LoadedModel * loaded = reinterpret_cast<LoadedModel *>(handle);
    if (loaded->context != nullptr) llama_free(loaded->context);
    if (loaded->model != nullptr) llama_model_free(loaded->model);
    delete loaded;
}
