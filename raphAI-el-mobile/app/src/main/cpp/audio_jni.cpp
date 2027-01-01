/**
 * JNI Wrapper for Audio I/O + AEC + Resampling
 * Provides: AudioRecord (mic), AudioTrack (speaker), AEC, 8kHz<->16kHz resample
 */

#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <thread>
#include <atomic>
#include <memory>

#include <android/log.h>
#include <aaudio/AAudio.h>
#include <media/AudioRecord.h>
#include <media/AudioTrack.h>

// WebRTC AEC (if available)
#ifdef HAVE_WEBRTC_AEC
#include "webrtc/modules/audio_processing/audio_processing.h"
#include "webrtc/modules/audio_processing/include/audio_processing.h"
using webrtc::AudioProcessing;
#endif

// SpeexDSP fallback
#ifdef HAVE_SPEEXDSP
#include "speex/speex_echo.h"
#include "speex/speex_preprocess.h"
#endif

// Soxr resampler
#ifdef HAVE_SOXR
#include "soxr.h"
#endif

#define LOG_TAG "AudioJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// --- Audio Capture (Mic -> STT) ---

struct CaptureContext {
    AAudioStream* stream = nullptr;
    std::thread captureThread;
    std::atomic<bool> running{false};
    std::mutex callbackMutex;
    jobject javaCallback = nullptr;
    JavaVM* jvm = nullptr;
    int sampleRate = 16000;
    int framesPerBurst = 0;
    int channelCount = 1;

    // AEC
    #ifdef HAVE_WEBRTC_AEC
    std::unique_ptr<AudioProcessing> aec;
    #endif
    #ifdef HAVE_SPEEXDSP
    SpeexEchoState* echoState = nullptr;
    SpeexPreprocessState* preprocessState = nullptr;
    #endif

    // Reference signal (playback) for AEC
    std::vector<float> referenceBuffer;
    std::mutex referenceMutex;
};

