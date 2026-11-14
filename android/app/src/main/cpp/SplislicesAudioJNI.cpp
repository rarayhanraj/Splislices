#include <jni.h>
#include "AudioEngine.h"

using namespace splislices;

static AudioEngine* sAudioEngine = nullptr;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeIsDrained(JNIEnv*, jobject) {
    return sAudioEngine && sAudioEngine->isDrained();
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetBeats(
    JNIEnv* env, jobject, jlongArray frames
) {
    if (!sAudioEngine) return;
    const auto length = env->GetArrayLength(frames);
    std::vector<int64_t> beats(length);
    env->GetLongArrayRegion(frames, 0, length, beats.data());
    sAudioEngine->setBeats(std::move(beats));
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeConfigureMetronome(
    JNIEnv*, jobject, jboolean enabled, jfloat volume, jint subdivision
) {
    if (sAudioEngine) sAudioEngine->configureMetronome(enabled, volume, subdivision);
}

JNIEXPORT jboolean JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeInit(
    JNIEnv *env,
    jobject thiz,
    jint sampleRate,
    jint channelCount
) {
    if (!sAudioEngine) {
        sAudioEngine = new AudioEngine();
        if (sAudioEngine->init(sampleRate, channelCount)) return JNI_TRUE;
        delete sAudioEngine;
        sAudioEngine = nullptr;
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeRelease(
    JNIEnv *env,
    jobject thiz
) {
    if (sAudioEngine) {
        delete sAudioEngine;
        sAudioEngine = nullptr;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeStart(
    JNIEnv *env,
    jobject thiz
) {
    return (sAudioEngine && sAudioEngine->start()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativePause(
    JNIEnv *env,
    jobject thiz
) {
    if (sAudioEngine) {
        sAudioEngine->pause();
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSeekTo(
    JNIEnv *env,
    jobject thiz,
    jlong frame
) {
    if (sAudioEngine) {
        sAudioEngine->seekTo(frame);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeLoadStemMmap(
    JNIEnv *env,
    jobject thiz,
    jint index,
    jstring rawPcmPath,
    jlong totalFrames
) {
    if (!sAudioEngine) return JNI_FALSE;

    const char *nativePath = env->GetStringUTFChars(rawPcmPath, nullptr);
    bool result = sAudioEngine->loadStemMmap(index, std::string(nativePath), totalFrames);
    env->ReleaseStringUTFChars(rawPcmPath, nativePath);

    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeClearStems(
    JNIEnv *env,
    jobject thiz
) {
    if (sAudioEngine) {
        sAudioEngine->clearStems();
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetStemVolume(
    JNIEnv *env,
    jobject thiz,
    jint index,
    jfloat volume
) {
    if (sAudioEngine) {
        sAudioEngine->setStemVolume(index, volume);
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetStemMute(
    JNIEnv *env,
    jobject thiz,
    jint index,
    jboolean mute
) {
    if (sAudioEngine) {
        sAudioEngine->setStemMute(index, mute == JNI_TRUE);
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetMasterVolume(
    JNIEnv *env,
    jobject thiz,
    jfloat volume
) {
    if (sAudioEngine) {
        sAudioEngine->setMasterVolume(volume);
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetTempo(
    JNIEnv *env,
    jobject thiz,
    jfloat tempoFactor
) {
    if (sAudioEngine) {
        sAudioEngine->setTempo(tempoFactor);
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetTranspose(
    JNIEnv *env,
    jobject thiz,
    jfloat semiTones
) {
    if (sAudioEngine) {
        sAudioEngine->setTranspose(semiTones);
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeSetLoop(
    JNIEnv *env,
    jobject thiz,
    jlong startFrame,
    jlong endFrame,
    jboolean enabled
) {
    if (sAudioEngine) {
        sAudioEngine->setLoop(startFrame, endFrame, enabled == JNI_TRUE);
    }
}

JNIEXPORT jlong JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetCurrentSourceFrame(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getCurrentSourceFrame() : 0;
}

JNIEXPORT jlong JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetTotalFrames(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getTotalFrames() : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeIsPlaying(
    JNIEnv *env,
    jobject thiz
) {
    return (sAudioEngine && sAudioEngine->isPlaying()) ? JNI_TRUE : JNI_FALSE;
}

// Honest Diagnostics JNI
JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetStreamSampleRate(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getStreamSampleRate() : 0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetOutputLatencyMillis(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getOutputLatencyMillis() : -1.0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetUnderrunsTotal(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getUnderrunsTotal() : 0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetUnderrunsSincePlay(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getUnderrunsSincePlay() : 0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetXRunsPerSec(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getXRunsPerSec() : 0.0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetFramesPerBurst(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getFramesPerBurst() : 0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetBufferSizeInFrames(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getBufferSizeInFrames() : 0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetPerformanceMode(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getPerformanceMode() : 0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetSharingMode(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getSharingMode() : 0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetAvgCallbackTimeUs(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getAvgCallbackTimeUs() : 0.0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetMaxCallbackTimeUs(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getMaxCallbackTimeUs() : 0.0;
}

JNIEXPORT jlong JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetCallbacksOverBudget(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getCallbacksOverBudget() : 0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetStemDriftMs(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getStemDriftMs() : 0.0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetLastSliderResponseMs(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getLastSliderResponseMs() : -1.0;
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeStartSeekDrag(
    JNIEnv *env,
    jobject thiz
) {
    if (sAudioEngine) {
        sAudioEngine->startSeekFadeOut(384);
    }
}

JNIEXPORT void JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeRecordUiCommand(
    JNIEnv *env,
    jobject thiz,
    jstring command
) {
    if (sAudioEngine && command) {
        const char *cmd = env->GetStringUTFChars(command, nullptr);
        sAudioEngine->recordUiCommand(cmd);
        env->ReleaseStringUTFChars(command, cmd);
    }
}

JNIEXPORT jstring JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetPerformanceModeName(
    JNIEnv *env,
    jobject thiz
) {
    const char *name = sAudioEngine ? sAudioEngine->getPerformanceModeName() : "None";
    return env->NewStringUTF(name);
}

JNIEXPORT jstring JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetSharingModeName(
    JNIEnv *env,
    jobject thiz
) {
    const char *name = sAudioEngine ? sAudioEngine->getSharingModeName() : "Shared";
    return env->NewStringUTF(name);
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetAvgProducerTimeUs(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getAvgProducerTimeUs() : 0.0;
}

JNIEXPORT jdouble JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetMaxProducerTimeUs(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getMaxProducerTimeUs() : 0.0;
}

JNIEXPORT jint JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetMinRingBufferFrames(
    JNIEnv *env,
    jobject thiz
) {
    return sAudioEngine ? sAudioEngine->getMinRingBufferFrames() : 0;
}

JNIEXPORT jstring JNICALL
Java_com_splislices_app_audio_NativeAudioEngine_nativeGetLastXRunsHistory(
    JNIEnv *env,
    jobject thiz
) {
    std::string history = sAudioEngine ? sAudioEngine->getLastXRunsHistory() : "(none)";
    return env->NewStringUTF(history.c_str());
}

} // extern "C"
