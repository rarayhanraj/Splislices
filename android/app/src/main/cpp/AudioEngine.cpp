#include "AudioEngine.h"
#include <android/log.h>
#include <algorithm>
#include <cstring>
#if defined(__linux__) || defined(__ANDROID__)
#include <sys/resource.h>
#endif

#define LOG_TAG "SplislicesAudio"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace splislices {

class AudioEngine::OutputErrorCallback : public oboe::AudioStreamErrorCallback {
public:
    void onErrorBeforeClose(oboe::AudioStream*, oboe::Result error) override {
        failed.store(true, std::memory_order_release);
        LOGE("Oboe output disconnected: %s", oboe::convertToText(error));
    }

    std::atomic<bool> failed{false};
};

AudioEngine::AudioEngine()
    : mRingBuffer(16384) // 8192 stereo frames = ~170ms at 48kHz
{
}

AudioEngine::~AudioEngine() {
    release();
}

bool AudioEngine::init(int32_t sampleRate, int32_t channelCount) {
    mSampleRate = sampleRate;
    mChannelCount = channelCount;
    if (!openOutput()) return false;

    mDspCore.init(mSampleRate, mChannelCount);
    mRingBuffer.clear();
    resetPlaybackDiagnostics();

    mProducerRunning.store(true, std::memory_order_release);
    mProducerThread = std::thread(&AudioEngine::producerLoop, this);
    return true;
}

bool AudioEngine::openOutput() {
    oboe::AudioStreamBuilder builder;
    auto errorCallback = std::make_shared<OutputErrorCallback>();
    builder.setDirection(oboe::Direction::Output)
           ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
           ->setSharingMode(oboe::SharingMode::Shared)
           ->setFormat(oboe::AudioFormat::Float)
           ->setChannelCount(mChannelCount)
           ->setSampleRate(mSampleRate)
           ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
           ->setDataCallback(this)
           ->setErrorCallback(errorCallback);

    oboe::Result result = builder.openStream(mStream);
    if (result != oboe::Result::OK) {
        LOGE("Failed to open Oboe audio stream: %s", oboe::convertToText(result));
        return false;
    }

    if (mStream->getSampleRate() != mSampleRate || mStream->getChannelCount() != mChannelCount) {
        LOGE("Output format differs from the loaded PCM format");
        closeOutput();
        return false;
    }
    mOutputError = std::move(errorCallback);

    // Use optimal buffer size (4 x burst size for high resilience against OS jitter)
    int32_t burstSize = mStream->getFramesPerBurst();
    if (burstSize > 0) {
        mStream->setBufferSizeInFrames(burstSize * 4);
    }

    LOGI("Audio stream opened: rate=%d, channels=%d, burst=%d, buffer=%d, perfMode=%d",
         mStream->getSampleRate(), mStream->getChannelCount(),
         burstSize, mStream->getBufferSizeInFrames(), (int)mStream->getPerformanceMode());

    return true;
}

void AudioEngine::closeOutput() {
    if (mStream && mStream->getState() != oboe::StreamState::Closed) {
        mStream->close();
    }
    mStream.reset();
    mOutputError.reset();
}

void AudioEngine::release() {
    mIsPlaying.store(false, std::memory_order_release);
    mProducerRunning.store(false, std::memory_order_release);
    mWakeCv.notify_all();

    if (mProducerThread.joinable()) {
        mProducerThread.join();
    }

    closeOutput();

    mDspCore.clearStems();
    mRingBuffer.clear();
    LOGI("AudioEngine released.");
}

