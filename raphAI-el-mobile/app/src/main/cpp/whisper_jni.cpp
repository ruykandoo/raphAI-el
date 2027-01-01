/**
 * JNI Wrapper for whisper.cpp (STT)
 * Provides: init, transcribe (PCM 16kHz -> text), free
 */

#include <jni.h>
#include <string>
#include <vector>
#include <mutex>

#include "whisper.h"

// Context wrapper
struct WhisperContext {
    whisper_context* ctx = nullptr;
    whisper_full_params params;
    std::mutex mtx;
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_raphael_ondevice_SttEngine_nativeInit(
    JNIEnv* env, jobject,
    jstring jModelPath,
    jint nThreads
) {
    const char* modelPath = env->GetStringUTFChars(jModelPath, nullptr);

    // Whisper context params
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = true;  // Vulkan/Metal/CPU

    whisper_context* ctx = whisper_init_from_file_with_params(modelPath, cparams);
    env->ReleaseStringUTFChars(jModelPath, modelPath);

    if (!ctx) {
        return 0;
    }

    auto* wrapper = new WhisperContext();
    wrapper->ctx = ctx;

    // Default full params for streaming/voice
    wrapper->params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wrapper->params.strategy = WHISPER_SAMPLING_GREEDY;
    wrapper->params.n_threads = nThreads > 0 ? nThreads : std::thread::hardware_concurrency();
    wrapper->params.language = "en";
    wrapper->params.translate = false;
    wrapper->params.no_context = true;
    wrapper->params.single_segment = true;
    wrapper->params.print_special = false;
    wrapper->params.print_progress = false;
    wrapper->params.print_realtime = false;
    wrapper->params.print_timestamps = false;
    wrapper->params.token_timestamps = false;
    wrapper->params.thold_pt = 0.01f;
    wrapper->params.thold_ptsum = 0.01f;
    wrapper->params.max_len = 0;
    wrapper->params.split_on_word = true;
    wrapper->params.max_tokens = 0;
    wrapper->params.speed_up = false;
    wrapper->params.audio_ctx = 0;

    return reinterpret_cast<jlong>(wrapper);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_raphael_ondevice_SttEngine_nativeTranscribe(
    JNIEnv* env, jobject,
    jlong jContext,
    jshortArray jPcm16k,
    jint length
) {
    auto* wrapper = reinterpret_cast<WhisperContext*>(jContext);
    if (!wrapper || !wrapper->ctx) return env->NewStringUTF("");

    std::lock_guard<std::mutex> lock(wrapper->mtx);

    // Get PCM data (16-bit signed, 16kHz mono)
    jshort* pcm = env->GetShortArrayElements(jPcm16k, nullptr);
    std::vector<float> audio(length);
    for (int i = 0; i < length; i++) {
        audio[i] = pcm[i] / 32768.0f;  // Convert to [-1, 1]
    }
    env->ReleaseShortArrayElements(jPcm16k, pcm, JNI_ABORT);

    // Run inference
    if (whisper_full(wrapper->ctx, wrapper->params, audio.data(), audio.size()) != 0) {
        return env->NewStringUTF("");
    }

    // Collect segments
    std::string result;
    int nSegments = whisper_full_n_segments(wrapper->ctx);
    for (int i = 0; i < nSegments; i++) {
        const char* text = whisper_full_get_segment_text(wrapper->ctx, i);
        if (text && *text) {
            if (!result.empty()) result += " ";
            result += text;
        }
    }

    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_raphael_ondevice_SttEngine_nativeTranscribeMuLaw(
    JNIEnv* env, jobject,
    jlong jContext,
    jbyteArray jMuLaw8k,
    jint length
) {
    auto* wrapper = reinterpret_cast<WhisperContext*>(jContext);
    if (!wrapper || !wrapper->ctx) return env->NewStringUTF("");

    std::lock_guard<std::mutex> lock(wrapper->mtx);

    // Get mu-law data (8kHz, 8-bit)
    jbyte* mulaw = env->GetByteArrayElements(jMuLaw8k, nullptr);

    // Convert mu-law 8kHz -> float 16kHz
    // Step 1: mu-law -> linear PCM 8kHz
    std::vector<float> pcm8k(length);
    for (int i = 0; i < length; i++) {
        uint8_t u = static_cast<uint8_t>(mulaw[i]);
        // Mu-law decode
        int16_t s = u ^ 0xFF;
        int sign = s & 0x80;
        s = s ^ 0xFF;
        int exp = (s >> 4) & 0x07;
        int mant = s & 0x0F;
        int sample = ((mant << 3) + 0x84) << exp;
        sample = sign ? -sample : sample;
        pcm8k[i] = sample / 32768.0f;
    }
    env->ReleaseByteArrayElements(jMuLaw8k, mulaw, JNI_ABORT);

    // Step 2: Resample 8kHz -> 16kHz (simple linear interpolation)
    std::vector<float> audio(length * 2);
    for (int i = 0; i < length * 2; i++) {
        float idx = i * 0.5f;
        int i0 = static_cast<int>(idx);
        int i1 = std::min(i0 + 1, length - 1);
        float t = idx - i0;
        audio[i] = pcm8k[i0] * (1.0f - t) + pcm8k[i1] * t;
    }

    // Run inference
    if (whisper_full(wrapper->ctx, wrapper->params, audio.data(), audio.size()) != 0) {
        return env->NewStringUTF("");
    }

    // Collect segments
    std::string result;
    int nSegments = whisper_full_n_segments(wrapper->ctx);
    for (int i = 0; i < nSegments; i++) {
        const char* text = whisper_full_get_segment_text(wrapper->ctx, i);
        if (text && *text) {
            if (!result.empty()) result += " ";
            result += text;
        }
    }

    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SttEngine_nativeFree(
    JNIEnv*, jobject,
    jlong jContext
) {
    auto* wrapper = reinterpret_cast<WhisperContext*>(jContext);
    if (!wrapper) return;

    if (wrapper->ctx) whisper_free(wrapper->ctx);
    delete wrapper;
}

// Set language at runtime
extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SttEngine_nativeSetLanguage(
    JNIEnv* env, jobject,
    jlong jContext,
    jstring jLang
) {
    auto* wrapper = reinterpret_cast<WhisperContext*>(jContext);
    if (!wrapper) return;

    const char* lang = env->GetStringUTFChars(jLang, nullptr);
    wrapper->params.language = lang;
    env->ReleaseStringUTFChars(jLang, lang);
}