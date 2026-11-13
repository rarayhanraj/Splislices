cmake_minimum_required(VERSION 3.22.1)
project("splislices-audio" CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Enable Oboe prefab
find_package(oboe REQUIRED CONFIG)

# SoundTouch sources
set(SOUNDTOUCH_DIR ${CMAKE_CURRENT_SOURCE_DIR}/soundtouch)
include_directories(
    ${SOUNDTOUCH_DIR}/include
    ${SOUNDTOUCH_DIR}/source/SoundTouch
    ${CMAKE_CURRENT_SOURCE_DIR}
)

set(SOUNDTOUCH_SOURCES
    ${SOUNDTOUCH_DIR}/source/SoundTouch/AAFilter.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/FIRFilter.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/FIFOSampleBuffer.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/RateTransposer.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/SoundTouch.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/TDStretch.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/InterpolateLinear.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/InterpolateCubic.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/InterpolateShannon.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/cpu_detect_x86.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/mmx_optimized.cpp
    ${SOUNDTOUCH_DIR}/source/SoundTouch/sse_optimized.cpp
)

# Optimization flag: enforce -O2 for real-time audio DSP performance in both debug and release
add_compile_options(-O2 -fexceptions -frtti)

add_library(splislices-audio SHARED
    DspCore.cpp
    AudioEngine.cpp
    SplislicesAudioJNI.cpp
    ${SOUNDTOUCH_SOURCES}
)

# Compiler definitions for SoundTouch (use float samples)
target_compile_definitions(splislices-audio PRIVATE
    SOUNDTOUCH_FLOAT_SAMPLES=1
)

target_link_libraries(splislices-audio
    oboe::oboe
    log
    android
)
