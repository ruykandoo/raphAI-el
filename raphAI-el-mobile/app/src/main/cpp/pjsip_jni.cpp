/**
 * JNI Wrapper for PJSIP (SIP Stack)
 * Provides: account registration, call control, audio media bridge
 */

#include <jni.h>
#include <string>
#include <mutex>
#include <map>
#include <functional>

#include <pjsua2.hpp>
#include <pjlib.h>
#include <pjlib-util.h>
#include <pjmedia.h>
#include <pjsip.h>
#include <pjsua_lib.h>
#include <pjsua.h>

// Global JavaVM for callbacks
static JavaVM* g_jvm = nullptr;
static jobject g_sip_listener = nullptr;
static jmethodID g_on_call_state = nullptr;
static jmethodID g_on_incoming_call = nullptr;
static jmethodID g_on_audio_frame = nullptr;
static jmethodID g_on_reg_state = nullptr;

// Call info
struct CallInfo {
    int callId = -1;
    pj::Call* call = nullptr;
    pj::AudioMediaPlayer* player = nullptr;
    pj::AudioMediaRecorder* recorder = nullptr;
    bool active = false;
};

static std::mutex g_calls_mutex;
static std::map<int, CallInfo> g_calls;
static int g_next_call_id = 1;
static pj::Endpoint* g_ep = nullptr;
static pj::Account* g_acc = nullptr;
static bool g_initialized = false;

// --- JNI Helpers ---

