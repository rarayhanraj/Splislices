#include "DspCore.h"
#include <android/log.h>
#include <errno.h>
#include <sys/stat.h>

#define LOG_TAG "SplislicesDspCore"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace splislices {

DspCore::DspCore() {
    init(48000, 2);
}

DspCore::~DspCore() {
    clearStems();
}

void DspCore::init(int32_t sampleRate, int32_t channelCount) {
    mSampleRate = sampleRate;
    mChannelCount = channelCount;

    mSoundTouch.setSampleRate(mSampleRate);
    mSoundTouch.setChannels(mChannelCount);
    mSoundTouch.setTempo(1.0f);
    mSoundTouch.setPitchSemiTones(0.0f);

    // High quality time stretch settings
    mSoundTouch.setSetting(SETTING_USE_AA_FILTER, 1);
    mSoundTouch.setSetting(SETTING_USE_QUICKSEEK, 0);

    mMixBuffer.resize(1024 * mChannelCount, 0.0f);
    mReceiveBuffer.resize(1024 * mChannelCount, 0.0f);

    mAppliedTempo = 1.0f;
    mAppliedTranspose = 0.0f;
    mFadeState.store(FadeState::None, std::memory_order_release);
    mFadeFrameCount.store(0, std::memory_order_release);
    mLastTempoUpdateTime = std::chrono::steady_clock::now();
    mLastTransposeUpdateTime = std::chrono::steady_clock::now();
    mLastPrefetchedFrame = -1;
}

void DspCore::reset() {
    mSoundTouch.clear();
    mMetronome.clear();
    mFlushed = false;
    mCurrentMasterSourceFrame.store(0, std::memory_order_release);
    mPendingSeekFrame.store(-1, std::memory_order_relaxed);
    mFadeState.store(FadeState::None, std::memory_order_release);
    mFadeFrameCount.store(0, std::memory_order_release);
    mLastPrefetchedFrame = -1;
    for (auto& s : mStems) {
        s.currentFrame.store(0, std::memory_order_release);
    }
}

bool DspCore::loadStemMmap(int32_t index, const std::string& rawPcmPath, int64_t totalFrames) {
    if (index >= static_cast<int32_t>(mStems.size())) {
        mStems.resize(index + 1);
    }

    mStems[index].cleanup();

    int fd = open(rawPcmPath.c_str(), O_RDONLY);
    if (fd < 0) {
        LOGE("Failed to open PCM file: %s (errno=%d)", rawPcmPath.c_str(), errno);
        return false;
    }

    size_t fileSize = totalFrames * mChannelCount * sizeof(float);
    struct stat info {};
    if (totalFrames <= 0 || fstat(fd, &info) != 0 || info.st_size < 0 ||
        static_cast<uint64_t>(info.st_size) != fileSize) {
        LOGE("Invalid PCM cache size: %s", rawPcmPath.c_str());
        close(fd);
        return false;
    }
    void* map = mmap(nullptr, fileSize, PROT_READ, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) {
        LOGE("Failed to mmap PCM file: %s (errno=%d)", rawPcmPath.c_str(), errno);
        close(fd);
        return false;
    }

    madvise(map, fileSize, MADV_SEQUENTIAL);

    mStems[index].path = rawPcmPath;
    mStems[index].pcmData = static_cast<float*>(map);
    mStems[index].totalFrames = totalFrames;
    mStems[index].fd = fd;
    mStems[index].mmapSize = fileSize;
    mStems[index].isMmapped = true;
    mStems[index].currentFrame.store(0, std::memory_order_release);

    int64_t currentMax = mMaxTotalFrames.load(std::memory_order_relaxed);
    if (totalFrames > currentMax) {
        mMaxTotalFrames.store(totalFrames, std::memory_order_release);
    }

    LOGI("Loaded stem [%d] via mmap: %s (%lld frames, %.2f MB)",
         index, rawPcmPath.c_str(), (long long)totalFrames, (double)fileSize / (1024 * 1024));
    return true;
}

void DspCore::clearStems() {
    for (auto& s : mStems) {
        s.cleanup();
    }
    mStems.clear();
    mMaxTotalFrames.store(0, std::memory_order_release);
    mCurrentMasterSourceFrame.store(0, std::memory_order_release);
    mSoundTouch.clear();
    mMetronome.clear();
    mFlushed = false;
}

void DspCore::setStemVolume(int32_t index, float volume) {
    if (index >= 0 && index < static_cast<int32_t>(mStems.size())) {
        mStems[index].volume.store(std::max(0.0f, std::min(1.0f, volume)), std::memory_order_relaxed);
    }
}