void AudioEngine::resetPlaybackDiagnostics() {
    mUnderrunsSincePlay.store(0, std::memory_order_relaxed);
    mPlayStartTime = std::chrono::steady_clock::now();

    mTotalCallbacks.store(0, std::memory_order_relaxed);
    mTotalCallbackDurationNs.store(0, std::memory_order_relaxed);
    mMaxCallbackDurationNs.store(0, std::memory_order_relaxed);
    mCallbacksOverBudget.store(0, std::memory_order_relaxed);

    mProducerBlocks.store(0, std::memory_order_relaxed);
    mTotalProducerDurationNs.store(0, std::memory_order_relaxed);
    mMaxProducerDurationNs.store(0, std::memory_order_relaxed);
    mMinRingBufferFrames.store(static_cast<int32_t>(mRingBuffer.capacity() / mChannelCount), std::memory_order_relaxed);

    mXRunHistoryIndex.store(0, std::memory_order_relaxed);
    mXRunHistoryCount.store(0, std::memory_order_relaxed);
}

bool AudioEngine::start() {
    if (isPlaying()) return true;
    mIsPlaying.store(false, std::memory_order_release);
    if (mStream && (mOutputError->failed.load(std::memory_order_acquire) ||
            mStream->getState() == oboe::StreamState::Disconnected ||
            mStream->getState() == oboe::StreamState::Closed)) {
        closeOutput();
    }
    if (!mStream && !openOutput()) return false;

    resetPlaybackDiagnostics();

    // Pre-fill ring buffer with 3072 frames (~64ms audio) before starting hardware stream
    // to guarantee the first callback never underruns
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    const int32_t queuedFrames = static_cast<int32_t>(mRingBuffer.availableRead() / mChannelCount);
    const int32_t prefillFrames = std::max(0, static_cast<int32_t>(PREFILL_THRESHOLD_FRAMES) - queuedFrames);
    std::vector<float> prefillBuf(prefillFrames * mChannelCount);
    mDrained.store(false, std::memory_order_relaxed);
    const int32_t produced = prefillFrames > 0 ? mDspCore.renderChunk(prefillBuf.data(), prefillFrames) : 0;
    if (produced > 0) {
        mRingBuffer.write(prefillBuf.data(), produced * mChannelCount);
    }
    if (produced < prefillFrames && mDspCore.isFinished()) {
        mEndOfStream.store(true, std::memory_order_release);
    }

    // Keep queued PCM and the DSP cursor when replacing only the hardware output.
    mIsPlaying.store(true, std::memory_order_release);
    auto result = mStream->requestStart();
    if (result == oboe::Result::ErrorDisconnected || result == oboe::Result::ErrorClosed) {
        closeOutput();
        if (openOutput()) result = mStream->requestStart();
    }
    if (result != oboe::Result::OK) {
        mIsPlaying.store(false, std::memory_order_release);
        LOGE("Failed to start Oboe stream: %s", oboe::convertToText(result));
        return false;
    }

    mWakeCv.notify_all();
    LOGI("AudioEngine started with %d prefilled frames.", produced);
    return true;
}

void AudioEngine::pause() {
    mIsPlaying.store(false, std::memory_order_release);
    if (mStream && !mOutputError->failed.load(std::memory_order_acquire)) mStream->requestPause();
    LOGI("AudioEngine paused.");
}

bool AudioEngine::isPlaying() const {
    return mIsPlaying.load(std::memory_order_acquire) &&
        mOutputError && !mOutputError->failed.load(std::memory_order_acquire);
}

void AudioEngine::seekTo(int64_t frame) {
    // 1. Enter intentional rebuffering state: consumer will output silence
    // and WILL NOT count underruns during the transition!
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    mDrained.store(false, std::memory_order_relaxed);
    mEndOfStream.store(false, std::memory_order_release);
    mDspCore.seekTo(frame);
    {
        std::lock_guard<std::mutex> readLock(mRingReadMutex);
        mIsRebuffering.store(true, std::memory_order_release);
        mRingBuffer.clear();
    }

    mWakeCv.notify_all();
    LOGI("AudioEngine seekTo: %lld (rebuffering activated)", (long long)frame);
}

void AudioEngine::startSeekFadeOut(int32_t fadeFrames) {
    mDspCore.startSeekFadeOut(fadeFrames);
    mWakeCv.notify_all();
}

