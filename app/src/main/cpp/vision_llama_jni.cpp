// The only native surface of the on-device engine: load a model, release a model.
//
// The Java side owns every rule about what may be loaded (see LlamaEngine and
// LocalModelRuntime). This file does two things and reports failure by returning 0,
// so the Java layer turns it into a typed refusal instead of a crash.

#include <jni.h>

#include <new>
#include <string>

#include "llama.h"

namespace {

struct LoadedModel {
    llama_model * model = nullptr;
    llama_context * context = nullptr;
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

extern "C" JNIEXPORT void JNICALL
Java_com_vision_app_LlamaEngine_nativeClose(JNIEnv *, jclass, jlong handle) {
    if (handle == 0) return;
    LoadedModel * loaded = reinterpret_cast<LoadedModel *>(handle);
    if (loaded->context != nullptr) llama_free(loaded->context);
    if (loaded->model != nullptr) llama_model_free(loaded->model);
    delete loaded;
}