void DspCore::setStemMute(int32_t index, bool mute) {
    if (index >= 0 && index < static_cast<int32_t>(mStems.size())) {
        mStems[index].isMuted.store(mute, std::memory_order_relaxed);
    }
}

void DspCore::setMasterVolume(float volume) {
    mMasterVolume.store(std::max(0.0f, std::min(1.0f, volume)), std::memory_order_relaxed);
}

void DspCore::setTempo(float factor) {
    float clamped = std::max(0.5f, std::min(1.5f, factor));
    mTargetTempoFactor.store(clamped, std::memory_order_relaxed);
}

void DspCore::setTranspose(float semiTones) {
    float clamped = std::max(-6.0f, std::min(6.0f, semiTones));
    mTargetTransposeSemiTones.store(clamped, std::memory_order_relaxed);
}

void DspCore::seekTo(int64_t frame) {
    if (frame < 0) frame = 0;
    mPendingSeekFrame.store(frame, std::memory_order_release);
}

void DspCore::setLoop(int64_t startFrame, int64_t endFrame, bool enabled) {
    if (startFrame < 0) startFrame = 0;
    if (endFrame < startFrame) endFrame = startFrame;
    mLoopStartFrame.store(startFrame, std::memory_order_relaxed);
    mLoopEndFrame.store(endFrame, std::memory_order_relaxed);
    mLoopEnabled.store(enabled, std::memory_order_relaxed);
}

void DspCore::startSeekFadeOut(int32_t fadeFrames) {
    mFadeFramesTotal.store(fadeFrames > 0 ? fadeFrames : 384, std::memory_order_relaxed);
    mFadeFrameCount.store(0, std::memory_order_release);
    mFadeState.store(FadeState::FadeOut, std::memory_order_release);
}

void DspCore::prefetchUpcomingPages(int64_t fromFrame, int64_t frameCount) {
#if defined(__linux__) || defined(__ANDROID__)
    for (auto& s : mStems) {
        if (!s.isMmapped || !s.pcmData || s.mmapSize == 0) continue;
        int64_t startByte = fromFrame * mChannelCount * sizeof(float);
        int64_t lengthBytes = frameCount * mChannelCount * sizeof(float);
        if (startByte < static_cast<int64_t>(s.mmapSize)) {
            size_t validLen = std::min(static_cast<size_t>(lengthBytes), s.mmapSize - static_cast<size_t>(startByte));
            madvise(reinterpret_cast<char*>(s.pcmData) + startByte, validLen, MADV_WILLNEED);
        }
    }
#endif
}

double DspCore::getStemDriftMs() const {
    if (mStems.empty() || mSampleRate <= 0) return 0.0;
    int64_t masterPos = mCurrentMasterSourceFrame.load(std::memory_order_relaxed);
    int64_t maxDelta = 0;
    for (const auto& s : mStems) {
        if (!s.pcmData) continue;
        int64_t d = std::abs(s.currentFrame.load(std::memory_order_relaxed) - masterPos);
        if (d > maxDelta) maxDelta = d;
    }
    return (static_cast<double>(maxDelta) / mSampleRate) * 1000.0;
}

