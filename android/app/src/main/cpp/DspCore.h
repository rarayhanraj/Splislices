#ifndef SPLISLICES_DSP_CORE_H
#define SPLISLICES_DSP_CORE_H

#include <SoundTouch.h>
#include "Metronome.h"
#include <atomic>
#include <vector>
#include <string>
#include <cmath>
#include <algorithm>
#include <cstdint>
#include <sys/mman.h>
#include <fcntl.h>
#include <unistd.h>

namespace splislices {

struct StemData {
    std::string path;
    float* pcmData = nullptr;
    int64_t totalFrames = 0;
    std::atomic<float> volume{1.0f};
    std::atomic<bool> isMuted{false};
    std::atomic<int64_t> currentFrame{0};
    int fd = -1;
    size_t mmapSize = 0;
    bool isMmapped = false;

    StemData() = default;
    ~StemData() { cleanup(); }

    StemData(const StemData&) = delete;
    StemData& operator=(const StemData&) = delete;

    StemData(StemData&& other) noexcept
        : path(std::move(other.path)),
          pcmData(other.pcmData),
          totalFrames(other.totalFrames),
          volume(other.volume.load()),
          isMuted(other.isMuted.load()),
          currentFrame(other.currentFrame.load()),
          fd(other.fd),
          mmapSize(other.mmapSize),
          isMmapped(other.isMmapped) {
        other.pcmData = nullptr;
        other.fd = -1;
        other.mmapSize = 0;
        other.isMmapped = false;
        other.totalFrames = 0;
    }

    StemData& operator=(StemData&& other) noexcept {
        if (this != &other) {
            cleanup();
            path = std::move(other.path);
            pcmData = other.pcmData;
            totalFrames = other.totalFrames;
            volume.store(other.volume.load());
            isMuted.store(other.isMuted.load());
            currentFrame.store(other.currentFrame.load());
            fd = other.fd;
            mmapSize = other.mmapSize;
            isMmapped = other.isMmapped;

            other.pcmData = nullptr;
            other.fd = -1;
            other.mmapSize = 0;
            other.isMmapped = false;
            other.totalFrames = 0;
        }
        return *this;
    }

    void cleanup() {
        if (isMmapped && pcmData && mmapSize > 0) {
            #if defined(__linux__) || defined(__ANDROID__)
            madvise(pcmData, mmapSize, MADV_DONTNEED);
            #endif
            munmap(pcmData, mmapSize);
            pcmData = nullptr;
        } else if (!isMmapped && pcmData) {
            delete[] pcmData;
            pcmData = nullptr;
        }
        if (fd >= 0) {
            close(fd);
            fd = -1;
        }
        totalFrames = 0;
        mmapSize = 0;
        isMmapped = false;
    }
};

enum class FadeState {
    None = 0,
    FadeOut = 1,
    FadeIn = 2
};

/**
 * Pure DSP Core for Splislices multi-stem mixing, time-stretching, and pitch-shifting.
 * Independent of Oboe / Android audio streams for portable testing.
 */
class DspCore {
public:
    DspCore();
    ~DspCore();

    void init(int32_t sampleRate = 48000, int32_t channelCount = 2);
    void reset();

    bool loadStemMmap(int32_t index, const std::string& rawPcmPath, int64_t totalFrames);
    void clearStems();

    void setStemVolume(int32_t index, float volume);
    void setStemMute(int32_t index, bool mute);
    void setMasterVolume(float volume);

    // Coalesced & rate-limited parameter updates
    void setTempo(float factor);           // 0.5f to 1.5f
    void setTranspose(float semiTones);    // -6.0f to +6.0f
    void seekTo(int64_t frame);
    void setLoop(int64_t startFrame, int64_t endFrame, bool enabled);
    void setBeats(std::vector<int64_t> beats) { mMetronome.setBeats(std::move(beats)); }
    void configureMetronome(bool enabled, float volume, int subdivision) {
        mMetronome.configure(enabled, volume, subdivision);
    }

    // Seek fade lifecycle
    void startSeekFadeOut(int32_t fadeFrames = 384); // ~8ms at 48kHz

    // Prefetch upcoming mmap pages to avoid I/O page faults during playback
    void prefetchUpcomingPages(int64_t fromFrame, int64_t frameCount);

    // Render chunk of mixed, time-stretched, pitch-shifted stereo audio
    int32_t renderChunk(float* outBuffer, int32_t maxFramesToProduce);

    // State queries
    int64_t getCurrentSourceFrame() const { return mCurrentMasterSourceFrame.load(std::memory_order_relaxed); }
    int64_t getRenderedSourceFrame() const { return mMetronome.outputSourceFrame(); }
    bool isFinished() const { return mFlushed; }
    int64_t getMaxTotalFrames() const { return mMaxTotalFrames.load(std::memory_order_relaxed); }
    int32_t getSampleRate() const { return mSampleRate; }
    int32_t getChannelCount() const { return mChannelCount; }
    int32_t getStemCount() const { return static_cast<int32_t>(mStems.size()); }
    double getStemDriftMs() const;

    static inline float softLimit(float x) {
        if (x > 1.0f) return 1.0f - expf(1.0f - x) * 0.1f;
        if (x < -1.0f) return -1.0f + expf(1.0f + x) * 0.1f;
        return x;
    }

private:
    int32_t mSampleRate = 48000;
    int32_t mChannelCount = 2;

    std::vector<StemData> mStems;
    std::atomic<int64_t> mMaxTotalFrames{0};
    std::atomic<int64_t> mCurrentMasterSourceFrame{0};

    // Parameters with atomic communication from UI
    std::atomic<float> mMasterVolume{0.9f};
    std::atomic<float> mTargetTempoFactor{1.0f};
    std::atomic<float> mTargetTransposeSemiTones{0.0f};
    std::atomic<int64_t> mPendingSeekFrame{-1};

    // Fade lifecycle
    std::atomic<FadeState> mFadeState{FadeState::None};
    std::atomic<int32_t> mFadeFramesTotal{384};
    std::atomic<int32_t> mFadeFrameCount{0};

    std::atomic<bool> mLoopEnabled{false};
    std::atomic<int64_t> mLoopStartFrame{0};
    std::atomic<int64_t> mLoopEndFrame{0};

    // SoundTouch instance (only accessed by render thread)
    soundtouch::SoundTouch mSoundTouch;
    Metronome mMetronome;
    float mAppliedTempo = 1.0f;
    float mAppliedTranspose = 0.0f;
    bool mFlushed = false;
    std::chrono::steady_clock::time_point mLastTempoUpdateTime;
    std::chrono::steady_clock::time_point mLastTransposeUpdateTime;
    int64_t mLastPrefetchedFrame = -1;

    // Internal scratch buffers for mixing
    std::vector<float> mMixBuffer;
    std::vector<float> mReceiveBuffer;
};

} // namespace splislices

#endif // SPLISLICES_DSP_CORE_H