static void captureCallback(AAudioStream* stream, void* userData, void* audioData, int32_t numFrames) {
    CaptureContext* ctx = static_cast<CaptureContext*>(userData);
    if (!ctx->running) return;

    float* input = static_cast<float*>(audioData);
    int frames = numFrames;

    // Apply AEC if reference available
    std::lock_guard<std::mutex> refLock(ctx->referenceMutex);
    if (!ctx->referenceBuffer.empty()) {
        #ifdef HAVE_WEBRTC_AEC
        if (ctx->aec) {
            // WebRTC AEC expects 10ms frames
            // ProcessFrame(input, reference, output)
        }
        #endif
        #ifdef HAVE_SPEEXDSP
        if (ctx->echoState && ctx->preprocessState) {
            speex_echo_cancellation(ctx->echoState, input, ctx->referenceBuffer.data(), input);
            speex_preprocess_run(ctx->preprocessState, input);
        }
        #endif
    }

    // Callback to Java with float PCM
    JNIEnv* env;
    if (ctx->jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
        std::lock_guard<std::mutex> cbLock(ctx->callbackMutex);
        if (ctx->javaCallback) {
            jclass cls = env->GetObjectClass(ctx->javaCallback);
            jmethodID mid = env->GetMethodID(cls, "onAudioCaptured", "([FI)V");
            if (mid) {
                jfloatArray arr = env->NewFloatArray(frames);
                env->SetFloatArrayRegion(arr, 0, frames, input);
                env->CallVoidMethod(ctx->javaCallback, mid, arr, frames);
                env->DeleteLocalRef(arr);
            }
            env->DeleteLocalRef(cls);
        }
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_raphael_ondevice_AudioManager_nativeStartCapture(
    JNIEnv* env, jobject,
    jobject jCallback,
    jint sampleRate,
    jint framesPerBuffer
) {
    auto* ctx = new CaptureContext();
    ctx->javaCallback = env->NewGlobalRef(jCallback);
    env->GetJavaVM(&ctx->jvm);
    ctx->sampleRate = sampleRate;
    ctx->framesPerBurst = framesPerBuffer;

    // Configure AAudio stream
    AAudioStreamBuilder* builder;
    AAudio_createStreamBuilder(&builder);
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_INPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setSampleRate(builder, sampleRate);
    AAudioStreamBuilder_setChannelCount(builder, 1);
    AAudioStreamBuilder_setFramesPerDataCallback(builder, framesPerBuffer);
    AAudioStreamBuilder_setDataCallback(builder, captureCallback, ctx);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);

    aaudio_result_t result = AAudioStreamBuilder_openStream(builder, &ctx->stream);
    AAudioStreamBuilder_delete(builder);

    if (result != AAUDIO_OK) {
        LOGE("Failed to open capture stream: %d", result);
        env->DeleteGlobalRef(ctx->javaCallback);
        delete ctx;
        return 0;
    }

    // Initialize AEC
    #ifdef HAVE_WEBRTC_AEC
    ctx->aec = std::make_unique<AudioProcessing>();
    AudioProcessing::Config cfg;
    cfg.echo_canceller.enabled = true;
    cfg.echo_canceller.mobile_mode = true;
    ctx->aec->ApplyConfig(cfg);
    #endif
    #ifdef HAVE_SPEEXDSP
    ctx->echoState = speex_echo_state_init(framesPerBuffer * 4, framesPerBuffer);
    ctx->preprocessState = speex_preprocess_state_init(framesPerBuffer, sampleRate);
    speex_preprocess_ctl(ctx->preprocessState, SPEEX_PREPROCESS_SET_ECHO_STATE, ctx->echoState);
    speex_preprocess_ctl(ctx->preprocessState, SPEEX_PREPROCESS_SET_DENOISE, &(int){1});
    speex_preprocess_ctl(ctx->preprocessState, SPEEX_PREPROCESS_SET_AGC, &(int){1});
    #endif

    result = AAudioStream_requestStart(ctx->stream);
    if (result != AAUDIO_OK) {
        LOGE("Failed to start capture: %d", result);
        AAudioStream_close(ctx->stream);
        env->DeleteGlobalRef(ctx->javaCallback);
        delete ctx;
        return 0;
    }

    ctx->running = true;
    LOGI("Capture started: %d Hz, %d frames", sampleRate, framesPerBuffer);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_AudioManager_nativeStopCapture(
    JNIEnv* env, jobject,
    jlong jContext
) {
    auto* ctx = reinterpret_cast<CaptureContext*>(jContext);
    if (!ctx) return;

    ctx->running = false;
    if (ctx->stream) {
        AAudioStream_requestStop(ctx->stream);
        AAudioStream_close(ctx->stream);
        ctx->stream = nullptr;
    }

    // Cleanup AEC
    #ifdef HAVE_SPEEXDSP
    if (ctx->echoState) speex_echo_state_destroy(ctx->echoState);
    if (ctx->preprocessState) speex_preprocess_state_destroy(ctx->preprocessState);
    #endif

    env->DeleteGlobalRef(ctx->javaCallback);
    delete ctx;
    LOGI("Capture stopped");
}

// Feed reference signal (playback) for AEC
extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_AudioManager_nativeFeedReference(
    JNIEnv* env, jobject,
    jlong jContext,
    jfloatArray jReference,
    jint length
) {
    auto* ctx = reinterpret_cast<CaptureContext*>(jContext);
    if (!ctx) return;

    jfloat* ref = env->GetFloatArrayElements(jReference, nullptr);
    std::lock_guard<std::mutex> lock(ctx->referenceMutex);
    ctx->referenceBuffer.assign(ref, ref + length);
    env->ReleaseFloatArrayElements(jReference, ref, JNI_ABORT);
}

// --- Audio Playback (TTS -> Speaker) ---

struct PlaybackContext {
    AAudioStream* stream = nullptr;
    std::mutex writeMutex;
    std::vector<float> buffer;
    std::atomic<bool> running{false};
    int sampleRate = 16000;
    int framesPerBurst = 0;
};

static aaudio_data_callback_result_t playbackCallback(
    AAudioStream* stream, void* userData, void* audioData, int32_t numFrames
) {
    PlaybackContext* ctx = static_cast<PlaybackContext*>(userData);
    if (!ctx->running) return AAUDIO_CALLBACK_RESULT_CONTINUE;

    float* output = static_cast<float*>(audioData);
    std::lock_guard<std::mutex> lock(ctx->writeMutex);

    if (ctx->buffer.size() >= static_cast<size_t>(numFrames)) {
        std::copy(ctx->buffer.begin(), ctx->buffer.begin() + numFrames, output);
        ctx->buffer.erase(ctx->buffer.begin(), ctx->buffer.begin() + numFrames);
    } else {
        // Underrun - fill with silence
        size_t avail = ctx->buffer.size();
        std::copy(ctx->buffer.begin(), ctx->buffer.end(), output);
        std::fill(output + avail, output + numFrames, 0.0f);
        ctx->buffer.clear();
    }

    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_raphael_ondevice_AudioManager_nativeStartPlayback(
    JNIEnv* env, jobject,
    jint sampleRate,
    jint framesPerBuffer
) {
    auto* ctx = new PlaybackContext();
    ctx->sampleRate = sampleRate;
    ctx->framesPerBurst = framesPerBuffer;

    AAudioStreamBuilder* builder;
    AAudio_createStreamBuilder(&builder);
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setSampleRate(builder, sampleRate);
    AAudioStreamBuilder_setChannelCount(builder, 1);
    AAudioStreamBuilder_setFramesPerDataCallback(builder, framesPerBuffer);
    AAudioStreamBuilder_setDataCallback(builder, playbackCallback, ctx);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);

    aaudio_result_t result = AAudioStreamBuilder_openStream(builder, &ctx->stream);
    AAudioStreamBuilder_delete(builder);

    if (result != AAUDIO_OK) {
        LOGE("Failed to open playback stream: %d", result);
        delete ctx;
        return 0;
    }

    result = AAudioStream_requestStart(ctx->stream);
    if (result != AAUDIO_OK) {
        LOGE("Failed to start playback: %d", result);
        AAudioStream_close(ctx->stream);
        delete ctx;
        return 0;
    }

    ctx->running = true;
    LOGI("Playback started: %d Hz, %d frames", sampleRate, framesPerBuffer);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_AudioManager_nativeWritePlayback(
    JNIEnv* env, jobject,
    jlong jContext,
    jfloatArray jPcm,
    jint length
) {
    auto* ctx = reinterpret_cast<PlaybackContext*>(jContext);
    if (!ctx) return;

    jfloat* pcm = env->GetFloatArrayElements(jPcm, nullptr);
    std::lock_guard<std::mutex> lock(ctx->writeMutex);
    ctx->buffer.insert(ctx->buffer.end(), pcm, pcm + length);
    env->ReleaseFloatArrayElements(jPcm, pcm, JNI_ABORT);
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_AudioManager_nativeStopPlayback(
    JNIEnv*, jobject,
    jlong jContext
) {
    auto* ctx = reinterpret_cast<PlaybackContext*>(jContext);
    if (!ctx) return;

    ctx->running = false;
    if (ctx->stream) {
        AAudioStream_requestStop(ctx->stream);
        AAudioStream_close(ctx->stream);
        ctx->stream = nullptr;
    }
    delete ctx;
    LOGI("Playback stopped");
}

// --- Resampling (8kHz <-> 16kHz) ---

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_raphael_ondevice_AudioManager_nativeResample16kTo8k(
    JNIEnv* env, jobject,
    jshortArray jPcm16k,
    jint length
) {
    jshort* in = env->GetShortArrayElements(jPcm16k, nullptr);
    int outLen = length / 2;
    std::vector<short> out(outLen);

    // Simple decimation by 2 with low-pass filter (simplified)
    for (int i = 0; i < outLen; i++) {
        float sum = in[i * 2] + in[i * 2 + 1];
        out[i] = static_cast<short>(sum * 0.5f);
    }

    env->ReleaseShortArrayElements(jPcm16k, in, JNI_ABORT);

    jshortArray result = env->NewShortArray(outLen);
    env->SetShortArrayRegion(result, 0, outLen, out.data());
    return result;
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_raphael_ondevice_AudioManager_nativeResample8kTo16k(
    JNIEnv* env, jobject,
    jshortArray jPcm8k,
    jint length
) {
    jshort* in = env->GetShortArrayElements(jPcm8k, nullptr);
    int outLen = length * 2;
    std::vector<short> out(outLen);

    // Simple linear interpolation
    for (int i = 0; i < outLen; i++) {
        float idx = i * 0.5f;
        int i0 = static_cast<int>(idx);
        int i1 = std::min(i0 + 1, length - 1);
        float t = idx - i0;
        out[i] = static_cast<short>(in[i0] * (1.0f - t) + in[i1] * t);
    }

    env->ReleaseShortArrayElements(jPcm8k, in, JNI_ABORT);

    jshortArray result = env->NewShortArray(outLen);
    env->SetShortArrayRegion(result, 0, outLen, out.data());
    return result;
}

// Mu-law conversion (for SIP audio)
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_raphael_ondevice_AudioManager_nativePcmToMuLaw(
    JNIEnv* env, jobject,
    jshortArray jPcm
) {
    jshort* pcm = env->GetShortArrayElements(jPcm, nullptr);
    jsize len = env->GetArrayLength(jPcm);
    std::vector<jbyte> mulaw(len);

    for (int i = 0; i < len; i++) {
        int16_t sample = pcm[i];
        // Mu-law encode
        int sign = (sample >> 8) & 0x80;
        if (sign) sample = -sample;
        if (sample > 32635) sample = 32635;

        int exponent = 7;
        for (int exp = 7; exp >= 0; exp--) {
            if (sample >= (0x1F << exp)) {
                exponent = exp;
                break;
            }
        }
        int mantissa = (sample >> (exponent + 3)) & 0x0F;
        uint8_t mu = ~(sign | (exponent << 4) | mantissa);
        mulaw[i] = static_cast<jbyte>(mu);
    }

    env->ReleaseShortArrayElements(jPcm, pcm, JNI_ABORT);

    jbyteArray result = env->NewByteArray(len);
    env->SetByteArrayRegion(result, 0, len, mulaw.data());
    return result;
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_com_raphael_ondevice_AudioManager_nativeMuLawToPcm(
    JNIEnv* env, jobject,
    jbyteArray jMuLaw
) {
    jbyte* mulaw = env->GetByteArrayElements(jMuLaw, nullptr);
    jsize len = env->GetArrayLength(jMuLaw);
    std::vector<jshort> pcm(len);

    for (int i = 0; i < len; i++) {
        uint8_t u = static_cast<uint8_t>(mulaw[i]);
        // Mu-law decode
        int16_t s = u ^ 0xFF;
        int sign = s & 0x80;
        s = s ^ 0xFF;
        int exp = (s >> 4) & 0x07;
        int mant = s & 0x0F;
        int sample = ((mant << 3) + 0x84) << exp;
        sample = sign ? -sample : sample;
        pcm[i] = static_cast<jshort>(sample);
    }

    env->ReleaseByteArrayElements(jMuLaw, mulaw, JNI_ABORT);

    jshortArray result = env->NewShortArray(len);
    env->SetShortArrayRegion(result, 0, len, pcm.data());
    return result;
}