void AudioEngine::recordUiCommand(const char* cmd) {
    if (!cmd) return;
    std::lock_guard<std::mutex> lock(mUiCmdMutex);
    strncpy(mLastUiCommand, cmd, sizeof(mLastUiCommand) - 1);
    mLastUiCommand[sizeof(mLastUiCommand) - 1] = '\0';
}

bool AudioEngine::loadStemMmap(int32_t index, const std::string& rawPcmPath, int64_t totalFrames) {
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    return mDspCore.loadStemMmap(index, rawPcmPath, totalFrames);
}

void AudioEngine::clearStems() {
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    mDspCore.clearStems();
    std::lock_guard<std::mutex> readLock(mRingReadMutex);
    mRingBuffer.clear();
}

void AudioEngine::setStemVolume(int32_t index, float volume) {
    mDspCore.setStemVolume(index, volume);
    double bufferMs = (static_cast<double>(mRingBuffer.availableRead() / mChannelCount) / mSampleRate) * 1000.0;
    double hwMs = getOutputLatencyMillis();
    double totalMs = bufferMs + (hwMs > 0.0 ? hwMs : 8.0);
    mLastSliderResponseMs.store(totalMs, std::memory_order_relaxed);
}

void AudioEngine::setStemMute(int32_t index, bool mute) {
    mDspCore.setStemMute(index, mute);
}

void AudioEngine::setMasterVolume(float volume) {
    mDspCore.setMasterVolume(volume);
    double bufferMs = (static_cast<double>(mRingBuffer.availableRead() / mChannelCount) / mSampleRate) * 1000.0;
    double hwMs = getOutputLatencyMillis();
    double totalMs = bufferMs + (hwMs > 0.0 ? hwMs : 8.0);
    mLastSliderResponseMs.store(totalMs, std::memory_order_relaxed);
}

void AudioEngine::setTempo(float tempoFactor) {
    mDspCore.setTempo(tempoFactor);
    mWakeCv.notify_all();
}

void AudioEngine::setTranspose(float semiTones) {
    mDspCore.setTranspose(semiTones);
    mWakeCv.notify_all();
}

void AudioEngine::setLoop(int64_t startFrame, int64_t endFrame, bool enabled) {
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    mDspCore.setLoop(startFrame, endFrame, enabled);
    mWakeCv.notify_all();
}

void AudioEngine::setBeats(std::vector<int64_t> beats) {
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    mDspCore.setBeats(std::move(beats));
}

void AudioEngine::configureMetronome(bool enabled, float volume, int subdivision) {
    mDspCore.configureMetronome(enabled, volume, subdivision);
}

int64_t AudioEngine::getCurrentSourceFrame() const {
    const auto rendered = mDspCore.getRenderedSourceFrame();
    return rendered >= 0 ? rendered : mDspCore.getCurrentSourceFrame();
}

int64_t AudioEngine::getTotalFrames() const {
    return mDspCore.getMaxTotalFrames();
}

int32_t AudioEngine::getStreamSampleRate() const {
    return mStream ? mStream->getSampleRate() : mSampleRate;
}

double AudioEngine::getOutputLatencyMillis() {
    if (!mStream || mOutputError->failed.load(std::memory_order_acquire)) return -1.0;
    auto res = mStream->calculateLatencyMillis();
    if (res && res.value() > 0.0) {
        return res.value();
    }
    return -1.0; // Signals "n/a"
}

int32_t AudioEngine::getUnderrunsTotal() const {
    return mTotalUnderruns.load(std::memory_order_relaxed);
}

int32_t AudioEngine::getUnderrunsSincePlay() const {
    return mUnderrunsSincePlay.load(std::memory_order_relaxed);
}

double AudioEngine::getXRunsPerSec() const {
    if (!mIsPlaying.load(std::memory_order_relaxed)) return 0.0;
    auto now = std::chrono::steady_clock::now();
    double secs = std::chrono::duration<double>(now - mPlayStartTime).count();
    if (secs <= 0.1) return 0.0;
    return mUnderrunsSincePlay.load(std::memory_order_relaxed) / secs;
}

