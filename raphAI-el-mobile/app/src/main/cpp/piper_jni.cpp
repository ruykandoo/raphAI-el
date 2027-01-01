/**
 * JNI Wrapper for sherpa-onnx (Piper TTS)
 * Provides: init, synthesize (text -> WAV PCM), free
 */

#include <jni.h>
#include <string>
#include <vector>
#include <mutex>

#include "sherpa-onnx/c-api/csrc/sherpa-onnx.h"

// Context wrapper
struct PiperContext {
    SherpaOnnxTts* tts = nullptr;
    SherpaOnnxTtsConfig config;
    std::mutex mtx;
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_raphael_ondevice_TtsEngine_nativeInit(
    JNIEnv* env, jobject,
    jstring jModelPath,
    jstring jTokensPath,
    jstring jDataDir,
    jfloat noiseScale,
    jfloat noiseScaleW,
    jfloat lengthScale
) {
    const char* modelPath = env->GetStringUTFChars(jModelPath, nullptr);
    const char* tokensPath = env->GetStringUTFChars(jTokensPath, nullptr);
    const char* dataDir = jDataDir ? env->GetStringUTFChars(jDataDir, nullptr) : "";

    SherpaOnnxTtsConfig config = sherpa_onnx_tts_config_default();
    config.model.piper.model = modelPath;
    config.model.piper.tokens = tokensPath;
    config.model.piper.data_dir = dataDir;
    config.model.piper.noise_scale = noiseScale;
    config.model.piper.noise_scale_w = noiseScaleW;
    config.model.piper.length_scale = lengthScale;
    config.model.piper.num_threads = std::thread::hardware_concurrency();
    config.model.piper.debug = 0;
    config.model.provider = "cpu";  // or "vulkan" if available
    config.rule_fsts = "";
    config.rule_fars = "";
    config.max_num_sentences = 1;

    SherpaOnnxTts* tts = sherpa_onnx_tts_create(&config);
    env->ReleaseStringUTFChars(jModelPath, modelPath);
    env->ReleaseStringUTFChars(jTokensPath, tokensPath);
    if (jDataDir) env->ReleaseStringUTFChars(jDataDir, dataDir);

    if (!tts) {
        return 0;
    }

    auto* wrapper = new PiperContext();
    wrapper->tts = tts;
    wrapper->config = config;

    return reinterpret_cast<jlong>(wrapper);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_raphael_ondevice_TtsEngine_nativeSynthesize(
    JNIEnv* env, jobject,
    jlong jContext,
    jstring jText,
    jint sampleRate
) {
    auto* wrapper = reinterpret_cast<PiperContext*>(jContext);
    if (!wrapper || !wrapper->tts) return nullptr;

    std::lock_guard<std::mutex> lock(wrapper->mtx);

    const char* text = env->GetStringUTFChars(jText, nullptr);

    // Generate audio
    const SherpaOnnxGeneratedAudio* audio = sherpa_onnx_tts_generate(wrapper->tts, text, sampleRate);
    env->ReleaseStringUTFChars(jText, text);

    if (!audio || !audio->samples || audio->n == 0) {
        if (audio) sherpa_onnx_destroy_generated_audio(audio);
        return nullptr;
    }

    // Convert float samples to 16-bit PCM bytes
    int numSamples = audio->n;
    std::vector<int16_t> pcm(numSamples);
    for (int i = 0; i < numSamples; i++) {
        float s = audio->samples[i];
        s = std::max(-1.0f, std::min(1.0f, s));
        pcm[i] = static_cast<int16_t>(s * 32767.0f);
    }

    sherpa_onnx_destroy_generated_audio(audio);

    // Return as byte array (WAV PCM raw, caller adds WAV header if needed)
    jbyteArray result = env->NewByteArray(numSamples * 2);
    env->SetByteArrayRegion(result, 0, numSamples * 2, reinterpret_cast<jbyte*>(pcm.data()));
    return result;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_raphael_ondevice_TtsEngine_nativeSynthesizeStreaming(
    JNIEnv* env, jobject,
    jlong jContext,
    jstring jText,
    jint sampleRate,
    jint chunkSize
) {
    auto* wrapper = reinterpret_cast<PiperContext*>(jContext);
    if (!wrapper || !wrapper->tts) return nullptr;

    std::lock_guard<std::mutex> lock(wrapper->mtx);

    const char* text = env->GetStringUTFChars(jText, nullptr);

    // Streaming synthesis
    SherpaOnnxTtsStream* stream = sherpa_onnx_tts_create_stream(wrapper->tts);
    if (!stream) {
        env->ReleaseStringUTFChars(jText, text);
        return nullptr;
    }

    sherpa_onnx_tts_stream_push_text(stream, text);
    sherpa_onnx_tts_stream_finish_push_text(stream);
    env->ReleaseStringUTFChars(jText, text);

    std::vector<jbyteArray> chunks;

    while (true) {
        const SherpaOnnxGeneratedAudio* audio = sherpa_onnx_tts_stream_generate(stream, chunkSize);
        if (!audio || !audio->samples || audio->n == 0) {
            if (audio) sherpa_onnx_destroy_generated_audio(audio);
            break;
        }

        int numSamples = audio->n;
        std::vector<int16_t> pcm(numSamples);
        for (int i = 0; i < numSamples; i++) {
            float s = audio->samples[i];
            s = std::max(-1.0f, std::min(1.0f, s));
            pcm[i] = static_cast<int16_t>(s * 32767.0f);
        }

        jbyteArray chunk = env->NewByteArray(numSamples * 2);
        env->SetByteArrayRegion(chunk, 0, numSamples * 2, reinterpret_cast<jbyte*>(pcm.data()));
        chunks.push_back(chunk);

        sherpa_onnx_destroy_generated_audio(audio);

        if (!sherpa_onnx_tts_stream_is_finished(stream)) break;
    }

    sherpa_onnx_tts_stream_destroy(stream);

    // Return array of byte arrays
    jclass byteArrayClass = env->FindClass("[B");
    jobjectArray result = env->NewObjectArray(chunks.size(), byteArrayClass, nullptr);
    for (size_t i = 0; i < chunks.size(); i++) {
        env->SetObjectArrayElement(result, i, chunks[i]);
        env->DeleteLocalRef(chunks[i]);
    }
    env->DeleteLocalRef(byteArrayClass);

    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_TtsEngine_nativeFree(
    JNIEnv*, jobject,
    jlong jContext
) {
    auto* wrapper = reinterpret_cast<PiperContext*>(jContext);
    if (!wrapper) return;

    if (wrapper->tts) sherpa_onnx_tts_destroy(wrapper->tts);
    delete wrapper;
}

// Get available voices/speakers
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_raphael_ondevice_TtsEngine_nativeGetSpeakers(
    JNIEnv* env, jobject,
    jlong jContext
) {
    auto* wrapper = reinterpret_cast<PiperContext*>(jContext);
    if (!wrapper || !wrapper->tts) return nullptr;

    int n = sherpa_onnx_tts_get_num_speakers(wrapper->tts);
    if (n <= 0) return nullptr;

    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(n, stringClass, nullptr);

    for (int i = 0; i < n; i++) {
        const char* name = sherpa_onnx_tts_get_speaker_name(wrapper->tts, i);
        if (name) {
            env->SetObjectArrayElement(result, i, env->NewStringUTF(name));
        }
    }
    env->DeleteLocalRef(stringClass);
    return result;
}

// Set speaker
extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_TtsEngine_nativeSetSpeaker(
    JNIEnv*, jobject,
    jlong jContext,
    jint speakerId
) {
    auto* wrapper = reinterpret_cast<PiperContext*>(jContext);
    if (!wrapper || !wrapper->tts) return;

    sherpa_onnx_tts_set_speaker(wrapper->tts, speakerId);
}