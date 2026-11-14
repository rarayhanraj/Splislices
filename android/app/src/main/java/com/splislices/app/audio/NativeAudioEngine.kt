package com.splislices.app.audio

object NativeAudioEngine {
    init {
        System.loadLibrary("splislices-audio")
    }

    // Diagnostics and file loading run off the main thread while the activity can release the engine.
    @Synchronized external fun nativeInit(sampleRate: Int, channelCount: Int): Boolean
    @Synchronized external fun nativeRelease()
    @Synchronized external fun nativeStart(): Boolean
    @Synchronized external fun nativePause()
    @Synchronized external fun nativeSeekTo(frame: Long)
    @Synchronized external fun nativeLoadStemMmap(index: Int, rawPcmPath: String, totalFrames: Long): Boolean
    @Synchronized external fun nativeClearStems()
    @Synchronized external fun nativeSetStemVolume(index: Int, volume: Float)
    @Synchronized external fun nativeSetStemMute(index: Int, mute: Boolean)
    @Synchronized external fun nativeSetMasterVolume(volume: Float)
    @Synchronized external fun nativeSetTempo(tempoFactor: Float)
    @Synchronized external fun nativeSetTranspose(semiTones: Float)
    @Synchronized external fun nativeSetLoop(startFrame: Long, endFrame: Long, enabled: Boolean)
    @Synchronized external fun nativeSetBeats(frames: LongArray)
    @Synchronized external fun nativeConfigureMetronome(enabled: Boolean, volume: Float, subdivision: Int)
    @Synchronized external fun nativeGetCurrentSourceFrame(): Long
    @Synchronized external fun nativeGetTotalFrames(): Long
    @Synchronized external fun nativeIsPlaying(): Boolean
    @Synchronized external fun nativeIsDrained(): Boolean

    @Synchronized external fun nativeStartSeekDrag()
    @Synchronized external fun nativeRecordUiCommand(command: String)

    // Honest Diagnostics JNI
    @Synchronized external fun nativeGetStreamSampleRate(): Int
    @Synchronized external fun nativeGetOutputLatencyMillis(): Double
    @Synchronized external fun nativeGetUnderrunsTotal(): Int
    @Synchronized external fun nativeGetUnderrunsSincePlay(): Int
    @Synchronized external fun nativeGetXRunsPerSec(): Double
    @Synchronized external fun nativeGetFramesPerBurst(): Int
    @Synchronized external fun nativeGetBufferSizeInFrames(): Int
    @Synchronized external fun nativeGetPerformanceMode(): Int
    @Synchronized external fun nativeGetSharingMode(): Int
    @Synchronized external fun nativeGetPerformanceModeName(): String
    @Synchronized external fun nativeGetSharingModeName(): String
    @Synchronized external fun nativeGetAvgCallbackTimeUs(): Double
    @Synchronized external fun nativeGetMaxCallbackTimeUs(): Double
    @Synchronized external fun nativeGetCallbacksOverBudget(): Long
    @Synchronized external fun nativeGetStemDriftMs(): Double
    @Synchronized external fun nativeGetLastSliderResponseMs(): Double
    @Synchronized external fun nativeGetAvgProducerTimeUs(): Double
    @Synchronized external fun nativeGetMaxProducerTimeUs(): Double
    @Synchronized external fun nativeGetMinRingBufferFrames(): Int
    @Synchronized external fun nativeGetLastXRunsHistory(): String
}