int32_t AudioEngine::getFramesPerBurst() const {
    return mStream ? mStream->getFramesPerBurst() : 0;
}

int32_t AudioEngine::getBufferSizeInFrames() const {
    return mStream ? mStream->getBufferSizeInFrames() : 0;
}

int32_t AudioEngine::getPerformanceMode() const {
    return mStream ? static_cast<int32_t>(mStream->getPerformanceMode()) : 0;
}

int32_t AudioEngine::getSharingMode() const {
    return mStream ? static_cast<int32_t>(mStream->getSharingMode()) : 0;
}

const char* AudioEngine::getPerformanceModeName() const {
    if (!mStream) return "None";
    switch (mStream->getPerformanceMode()) {
        case oboe::PerformanceMode::None: return "None";
        case oboe::PerformanceMode::LowLatency: return "LowLatency";
        case oboe::PerformanceMode::PowerSaving: return "PowerSaving";
        default: return "Unknown";
    }
}

const char* AudioEngine::getSharingModeName() const {
    if (!mStream) return "Shared";
    switch (mStream->getSharingMode()) {
        case oboe::SharingMode::Shared: return "Shared";
        case oboe::SharingMode::Exclusive: return "Exclusive";
        default: return "Unknown";
    }
}

double AudioEngine::getAvgCallbackTimeUs() const {
    int64_t total = mTotalCallbacks.load(std::memory_order_relaxed);
    if (total <= 0) return 0.0;
    return (mTotalCallbackDurationNs.load(std::memory_order_relaxed) / static_cast<double>(total)) / 1000.0;
}

double AudioEngine::getMaxCallbackTimeUs() const {
    return mMaxCallbackDurationNs.load(std::memory_order_relaxed) / 1000.0;
}

int64_t AudioEngine::getCallbacksOverBudget() const {
    return mCallbacksOverBudget.load(std::memory_order_relaxed);
}

double AudioEngine::getStemDriftMs() const {
    std::lock_guard<std::mutex> renderLock(mRenderMutex);
    return mDspCore.getStemDriftMs();
}

double AudioEngine::getLastSliderResponseMs() const {
    return mLastSliderResponseMs.load(std::memory_order_relaxed);
}

double AudioEngine::getAvgProducerTimeUs() const {
    int64_t blocks = mProducerBlocks.load(std::memory_order_relaxed);
    if (blocks <= 0) return 0.0;
    return (mTotalProducerDurationNs.load(std::memory_order_relaxed) / static_cast<double>(blocks)) / 1000.0;
}

double AudioEngine::getMaxProducerTimeUs() const {
    return mMaxProducerDurationNs.load(std::memory_order_relaxed) / 1000.0;
}

int32_t AudioEngine::getMinRingBufferFrames() const {
    return mMinRingBufferFrames.load(std::memory_order_relaxed);
}

std::string AudioEngine::getLastXRunsHistory() const {
    int32_t count = mXRunHistoryCount.load(std::memory_order_relaxed);
    if (count <= 0) return "(none)";

    size_t currIdx = mXRunHistoryIndex.load(std::memory_order_relaxed);
    std::string result;
    int32_t displayCount = std::min(count, static_cast<int32_t>(XRUN_HISTORY_SIZE));

    for (int32_t i = 0; i < displayCount; ++i) {
        size_t idx = (currIdx + XRUN_HISTORY_SIZE - displayCount + i) % XRUN_HISTORY_SIZE;
        char buf[128];
        snprintf(buf, sizeof(buf), "[#%d: t=%.2fs, ringBuf=%d fr, UI='%s']\n",
                 i + 1,
                 mXRunHistory[idx].timeSincePlaySec,
                 mXRunHistory[idx].ringBufferFrames,
                 mXRunHistory[idx].lastUiCommand);
        result += buf;
    }
    return result;
}

