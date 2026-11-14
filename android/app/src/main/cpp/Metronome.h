#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <utility>
#include <vector>

namespace splislices {

// Keep the mapping of source frames to SoundTouch output in the same order as
// samples submitted to it. A new span marks a seek, loop wrap, or tempo change.
class Metronome {
public:
    void setBeats(std::vector<int64_t> beats) {
        mBeats = std::move(beats);
        clear();
    }

    void configure(bool enabled, float volume, int subdivision) {
        mVolume.store(std::clamp(volume, 0.f, 1.f), std::memory_order_relaxed);
        mSubdivision.store(enabled ? std::clamp(subdivision, 1, 3) : 0, std::memory_order_relaxed);
    }

    int64_t outputSourceFrame() const { return mOutputSourceFrame.load(std::memory_order_relaxed); }

    void clear() {
        mRead = mSize = 0;
        mPhase = 0;
        mTail = 0;
        mNextClick = 0;
        mLastSubdivision = 0;
        mLastEnd = -1;
        mOutputSourceFrame.store(-1, std::memory_order_relaxed);
    }

    void submit(int64_t start, int frames, double tempo) {
        if (mSize > 0) {
            auto& tail = mSpans[(mRead + mSize - 1) % mSpans.size()];
            if (tail.end == start && tail.tempo == tempo) {
                tail.end += frames;
                return;
            }
        }
        // SoundTouch buffers a small fraction of a second, and the loop UI
        // requires at least 0.1s. Capacity also covers rapid tempo changes.
        if (mSize == mSpans.size()) clear();
        if (mSize == 0 && mLastEnd != start) {
            mPhase = 0;
            mLastSubdivision = 0;
        }
        mSpans[(mRead + mSize++) % mSpans.size()] = {start, start + frames, tempo};
    }

    void mix(float* samples, int frames, int channels, int sampleRate) {
        const int subdivision = mSubdivision.load(std::memory_order_relaxed);
        if (subdivision == 0) {
            mLastSubdivision = mTail = 0;
            while (frames > 0 && mSize > 0) {
                const auto& span = mSpans[mRead];
                const auto remaining = std::max(0, static_cast<int>(std::ceil((span.end - span.start - mPhase) / span.tempo)));
                const int advance = std::min(frames, remaining);
                frames -= advance;
                mPhase += advance * span.tempo;
                advanceSpan();
            }
            publishPosition();
            return;
        }
        const float volume = mVolume.load(std::memory_order_relaxed) * .42f;
        const int length = sampleRate / 50;
        const double angularStep = 6.283185307179586 * 1500 / sampleRate;
        for (int i = 0; i < frames; ++i) {
            advanceSpan();
            if (mSize > 0) {
                const auto& span = mSpans[mRead];
                const double source = span.start + mPhase;
                if (mLastSubdivision != subdivision) {
                    const auto next = std::lower_bound(mBeats.begin(), mBeats.end(), source);
                    size_t index = static_cast<size_t>(next - mBeats.begin());
                    if (subdivision == 1) mNextClick = (index + 1) / 2;
                    else if (subdivision == 2) mNextClick = index;
                    else {
                        mNextClick = 2 * index;
                        if (index > 0 && index < mBeats.size() && beat(2 * index - 1, 3) >= source)
                            --mNextClick;
                    }
                    mLastSubdivision = subdivision;
                }
                const auto click = beat(mNextClick, subdivision);
                if (click >= 0 && click < span.end && click <= source + 1e-7) {
                    ++mNextClick;
                    mTail = length;
                }
            }
            if (mSize > 0) mPhase += mSpans[mRead].tempo;
            else mPhase = 0;
            if (mTail > 0) {
                const float envelope = static_cast<float>(mTail) / length;
                const float click = volume * envelope * envelope * std::sin((length - mTail) * angularStep);
                --mTail;
                for (int c = 0; c < channels; ++c) {
                    auto& sample = samples[i * channels + c];
                    // Leave room for the click even when the backing mix is near full scale.
                    sample = std::clamp(sample, -1.f, 1.f) * (1.f - std::abs(click)) + click;
                }
            }
        }
        publishPosition();
    }

private:
    void publishPosition() {
        const auto frame = mSize > 0 ? mSpans[mRead].start + static_cast<int64_t>(mPhase) : mLastEnd;
        mOutputSourceFrame.store(frame, std::memory_order_relaxed);
    }

    void advanceSpan() {
        while (mSize > 0 && mPhase >= mSpans[mRead].end - mSpans[mRead].start - 1e-7) {
            const auto& span = mSpans[mRead];
            mPhase = std::max(0., mPhase - (span.end - span.start));
            mLastEnd = span.end;
            const auto tempo = span.tempo;
            mRead = (mRead + 1) % mSpans.size();
            --mSize;
            if (mSize > 0) {
                mPhase = mPhase / tempo * mSpans[mRead].tempo;
                if (mSpans[mRead].start != mLastEnd) mLastSubdivision = 0;
            }
        }
    }

    int64_t beat(size_t click, int subdivision) const {
        const size_t index = subdivision == 1 ? click * 2 : subdivision == 3 ? click / 2 : click;
        if (index >= mBeats.size()) return -1;
        if (subdivision != 3 || click % 2 == 0) return mBeats[index];
        if (index + 1 == mBeats.size()) return -1;
        return mBeats[index] + (mBeats[index + 1] - mBeats[index]) / 2;
    }

    struct Span { int64_t start, end; double tempo; };
    std::array<Span, 1024> mSpans{};
    std::vector<int64_t> mBeats;
    size_t mRead = 0;
    size_t mSize = 0;
    double mPhase = 0;
    int64_t mLastEnd = -1;
    size_t mNextClick = 0;
    int mLastSubdivision = 0;
    int mTail = 0;
    std::atomic<int> mSubdivision{0};
    std::atomic<float> mVolume{.8f};
    std::atomic<int64_t> mOutputSourceFrame{-1};
};

} // namespace splislices