int32_t DspCore::renderChunk(float* outBuffer, int32_t maxFramesToProduce) {
    if (maxFramesToProduce <= 0 || mStems.empty()) return 0;

    // Handle pending seek
    int64_t seekTarget = mPendingSeekFrame.exchange(-1, std::memory_order_acq_rel);
    if (seekTarget >= 0) {
        int64_t maxF = mMaxTotalFrames.load(std::memory_order_relaxed);
        if (seekTarget > maxF) seekTarget = maxF;
        mCurrentMasterSourceFrame.store(seekTarget, std::memory_order_release);
        for (auto& s : mStems) {
            s.currentFrame.store(seekTarget, std::memory_order_release);
        }
        mSoundTouch.clear();
        mMetronome.clear();
        mFlushed = false;

        // Switch to FadeIn immediately from the seek target
        mFadeState.store(FadeState::FadeIn, std::memory_order_release);
        mFadeFrameCount.store(0, std::memory_order_release);
        mLastPrefetchedFrame = seekTarget;
        prefetchUpcomingPages(seekTarget, mSampleRate * 4);
    }

    auto now = std::chrono::steady_clock::now();

    // Coalesce and rate-limit tempo parameter (at most once every 30ms to prevent CPU saturation)
    float targetTempo = mTargetTempoFactor.load(std::memory_order_relaxed);
    if (std::abs(targetTempo - mAppliedTempo) > 0.0005f) {
        int64_t ms = std::chrono::duration_cast<std::chrono::milliseconds>(now - mLastTempoUpdateTime).count();
        if (ms >= 30) {
            mSoundTouch.setTempo(targetTempo);
            mAppliedTempo = targetTempo;
            mLastTempoUpdateTime = now;
        }
    }

    // Coalesce and rate-limit transpose parameter (at most once every 30ms)
    float targetTranspose = mTargetTransposeSemiTones.load(std::memory_order_relaxed);
    if (std::abs(targetTranspose - mAppliedTranspose) > 0.0005f) {
        int64_t ms = std::chrono::duration_cast<std::chrono::milliseconds>(now - mLastTransposeUpdateTime).count();
        if (ms >= 30) {
            mSoundTouch.setPitchSemiTones(targetTranspose);
            mAppliedTranspose = targetTranspose;
            mLastTransposeUpdateTime = now;
        }
    }

    // Periodic prefetch: every 2 seconds of playback, advise the next 4 seconds
    int64_t curPos = mCurrentMasterSourceFrame.load(std::memory_order_relaxed);
    if (mLastPrefetchedFrame < 0 || curPos >= mLastPrefetchedFrame + (mSampleRate * 2)) {
        mLastPrefetchedFrame = curPos;
        prefetchUpcomingPages(curPos, mSampleRate * 4);
    }

    auto receive = [this](float* output, int frames) {
        const int got = static_cast<int>(mSoundTouch.receiveSamples(output, frames));
        mMetronome.mix(output, got, mChannelCount, mSampleRate);
        return got;
    };

    // First pull any already-available samples in SoundTouch
    int32_t produced = receive(outBuffer, maxFramesToProduce);
    if (produced >= maxFramesToProduce) {
        return produced;
    }

    const int32_t CHUNK_SIZE = 512;
    if (mMixBuffer.size() < static_cast<size_t>(CHUNK_SIZE * mChannelCount)) {
        mMixBuffer.resize(CHUNK_SIZE * mChannelCount);
    }

    int64_t maxTotal = mMaxTotalFrames.load(std::memory_order_relaxed);
    if (maxTotal <= 0) return produced;

    while (produced < maxFramesToProduce) {
        int64_t srcPos = mCurrentMasterSourceFrame.load(std::memory_order_relaxed);

        const bool loopOn = mLoopEnabled.load(std::memory_order_relaxed);
        const int64_t loopStart = std::min(maxTotal, mLoopStartFrame.load(std::memory_order_relaxed));
        const int64_t loopEnd = std::min(maxTotal, mLoopEndFrame.load(std::memory_order_relaxed));

        if (srcPos >= maxTotal) {
            if (loopOn && loopEnd > loopStart) {
                srcPos = loopStart;
                mCurrentMasterSourceFrame.store(loopStart, std::memory_order_release);
            } else {
                // End of track: flush SoundTouch remaining samples
                if (!mFlushed) {
                    mSoundTouch.flush();
                    mFlushed = true;
                }
                int32_t rem = receive(
                    outBuffer + produced * mChannelCount,
                    maxFramesToProduce - produced
                );
                produced += rem;
                break;
            }
        }

        int32_t framesToMix = CHUNK_SIZE;
        if (loopOn && loopEnd > loopStart) {
            int64_t remLoop = loopEnd - srcPos;
            if (remLoop <= 0) {
                srcPos = loopStart;
                mCurrentMasterSourceFrame.store(loopStart, std::memory_order_release);
                remLoop = loopEnd - loopStart;
            }
            if (framesToMix > remLoop) {
                framesToMix = static_cast<int32_t>(remLoop);
            }
        } else {
            int64_t remTrack = maxTotal - srcPos;
            if (framesToMix > remTrack) {
                framesToMix = static_cast<int32_t>(remTrack);
            }
        }

        if (framesToMix <= 0) break;

        // Clear mix buffer
        std::fill(mMixBuffer.begin(), mMixBuffer.begin() + framesToMix * mChannelCount, 0.0f);
        float masterVol = mMasterVolume.load(std::memory_order_relaxed);

        // Mix all active stems
        for (size_t s = 0; s < mStems.size(); ++s) {
            if (mStems[s].isMuted.load(std::memory_order_relaxed) || mStems[s].pcmData == nullptr) {
                continue;
            }
            float vol = mStems[s].volume.load(std::memory_order_relaxed);
            if (vol <= 0.0001f) continue;

            const float* stemPcm = mStems[s].pcmData;
            int64_t stemTotal = mStems[s].totalFrames;

            for (int32_t f = 0; f < framesToMix; ++f) {
                int64_t idx = srcPos + f;
                if (idx < stemTotal) {
                    size_t offset = static_cast<size_t>(idx * mChannelCount);
                    size_t mixOffset = static_cast<size_t>(f * mChannelCount);
                    for (int32_t c = 0; c < mChannelCount; ++c) {
                        mMixBuffer[mixOffset + c] += stemPcm[offset + c] * vol;
                    }
                }
            }
            mStems[s].currentFrame.store(srcPos + framesToMix, std::memory_order_release);
        }

        // Clickless loop micro-crossfade: if wrapping near loopEnd
        if (loopOn && loopEnd > loopStart && (srcPos + framesToMix >= loopEnd)) {
            const int32_t XFADE = std::min(256, static_cast<int32_t>(loopEnd - loopStart));
            int32_t xfadeStartInChunk = static_cast<int32_t>(loopEnd - srcPos - XFADE);
            if (xfadeStartInChunk < 0) xfadeStartInChunk = 0;

            for (int32_t f = xfadeStartInChunk; f < framesToMix; ++f) {
                int64_t frameIdx = srcPos + f;
                if (frameIdx >= loopEnd - XFADE && frameIdx < loopEnd) {
                    float t = static_cast<float>(frameIdx - (loopEnd - XFADE)) / static_cast<float>(XFADE);
                    int64_t wrapFrame = loopStart + (frameIdx - (loopEnd - XFADE));
                    for (size_t s = 0; s < mStems.size(); ++s) {
                        if (mStems[s].isMuted.load(std::memory_order_relaxed) || !mStems[s].pcmData) continue;
                        float vol = mStems[s].volume.load(std::memory_order_relaxed);
                        const float* stemPcm = mStems[s].pcmData;
                        if (wrapFrame < mStems[s].totalFrames) {
                            size_t wrapOffset = static_cast<size_t>(wrapFrame * mChannelCount);
                            size_t mixOffset = static_cast<size_t>(f * mChannelCount);
                            for (int32_t c = 0; c < mChannelCount; ++c) {
                                float originalSample = mMixBuffer[mixOffset + c];
                                float targetSample = stemPcm[wrapOffset + c] * vol;
                                mMixBuffer[mixOffset + c] = (1.0f - t) * originalSample + t * targetSample;
                            }
                        }
                    }
                }
            }
        }

        // Apply seek fade ramp (FadeOut or FadeIn)
        FadeState fade = mFadeState.load(std::memory_order_relaxed);
        if (fade == FadeState::FadeOut) {
            int32_t total = mFadeFramesTotal.load(std::memory_order_relaxed);
            int32_t count = mFadeFrameCount.load(std::memory_order_relaxed);
            for (int32_t f = 0; f < framesToMix; ++f) {
                float gain = 0.0f;
                if (count < total) {
                    gain = 1.0f - (static_cast<float>(count) / static_cast<float>(total));
                    count++;
                }
                size_t mixOffset = static_cast<size_t>(f * mChannelCount);
                for (int32_t c = 0; c < mChannelCount; ++c) {
                    mMixBuffer[mixOffset + c] *= gain;
                }
            }
            mFadeFrameCount.store(count, std::memory_order_relaxed);
        } else if (fade == FadeState::FadeIn) {
            int32_t total = mFadeFramesTotal.load(std::memory_order_relaxed);
            int32_t count = mFadeFrameCount.load(std::memory_order_relaxed);
            for (int32_t f = 0; f < framesToMix; ++f) {
                float gain = 1.0f;
                if (count < total) {
                    gain = static_cast<float>(count) / static_cast<float>(total);
                    count++;
                } else {
                    mFadeState.store(FadeState::None, std::memory_order_relaxed);
                }
                size_t mixOffset = static_cast<size_t>(f * mChannelCount);
                for (int32_t c = 0; c < mChannelCount; ++c) {
                    mMixBuffer[mixOffset + c] *= gain;
                }
            }
            mFadeFrameCount.store(count, std::memory_order_relaxed);
        }

        // Apply master volume and polynomial soft limiter
        for (size_t i = 0; i < static_cast<size_t>(framesToMix * mChannelCount); ++i) {
            mMixBuffer[i] = softLimit(mMixBuffer[i] * masterVol);
        }

        mCurrentMasterSourceFrame.store(srcPos + framesToMix, std::memory_order_release);

        // Feed SoundTouch
        mMetronome.submit(srcPos, framesToMix, mAppliedTempo);
        mSoundTouch.putSamples(mMixBuffer.data(), framesToMix);

        // Receive output
        int32_t needed = maxFramesToProduce - produced;
        int32_t got = receive(
            outBuffer + produced * mChannelCount,
            needed
        );
        produced += got;

        if (got == 0 && framesToMix < CHUNK_SIZE) {
            // Buffer empty at boundary
            break;
        }
    }

    return produced;
}

} // namespace splislices
