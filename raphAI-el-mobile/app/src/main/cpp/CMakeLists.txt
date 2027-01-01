cmake_minimum_required(VERSION 3.22)
project(raphAI_el_mobile_native LANGUAGES C CXX)

# ---- C++ Standard ----
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# ---- Android Toolchain ----
if(ANDROID)
    set(CMAKE_ANDROID_NDK_TOOLCHAIN_VERSION "clang")
    set(CMAKE_ANDROID_STL "c++_shared")
    # Optimize for Snapdragon 7s Gen 2 (Cortex-A710 + A510)
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -DNDEBUG -fvisibility=hidden")
    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -DNDEBUG -fvisibility=hidden")
    # Vulkan for GPU acceleration
    find_library(VULKAN vulkan)
endif()

# ---- Output Directories ----
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/jniLibs/${ANDROID_ABI})
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/bin)

# ---- Common Includes ----
include_directories(${CMAKE_CURRENT_SOURCE_DIR}/include)

# ============================================================
# 1. GGML / LLAMA.CPP (Core LLM Backend)
# ============================================================
# Expects source at: ${CMAKE_SOURCE_DIR}/../../../native/llama.cpp
set(LLAMA_CPP_ROOT ${CMAKE_SOURCE_DIR}/../../../native/llama.cpp)

if(EXISTS ${LLAMA_CPP_ROOT}/CMakeLists.txt)
    add_subdirectory(${LLAMA_CPP_ROOT} llama_build)

    # GGML and llama are built as static libs by llama.cpp's CMake
    # We'll link against them in our JNI wrapper
    set(LLAMA_LIBS ggml llama common)
else()
    message(WARNING "llama.cpp not found at ${LLAMA_CPP_ROOT}. Skipping LLM backend.")
    set(LLAMA_LIBS "")
endif()

# ============================================================
# 2. WHISPER.CPP (STT Backend)
# ============================================================
# whisper.cpp is part of llama.cpp repo, built as 'whisper' target
if(TARGET whisper)
    list(APPEND LLAMA_LIBS whisper)
endif()

# ============================================================
# 3. SHERPA-ONNX (Piper TTS Backend)
# ============================================================
set(SHERPA_ONNX_ROOT ${CMAKE_SOURCE_DIR}/../../../native/sherpa-onnx)

if(EXISTS ${SHERPA_ONNX_ROOT}/CMakeLists.txt)
    add_subdirectory(${SHERPA_ONNX_ROOT} sherpa_build)
    set(SHERPA_LIBS sherpa-onnx)
else()
    message(WARNING "sherpa-onnx not found at ${SHERPA_ONNX_ROOT}. Skipping TTS backend.")
    set(SHERPA_LIBS "")
endif()

# ============================================================
# 4. PJSIP (SIP Stack)
# ============================================================
set(PJSIP_ROOT ${CMAKE_SOURCE_DIR}/../../../native/pjproject)

if(EXISTS ${PJSIP_ROOT}/build.mak)
    # pjsip uses its own build system; we'll build it externally and link prebuilts
    # Or use the CMake port if available
    message(STATUS "PJSIP found at ${PJSIP_ROOT}. Using prebuilt static libs.")
    # Define imported targets for pjsip static libs
    set(PJSIP_LIBS
        pjsua2
        pjsip
        pjsip_ua
        pjsip_simple
        pjmedia
        pjmedia_codec
        pjmedia_audiodev
        pjnath
        pjlib-util
        pj
    )
    # We'll link these via find_library or imported targets
else()
    message(WARNING "PJSIP not found at ${PJSIP_ROOT}. Skipping SIP stack.")
    set(PJSIP_LIBS "")
endif()

# ============================================================
# 5. WEBAUDIO / AEC (Acoustic Echo Cancellation)
# ============================================================
set(WEBRTC_AEC_ROOT ${CMAKE_SOURCE_DIR}/../../../native/webrtc-audio-processing)

if(EXISTS ${WEBRTC_AEC_ROOT}/CMakeLists.txt)
    add_subdirectory(${WEBRTC_AEC_ROOT} webrtc_build)
    set(WEBRTC_LIBS webrtc_audio_processing)