/**
 * Audio Producer Loop (Dedicated background thread for mixing and SoundTouch).
 */
void AudioEngine::producerLoop() {
#if defined(__ANDROID__)
    // Elevate producer thread priority to real-time audio priority (-16)
    setpriority(PRIO_PROCESS, 0, -16);
#endif

    const int32_t PRODUCER_CHUNK = 256; // frames
    std::vector<float> chunkBuf(PRODUCER_CHUNK * mChannelCount);

    while (mProducerRunning.load(std::memory_order_relaxed)) {
        if (!mIsPlaying.load(std::memory_order_relaxed)) {
            std::unique_lock<std::mutex> lock(mWakeMutex);
            mWakeCv.wait(lock, [this]{
                return mIsPlaying.load(std::memory_order_relaxed) || !mProducerRunning.load(std::memory_order_relaxed);
            });
            continue;
        }

        // Target ring buffer fill: 60-80 ms (TARGET_RING_BUFFER_FRAMES = 3584 frames = ~74.6 ms)
        size_t availableFrames = mRingBuffer.availableRead() / mChannelCount;
        size_t freeSamples = mRingBuffer.availableWrite();
        size_t chunkSamples = static_cast<size_t>(PRODUCER_CHUNK * mChannelCount);

        if (availableFrames < TARGET_RING_BUFFER_FRAMES && freeSamples >= chunkSamples) {
            std::unique_lock<std::mutex> renderLock(mRenderMutex, std::try_to_lock);
            if (!renderLock || !mIsPlaying.load(std::memory_order_acquire)) continue;
            auto start = std::chrono::steady_clock::now();
            int32_t produced = mDspCore.renderChunk(chunkBuf.data(), PRODUCER_CHUNK);
            auto end = std::chrono::steady_clock::now();

            int64_t durNs = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();
            mProducerBlocks.fetch_add(1, std::memory_order_relaxed);
            mTotalProducerDurationNs.fetch_add(durNs, std::memory_order_relaxed);

            int64_t currMax = mMaxProducerDurationNs.load(std::memory_order_relaxed);
            while (durNs > currMax && !mMaxProducerDurationNs.compare_exchange_weak(currMax, durNs, std::memory_order_relaxed));

            if (produced > 0) {
                mRingBuffer.write(chunkBuf.data(), produced * mChannelCount);
            }
            if (produced < PRODUCER_CHUNK && mDspCore.isFinished()) {
                mEndOfStream.store(true, std::memory_order_release);
            }

            // Track min ring buffer fill level
            int32_t currentAvail = static_cast<int32_t>(mRingBuffer.availableRead() / mChannelCount);
            int32_t currMin = mMinRingBufferFrames.load(std::memory_order_relaxed);
            while (currentAvail < currMin && !mMinRingBufferFrames.compare_exchange_weak(currMin, currentAvail, std::memory_order_relaxed));
        } else {
            // Target cushion reached (60-80 ms) or buffer temporarily full, wait briefly on CV with 2ms timeout
            std::unique_lock<std::mutex> lock(mWakeMutex);
            mWakeCv.wait_for(lock, std::chrono::milliseconds(2));
        }
    }
}

/**
 * Real-time Audio Callback (Oboe thread).
 * Must be 100% lock-free, zero allocation, zero I/O, zero JNI, zero logging.
 */
