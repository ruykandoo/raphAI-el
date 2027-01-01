/**
 * JNI Wrapper for llama.cpp (GGUF models)
 * Provides: init, tokenize, generate (streaming), free
 */

#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <thread>
#include <functional>

#include "llama.h"
#include "common.h"

// Global context storage (one per Java LlmEngine instance)
struct LlamaContext {
    llama_context* ctx = nullptr;
    llama_model* model = nullptr;
    std::vector<llama_token> tokens;
    std::mutex mtx;
    bool streaming = false;
};

// Java callback interface for streaming tokens
static JavaVM* g_jvm = nullptr;
static jclass g_callback_class = nullptr;
static jmethodID g_on_token_method = nullptr;

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    JNIEnv* env;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    // Find callback class: com.raphael.ondevice.LlmEngine$TokenCallback
    jclass cls = env->FindClass("com/raphael/ondevice/LlmEngine$TokenCallback");
    if (!cls) {
        return JNI_ERR;
    }
    g_callback_class = static_cast<jclass>(env->NewGlobalRef(cls));
    g_on_token_method = env->GetMethodID(g_callback_class, "onToken", "(Ljava/lang/String;Z)V");
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL JNI_OnUnload(JavaVM* vm, void*) {
    JNIEnv* env;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
        if (g_callback_class) env->DeleteGlobalRef(g_callback_class);
    }
}

// Helper: Get JNIEnv for current thread
static JNIEnv* getEnv() {
    JNIEnv* env;
    jint res = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (res == JNI_EDETACHED) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
    }
    return env;
}

