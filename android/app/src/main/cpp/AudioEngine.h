#ifndef SPLISLICES_AUDIO_ENGINE_H
#define SPLISLICES_AUDIO_ENGINE_H

#include <oboe/Oboe.h>
#include "DspCore.h"
#include "AudioRingBuffer.h"

#include <thread>
#include <mutex>
#include <condition_variable>
#include <atomic>
#include <chrono>
#include <string>

namespace splislices {

struct XRunEvent {
    double timeSincePlaySec = 0.0;
    int32_t ringBufferFrames = 0;
    char lastUiCommand[32] = {0};
};

class AudioEngine : public oboe::AudioStreamDataCallback {
public:
    AudioEngine();
    virtual ~AudioEngine();

    bool init(int32_t sampleRate = 48000, int32_t channelCount = 2);
    void release();

    bool start();
    void pause();
    void seekTo(int64_t frame);
    void startSeekFadeOut(int32_t fadeFrames = 384);

    bool loadStemMmap(int32_t index, const std::string& rawPcmPath, int64_t totalFrames);
    void clearStems();

    void setStemVolume(int32_t index, float volume);
    void setStemMute(int32_t index, bool mute);
    void setMasterVolume(float volume);
    void setTempo(float tempoFactor);
    void setTranspose(float semiTones);
    void setLoop(int64_t startFrame, int64_t endFrame, bool enabled);
    void setBeats(std::vector<int64_t> beats);
    void configureMetronome(bool enabled, float volume, int subdivision);
    bool isDrained() const { return mDrained.load(std::memory_order_relaxed); }

    void recordUiCommand(const char* cmd);

    // Queries
    int64_t getCurrentSourceFrame() const;
    int64_t getTotalFrames() const;
    int32_t getSampleRate() const { return mSampleRate; }
    int32_t getStreamSampleRate() const;
    bool isPlaying() const;

    // Honest Diagnostics
    double getOutputLatencyMillis();
    int32_t getUnderrunsTotal() const;
    int32_t getUnderrunsSincePlay() const;
    double getXRunsPerSec() const;
    int32_t getFramesPerBurst() const;
    int32_t getBufferSizeInFrames() const;
    int32_t getPerformanceMode() const;
    int32_t getSharingMode() const;
    const char* getPerformanceModeName() const;
    const char* getSharingModeName() const;
    double getAvgCallbackTimeUs() const;
    double getMaxCallbackTimeUs() const;
    int64_t getCallbacksOverBudget() const;
    double getStemDriftMs() const;
    double getLastSliderResponseMs() const;

    // Producer timing & XRun history
    double getAvgProducerTimeUs() const;
    double getMaxProducerTimeUs() const;
    int32_t getMinRingBufferFrames() const;
    std::string getLastXRunsHistory() const;

    void resetPlaybackDiagnostics();

    // oboe::AudioStreamDataCallback (Real-time lock-free consumer)
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream *audioStream,
        void *audioData,
        int32_t numFrames
    ) override;

private:
    class OutputErrorCallback;
    bool openOutput();
    void closeOutput();
    void producerLoop();

    static constexpr size_t PREFILL_THRESHOLD_FRAMES = 3072; // ~64 ms cushion
    static constexpr size_t TARGET_RING_BUFFER_FRAMES = 3584; // ~74.6 ms target fill (60-80 ms)

    std::shared_ptr<oboe::AudioStream> mStream;
    std::shared_ptr<OutputErrorCallback> mOutputError;
    DspCore mDspCore;
    mutable std::mutex mRenderMutex;
    std::mutex mRingReadMutex;
    std::atomic<bool> mDrained{false};
    std::atomic<bool> mEndOfStream{false};
    AudioRingBuffer mRingBuffer;

    int32_t mSampleRate = 48000;
    int32_t mChannelCount = 2;

    std::atomic<bool> mIsPlaying{false};
    std::atomic<bool> mIsRebuffering{false};
    std::atomic<bool> mProducerRunning{false};
    std::thread mProducerThread;

    std::mutex mWakeMutex;
    std::condition_variable mWakeCv;

    // Diagnostic tracking
    std::atomic<int32_t> mTotalUnderruns{0};
    std::atomic<int32_t> mUnderrunsSincePlay{0};
    std::chrono::steady_clock::time_point mPlayStartTime;

    std::atomic<int64_t> mTotalCallbacks{0};
    std::atomic<int64_t> mTotalCallbackDurationNs{0};
    std::atomic<int64_t> mMaxCallbackDurationNs{0};
    std::atomic<int64_t> mCallbacksOverBudget{0};

    // Producer metrics
    std::atomic<int64_t> mProducerBlocks{0};
    std::atomic<int64_t> mTotalProducerDurationNs{0};
    std::atomic<int64_t> mMaxProducerDurationNs{0};
    std::atomic<int32_t> mMinRingBufferFrames{8192};

    // XRun history (last 20 events)
    static constexpr size_t XRUN_HISTORY_SIZE = 20;
    XRunEvent mXRunHistory[XRUN_HISTORY_SIZE];
    std::atomic<size_t> mXRunHistoryIndex{0};
    std::atomic<int32_t> mXRunHistoryCount{0};
    char mLastUiCommand[32] = "None";
    mutable std::mutex mUiCmdMutex;

    std::atomic<double> mLastSliderTimeMs{0.0};
    std::atomic<double> mLastSliderResponseMs{-1.0}; // -1.0 means n/a
};

} // namespace splislices

#endif // SPLISLICES_AUDIO_ENGINE_H