oboe::DataCallbackResult AudioEngine::onAudioReady(
    oboe::AudioStream *audioStream,
    void *audioData,
    int32_t numFrames
) {
    auto start = std::chrono::steady_clock::now();
    float* output = static_cast<float*>(audioData);
    size_t samplesNeeded = static_cast<size_t>(numFrames * mChannelCount);
    if (!mIsPlaying.load(std::memory_order_acquire)) {
        std::fill(output, output + samplesNeeded, 0.0f);
        return oboe::DataCallbackResult::Continue;
    }

    // A callback must not overwrite the read cursor after a seek flush.
    std::unique_lock<std::mutex> readLock(mRingReadMutex, std::try_to_lock);
    if (!readLock) {
        std::fill(output, output + samplesNeeded, 0.0f);
        return oboe::DataCallbackResult::Continue;
    }
    // Intentional rebuffering state (e.g. after seek or initial start):
    // Output silence until buffer reaches prefill threshold (3072 frames = ~64 ms).
    // NEVER count intentional rebuffering silence as an underrun!
    if (mIsRebuffering.load(std::memory_order_acquire)) {
        size_t availableFrames = mRingBuffer.availableRead() / mChannelCount;
        if (availableFrames < PREFILL_THRESHOLD_FRAMES && !mEndOfStream.load(std::memory_order_acquire)) {
            std::fill(output, output + samplesNeeded, 0.0f);
            return oboe::DataCallbackResult::Continue;
        } else {
            // Buffer threshold reached! Exit rebuffering state cleanly
            mIsRebuffering.store(false, std::memory_order_release);
        }
    }

    size_t read = mRingBuffer.read(output, samplesNeeded);
    readLock.unlock();

    if (read < samplesNeeded) {
        // Underflow: zero-fill remaining frames
        std::fill(output + read, output + samplesNeeded, 0.0f);
        if (mEndOfStream.load(std::memory_order_acquire)) {
            mDrained.store(true, std::memory_order_relaxed);
            return oboe::DataCallbackResult::Continue;
        }
        mTotalUnderruns.fetch_add(1, std::memory_order_relaxed);
        mUnderrunsSincePlay.fetch_add(1, std::memory_order_relaxed);

        // Record XRun in circular history buffer
        auto now = std::chrono::steady_clock::now();
        double timeSec = std::chrono::duration<double>(now - mPlayStartTime).count();
        size_t idx = mXRunHistoryIndex.fetch_add(1, std::memory_order_relaxed) % XRUN_HISTORY_SIZE;
        mXRunHistory[idx].timeSincePlaySec = timeSec;
        mXRunHistory[idx].ringBufferFrames = static_cast<int32_t>(read / mChannelCount);

        // Non-blocking try_to_lock to record UI command without priority inversion
        std::unique_lock<std::mutex> lock(mUiCmdMutex, std::try_to_lock);
        if (lock.owns_lock()) {
            strncpy(mXRunHistory[idx].lastUiCommand, mLastUiCommand, sizeof(mXRunHistory[idx].lastUiCommand) - 1);
            mXRunHistory[idx].lastUiCommand[sizeof(mXRunHistory[idx].lastUiCommand) - 1] = '\0';
        } else {
            strncpy(mXRunHistory[idx].lastUiCommand, "busy", sizeof(mXRunHistory[idx].lastUiCommand) - 1);
            mXRunHistory[idx].lastUiCommand[sizeof(mXRunHistory[idx].lastUiCommand) - 1] = '\0';
        }

        int32_t count = mXRunHistoryCount.load(std::memory_order_relaxed);
        if (count < static_cast<int32_t>(XRUN_HISTORY_SIZE)) {
            mXRunHistoryCount.fetch_add(1, std::memory_order_relaxed);
        }
    }

    auto end = std::chrono::steady_clock::now();
    int64_t durNs = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();

    mTotalCallbacks.fetch_add(1, std::memory_order_relaxed);
    mTotalCallbackDurationNs.fetch_add(durNs, std::memory_order_relaxed);

    int64_t currMax = mMaxCallbackDurationNs.load(std::memory_order_relaxed);
    while (durNs > currMax && !mMaxCallbackDurationNs.compare_exchange_weak(currMax, durNs, std::memory_order_relaxed));

    int64_t budgetNs = (static_cast<int64_t>(numFrames) * 1000000000LL) / mSampleRate;
    if (durNs > budgetNs) {
        mCallbacksOverBudget.fetch_add(1, std::memory_order_relaxed);
    }

    return oboe::DataCallbackResult::Continue;
}

} // namespace splislices
