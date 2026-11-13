package com.splislices.app.audio

object NativeAudioEngine {
    init {
        System.loadLibrary("splislices-audio")
    }

    external fun nativeInit(sampleRate: Int, channelCount: Int): Boolean
    external fun nativeRelease()
    external fun nativeStart(): Boolean
    external fun nativePause()
    external fun nativeSeekTo(frame: Long)
    external fun nativeLoadStemMmap(index: Int, rawPcmPath: String, totalFrames: Long): Boolean
    external fun nativeClearStems()
    external fun nativeSetStemVolume(index: Int, volume: Float)
    external fun nativeSetStemMute(index: Int, mute: Boolean)
    external fun nativeSetMasterVolume(volume: Float)
    external fun nativeSetTempo(tempoFactor: Float)
    external fun nativeSetTranspose(semiTones: Float)
    external fun nativeSetLoop(startFrame: Long, endFrame: Long, enabled: Boolean)
    external fun nativeGetCurrentSourceFrame(): Long
    external fun nativeGetTotalFrames(): Long
    external fun nativeIsPlaying(): Boolean

    external fun nativeStartSeekDrag()
    external fun nativeRecordUiCommand(command: String)

    // Honest Diagnostics JNI
    external fun nativeGetStreamSampleRate(): Int
    external fun nativeGetOutputLatencyMillis(): Double
    external fun nativeGetUnderrunsTotal(): Int
    external fun nativeGetUnderrunsSincePlay(): Int
    external fun nativeGetXRunsPerSec(): Double
    external fun nativeGetFramesPerBurst(): Int
    external fun nativeGetBufferSizeInFrames(): Int
    external fun nativeGetPerformanceMode(): Int
    external fun nativeGetSharingMode(): Int
    external fun nativeGetPerformanceModeName(): String
    external fun nativeGetSharingModeName(): String
    external fun nativeGetAvgCallbackTimeUs(): Double
    external fun nativeGetMaxCallbackTimeUs(): Double
    external fun nativeGetCallbacksOverBudget(): Long
    external fun nativeGetStemDriftMs(): Double
    external fun nativeGetLastSliderResponseMs(): Double
    external fun nativeGetAvgProducerTimeUs(): Double
    external fun nativeGetMaxProducerTimeUs(): Double
    external fun nativeGetMinRingBufferFrames(): Int
    external fun nativeGetLastXRunsHistory(): String
}