// Helper: Call Java token callback
static void callTokenCallback(JNIEnv* env, jobject callback, const std::string& token, bool isLast) {
    if (!callback || !g_on_token_method) return;
    jstring jToken = env->NewStringUTF(token.c_str());
    env->CallVoidMethod(callback, g_on_token_method, jToken, isLast);
    env->DeleteLocalRef(jToken);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_raphael_ondevice_LlmEngine_nativeInit(
    JNIEnv* env, jobject,
    jstring jModelPath,
    jint nCtx,
    jint nGpuLayers,
    jint nThreads
) {
    const char* modelPath = env->GetStringUTFChars(jModelPath, nullptr);

    // Initialize llama.cpp backend
    llama_backend_init();
    llama_numa_init(ggml_numa_strategy_NUMA_STRATEGY_DISABLED);

    // Model params
    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = nGpuLayers;  // Vulkan layers
    modelParams.vocab_only = false;
    modelParams.use_mmap = true;
    modelParams.use_mlock = false;

    // Load model
    llama_model* model = llama_load_model_from_file(modelPath, modelParams);
    env->ReleaseStringUTFChars(jModelPath, modelPath);

    if (!model) {
        return 0;
    }

    // Context params
    llama_context_params ctxParams = llama_context_default_params();
    ctxParams.n_ctx = nCtx;
    ctxParams.n_threads = nThreads > 0 ? nThreads : std::thread::hardware_concurrency();
    ctxParams.n_threads_batch = ctxParams.n_threads;
    ctxParams.rope_scaling_type = LLAMA_ROPE_SCALING_TYPE_UNSPECIFIED;
    ctxParams.pooling_type = LLAMA_POOLING_TYPE_UNSPECIFIED;
    ctxParams.attention_type = LLAMA_ATTENTION_TYPE_UNSPECIFIED;

    llama_context* ctx = llama_new_context_with_model(model, ctxParams);
    if (!ctx) {
        llama_free_model(model);
        return 0;
    }

    // Allocate context wrapper
    auto* wrapper = new LlamaContext();
    wrapper->ctx = ctx;
    wrapper->model = model;

    return reinterpret_cast<jlong>(wrapper);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_raphael_ondevice_LlmEngine_nativeTokenize(
    JNIEnv* env, jobject,
    jlong jContext,
    jstring jText
) {
    auto* wrapper = reinterpret_cast<LlamaContext*>(jContext);
    if (!wrapper || !wrapper->ctx) return nullptr;

    const char* text = env->GetStringUTFChars(jText, nullptr);
    std::vector<llama_token> tokens(llama_n_ctx(wrapper->ctx));
    int nTokens = llama_tokenize(wrapper->model, text, strlen(text), tokens.data(), tokens.size(), true, false);
    env->ReleaseStringUTFChars(jText, text);

    if (nTokens < 0) {
        tokens.resize(-nTokens);
        nTokens = llama_tokenize(wrapper->model, text, strlen(text), tokens.data(), tokens.size(), true, false);
    }
    tokens.resize(nTokens);

    jintArray result = env->NewIntArray(nTokens);
    env->SetIntArrayRegion(result, 0, nTokens, reinterpret_cast<jint*>(tokens.data()));
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_LlmEngine_nativeGenerate(
    JNIEnv* env, jobject,
    jlong jContext,
    jintArray jTokens,
    jfloat temperature,
    jint maxTokens,
    jobject jCallback
) {
    auto* wrapper = reinterpret_cast<LlamaContext*>(jContext);
    if (!wrapper || !wrapper->ctx) return;

    std::lock_guard<std::mutex> lock(wrapper->mtx);
    wrapper->streaming = true;

    // Get input tokens
    jint* tokens = env->GetIntArrayElements(jTokens, nullptr);
    jsize nTokens = env->GetArrayLength(jTokens);
    std::vector<llama_token> inputTokens(tokens, tokens + nTokens);
    env->ReleaseIntArrayElements(jTokens, tokens, JNI_ABORT);

    // Create global ref for callback
    jobject callbackRef = env->NewGlobalRef(jCallback);

    // Sampling params
    llama_sampling_params sparams = llama_sampling_default_params();
    sparams.temp = temperature;
    sparams.top_k = 40;
    sparams.top_p = 0.95f;
    sparams.min_keep = 1;
    sparams.penalty_last_n = 64;
    sparams.penalty_repeat = 1.1f;
    sparams.penalty_freq = 0.0f;
    sparams.penalty_present = 0.0f;
    sparams.mirostat = 0;
    sparams.mirostat_tau = 5.0f;
    sparams.mirostat_eta = 0.1f;
    sparams.penalize_nl = true;
    sparams.ignore_eos = false;

    llama_sampling_context* smpl = llama_sampling_init(sparams);

    // Feed prompt tokens
    for (llama_token tok : inputTokens) {
        llama_sampling_accept(smpl, tok, true);
    }

    // Generation loop
    int generated = 0;
    std::string fullResponse;

    while (generated < maxTokens && wrapper->streaming) {
        llama_token nextTok = llama_sampling_sample(smpl, wrapper->ctx, nullptr);
        if (llama_token_is_eog(wrapper->model, nextTok)) break;

        llama_sampling_accept(smpl, nextTok, true);

        // Decode token to string
        char buf[256];
        int len = llama_token_to_piece(wrapper->model, nextTok, buf, sizeof(buf), 0, true);
        if (len > 0) {
            std::string piece(buf, len);
            fullResponse += piece;

            // Call Java callback
            JNIEnv* cbEnv = getEnv();
            if (cbEnv) {
                callTokenCallback(cbEnv, callbackRef, piece, false);
            }
        }

        generated++;

        // Evaluate the new token
        llama_batch batch = llama_batch_get_one(&nextTok, generated);
        if (llama_decode(wrapper->ctx, batch)) break;
    }

    // Final callback
    JNIEnv* cbEnv = getEnv();
    if (cbEnv) {
        callTokenCallback(cbEnv, callbackRef, "", true);
    }

    env->DeleteGlobalRef(callbackRef);
    llama_sampling_free(smpl);
    wrapper->streaming = false;
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_LlmEngine_nativeCancel(
    JNIEnv*, jobject,
    jlong jContext
) {
    auto* wrapper = reinterpret_cast<LlamaContext*>(jContext);
    if (wrapper) {
        wrapper->streaming = false;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_LlmEngine_nativeFree(
    JNIEnv*, jobject,
    jlong jContext
) {
    auto* wrapper = reinterpret_cast<LlamaContext*>(jContext);
    if (!wrapper) return;

    if (wrapper->ctx) llama_free(wrapper->ctx);
    if (wrapper->model) llama_free_model(wrapper->model);
    delete wrapper;
}

// Model metadata
extern "C" JNIEXPORT jstring JNICALL
Java_com_raphael_ondevice_LlmEngine_nativeGetModelInfo(
    JNIEnv* env, jobject,
    jlong jContext
) {
    auto* wrapper = reinterpret_cast<LlamaContext*>(jContext);
    if (!wrapper || !wrapper->model) return env->NewStringUTF("");

    char buf[1024];
    snprintf(buf, sizeof(buf),
        "n_vocab=%d, n_ctx_train=%d, n_embd=%d, n_layer=%d, n_head=%d",
        llama_n_vocab(wrapper->model),
        llama_n_ctx_train(wrapper->model),
        llama_n_embd(wrapper->model),
        llama_n_layer(wrapper->model),
        llama_n_head(wrapper->model)
    );
    return env->NewStringUTF(buf);
}