else()
    # Fallback: speexdsp (simpler AEC)
    set(SPEEXDSP_ROOT ${CMAKE_SOURCE_DIR}/../../../native/speexdsp)
    if(EXISTS ${SPEEXDSP_ROOT}/CMakeLists.txt)
        add_subdirectory(${SPEEXDSP_ROOT} speex_build)
        set(WEBRTC_LIBS speexdsp)
    else()
        message(WARNING "No AEC library found. Audio quality may suffer.")
        set(WEBRTC_LIBS "")
    endif()
endif()

# ============================================================
# 6. RESAMPLER (soxr or speexdsp)
# ============================================================
set(SOXR_ROOT ${CMAKE_SOURCE_DIR}/../../../native/soxr)
if(EXISTS ${SOXR_ROOT}/CMakeLists.txt)
    add_subdirectory(${SOXR_ROOT} soxr_build)
    set(RESAMPLE_LIBS soxr)
else()
    # Use speexdsp resampler if available
    if(TARGET speexdsp)
        set(RESAMPLE_LIBS speexdsp)
    else()
        message(WARNING "No resampler found. 8kHz<->16kHz conversion unavailable.")
        set(RESAMPLE_LIBS "")
    endif()
endif()

# ============================================================
# 7. OUR JNI WRAPPERS (The actual shared libraries loaded by Android)
# ============================================================

# ---- llama_jni.cpp ----
add_library(llama_jni SHARED
    llama_jni.cpp
)
target_link_libraries(llama_jni
    PRIVATE
        ${LLAMA_LIBS}
        ${CMAKE_DL_LIBS}
        ${CMAKE_THREAD_LIBS_INIT}
        ${VULKAN}
        log
)
target_include_directories(llama_jni PRIVATE
    ${LLAMA_CPP_ROOT}/include
    ${LLAMA_CPP_ROOT}/ggml/include
    ${LLAMA_CPP_ROOT}/common
)

# ---- whisper_jni.cpp ----
add_library(whisper_jni SHARED
    whisper_jni.cpp
)
target_link_libraries(whisper_jni
    PRIVATE
        ${LLAMA_LIBS}  # whisper is built as part of llama.cpp
        ${CMAKE_DL_LIBS}
        log
)
target_include_directories(whisper_jni PRIVATE
    ${LLAMA_CPP_ROOT}/include
    ${LLAMA_CPP_ROOT}/examples/whisper
)

# ---- piper_jni.cpp ----
add_library(piper_jni SHARED
    piper_jni.cpp
)
target_link_libraries(piper_jni
    PRIVATE
        ${SHERPA_LIBS}
        ${CMAKE_DL_LIBS}
        log
)
target_include_directories(piper_jni PRIVATE
    ${SHERPA_ONNX_ROOT}/src
)

# ---- pjsip_jni.cpp ----
add_library(pjsip_jni SHARED
    pjsip_jni.cpp
)
target_link_libraries(pjsip_jni
    PRIVATE
        ${PJSIP_LIBS}
        ${CMAKE_DL_LIBS}
        log
        OpenSLES  # Android audio
)
target_include_directories(pjsip_jni PRIVATE
    ${PJSIP_ROOT}/pjlib/include
    ${PJSIP_ROOT}/pjlib-util/include
    ${PJSIP_ROOT}/pjmedia/include
    ${PJSIP_ROOT}/pjsip/include
    ${PJSIP_ROOT}/pjnath/include
    ${PJSIP_ROOT}/pjsua2/include
)

# ---- audio_jni.cpp (AudioRecord/Track + AEC + Resample) ----
add_library(audio_jni SHARED
    audio_jni.cpp
)
target_link_libraries(audio_jni
    PRIVATE
        ${WEBRTC_LIBS}
        ${RESAMPLE_LIBS}
        ${CMAKE_DL_LIBS}
        log
        OpenSLES
        android
        mediandk
)
target_include_directories(audio_jni PRIVATE
    ${WEBRTC_AEC_ROOT}
    ${SOXR_ROOT}/include
)

# ============================================================
# 8. FIND SYSTEM LIBRARIES
# ============================================================
find_library(LOG_LIB log)
find_library(ANDROID_LIB android)
find_library(OPENSLES_LIB OpenSLES)
find_library(MEDIANDK_LIB mediandk)