static JNIEnv* getEnv() {
    JNIEnv* env;
    jint res = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (res == JNI_EDETACHED) {
        if (g_jvm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
    }
    return env;
}

static void callJavaVoid(JNIEnv* env, jobject obj, jmethodID method, ...) {
    if (!env || !obj || !method) return;
    va_list args;
    va_start(args, method);
    // For simplicity, we only handle specific signatures
    va_end(args);
}

// --- PJSIP Callback Classes ---

class CallCallback : public pj::CallCallback {
public:
    CallCallback(int callId) : callId_(callId) {}

    virtual void onCallState(pj::OnCallStateParam& prm) {
        JNIEnv* env = getEnv();
        if (!env) return;

        pj::CallInfo ci = call_->getInfo();
        int state = static_cast<int>(ci.state);
        std::string remoteUri = ci.remoteUri;

        env->CallVoidMethod(g_sip_listener, g_on_call_state, callId_, state, env->NewStringUTF(remoteUri.c_str()));
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    virtual void onCallMediaState(pj::OnCallMediaStateParam& prm) {
        pj::CallInfo ci = call_->getInfo();
        for (unsigned i = 0; i < ci.media.size(); i++) {
            if (ci.media[i].type == PJMEDIA_TYPE_AUDIO &&
                ci.media[i].status == PJSUA_CALL_MEDIA_ACTIVE) {
                // Connect audio to conference bridge
                pj::AudioMedia audMed = call_->getMedia(i);
                // Bridge to/from our custom audio ports
                // TODO: Connect to Java audio pipeline
            }
        }
    }

    virtual void onStreamCreated(pj::OnStreamCreatedParam& prm) {
        // Audio stream created
    }

    virtual void onStreamDestroyed(pj::OnStreamDestroyedParam& prm) {
        // Audio stream destroyed
    }

private:
    int callId_;
    pj::Call* call_ = nullptr;
};

class AccountCallback : public pj::AccountCallback {
public:
    virtual void onRegState(pj::OnRegStateParam& prm) {
        JNIEnv* env = getEnv();
        if (!env) return;

        bool active = prm.success;
        int code = prm.code;
        std::string reason = prm.reason;

        env->CallVoidMethod(g_sip_listener, g_on_reg_state, active, code, env->NewStringUTF(reason.c_str()));
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    virtual void onIncomingCall(pj::OnIncomingCallParam& prm) {
        JNIEnv* env = getEnv();
        if (!env) return;

        // Auto-answer or notify Java
        int callId;
        {
            std::lock_guard<std::mutex> lock(g_calls_mutex);
            callId = g_next_call_id++;
        }

        pj::Call* call = new pj::Call(*g_acc, prm.callId);
        CallCallback* cb = new CallCallback(callId);

        CallInfo info;
        info.callId = callId;
        info.call = call;
        info.active = true;

        {
            std::lock_guard<std::mutex> lock(g_calls_mutex);
            g_calls[callId] = info;
        }

        call->setCallback(cb);

        // Notify Java
        pj::CallInfo ci = call->getInfo();
        env->CallVoidMethod(g_sip_listener, g_on_incoming_call, callId, env->NewStringUTF(ci.remoteUri.c_str()));
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
};

// --- JNI Exports ---

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    JNIEnv* env;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    // Find listener class: com.raphael.ondevice.SipManager$SipListener
    jclass cls = env->FindClass("com/raphael/ondevice/SipManager$SipListener");
    if (!cls) return JNI_ERR;

    g_on_call_state = env->GetMethodID(cls, "onCallState", "(IIILjava/lang/String;)V");
    g_on_incoming_call = env->GetMethodID(cls, "onIncomingCall", "(ILjava/lang/String;)V");
    g_on_audio_frame = env->GetMethodID(cls, "onAudioFrame", "(I[B)V");
    g_on_reg_state = env->GetMethodID(cls, "onRegState", "(ZILjava/lang/String;)V");

    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeInit(
    JNIEnv* env, jobject,
    jobject jListener
) {
    if (g_initialized) return;

    g_sip_listener = env->NewGlobalRef(jListener);

    // Create endpoint
    g_ep = new pj::Endpoint();
    g_ep->libCreate();

    // Initialize with default config
    pj::EpConfig epConfig;
    epConfig.uaConfig.threadCnt = 1;
    epConfig.uaConfig.mainThreadOnly = true;
    epConfig.logConfig.level = 4;
    epConfig.logConfig.consoleLevel = 4;
    epConfig.medConfig.clockRate = 16000;
    epConfig.medConfig.sndClockRate = 16000;
    epConfig.medConfig.channelCount = 1;
    epConfig.medConfig.audioFramePtime = 20;

    g_ep->libInit(epConfig);

    // Create UDP transport
    pj::TransportConfig tcfg;
    tcfg.port = 5060;
    g_ep->transportCreate(PJSIP_TRANSPORT_UDP, tcfg);

    // Start library
    g_ep->libStart();

    g_initialized = true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeRegister(
    JNIEnv* env, jobject,
    jstring jServer,
    jint port,
    jstring jUser,
    jstring jPass,
    jstring jTransport
) {
    if (!g_initialized) return;

    const char* server = env->GetStringUTFChars(jServer, nullptr);
    const char* user = env->GetStringUTFChars(jUser, nullptr);
    const char* pass = env->GetStringUTFChars(jPass, nullptr);
    const char* transport = env->GetStringUTFChars(jTransport, nullptr);

    // Account config
    pj::AccountConfig accCfg;
    accCfg.idUri = "sip:" + std::string(user) + "@" + std::string(server);
    accCfg.regConfig.registrarUri = "sip:" + std::string(server) + ":" + std::to_string(port) + ";transport=" + std::string(transport);
    accCfg.sipConfig.authCreds.push_back(pj::AuthCredInfo("digest", "*", user, 0, pass));

    // Create account
    g_acc = new pj::Account();
    AccountCallback* accCb = new AccountCallback();
    g_acc->create(accCfg, true);
    g_acc->setCallback(accCb);

    env->ReleaseStringUTFChars(jServer, server);
    env->ReleaseStringUTFChars(jUser, user);
    env->ReleaseStringUTFChars(jPass, pass);
    env->ReleaseStringUTFChars(jTransport, transport);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_raphael_ondevice_SipManager_nativeMakeCall(
    JNIEnv* env, jobject,
    jstring jUri
) {
    if (!g_initialized || !g_acc) return -1;

    const char* uri = env->GetStringUTFChars(jUri, nullptr);

    int callId;
    {
        std::lock_guard<std::mutex> lock(g_calls_mutex);
        callId = g_next_call_id++;
    }

    pj::Call* call = new pj::Call(*g_acc);
    CallCallback* cb = new CallCallback(callId);

    CallInfo info;
    info.callId = callId;
    info.call = call;
    info.active = true;

    {
        std::lock_guard<std::mutex> lock(g_calls_mutex);
        g_calls[callId] = info;
    }

    call->setCallback(cb);

    pj::CallOpParam prm;
    prm.opt.audioCount = 1;
    prm.opt.videoCount = 0;
    call->makeCall(uri, prm);

    env->ReleaseStringUTFChars(jUri, uri);
    return callId;
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeAnswerCall(
    JNIEnv*, jobject,
    jint callId
) {
    std::lock_guard<std::mutex> lock(g_calls_mutex);
    auto it = g_calls.find(callId);
    if (it != g_calls.end() && it->second.call) {
        pj::CallOpParam prm;
        prm.statusCode = 200;
        it->second.call->answer(prm);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeHangupCall(
    JNIEnv*, jobject,
    jint callId
) {
    std::lock_guard<std::mutex> lock(g_calls_mutex);
    auto it = g_calls.find(callId);
    if (it != g_calls.end() && it->second.call) {
        pj::CallOpParam prm;
        it->second.call->hangup(prm);
        delete it->second.call;
        g_calls.erase(it);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeWriteAudio(
    JNIEnv* env, jobject,
    jint callId,
    jbyteArray jPcm
) {
    std::lock_guard<std::mutex> lock(g_calls_mutex);
    auto it = g_calls.find(callId);
    if (it == g_calls.end() || !it->second.call) return;

    // Get PCM data
    jbyte* pcm = env->GetByteArrayElements(jPcm, nullptr);
    jsize len = env->GetArrayLength(jPcm);

    // Write to pjsip conference bridge / call media
    // This is simplified - real implementation uses pjmedia_port
    // TODO: Implement proper audio media port

    env->ReleaseByteArrayElements(jPcm, pcm, JNI_ABORT);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_raphael_ondevice_SipManager_nativeReadAudio(
    JNIEnv* env, jobject,
    jint callId,
    jint maxBytes
) {
    std::lock_guard<std::mutex> lock(g_calls_mutex);
    auto it = g_calls.find(callId);
    if (it == g_calls.end() || !it->second.call) return nullptr;

    // Read from pjsip conference bridge / call media
    // TODO: Implement proper audio media port
    // For now return empty
    return env->NewByteArray(0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeSetAudioDevices(
    JNIEnv*, jobject,
    jint captureId,
    jint playbackId
) {
    // Set audio devices in pjsua
    // pjsua_set_snd_dev(captureId, playbackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_raphael_ondevice_SipManager_nativeShutdown(
    JNIEnv* env, jobject
) {
    if (!g_initialized) return;

    // Cleanup calls
    {
        std::lock_guard<std::mutex> lock(g_calls_mutex);
        for (auto& [id, info] : g_calls) {
            if (info.call) delete info.call;
        }
        g_calls.clear();
    }

    if (g_acc) {
        g_acc->shutdown();
        delete g_acc;
        g_acc = nullptr;
    }

    if (g_ep) {
        g_ep->libDestroy();
        delete g_ep;
        g_ep = nullptr;
    }

    if (g_sip_listener) {
        env->DeleteGlobalRef(g_sip_listener);
        g_sip_listener = nullptr;
    }

    g_initialized = false;
}