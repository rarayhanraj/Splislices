#ifndef SPLISLICES_AUDIO_RING_BUFFER_H
#define SPLISLICES_AUDIO_RING_BUFFER_H

#include <atomic>
#include <vector>
#include <cstddef>
#include <algorithm>
#include <cstring>

namespace splislices {

/**
 * Lock-free Single-Producer Single-Consumer (SPSC) Ring Buffer for audio samples (float).
 * Capacity must be a power of two for fast bitmask wrapping.
 */
class AudioRingBuffer {
public:
    explicit AudioRingBuffer(size_t capacity = 16384) {
        // Round up to next power of 2
        mCapacity = 1;
        while (mCapacity < capacity) {
            mCapacity <<= 1;
        }
        mMask = mCapacity - 1;
        mBuffer.resize(mCapacity, 0.0f);
        mWriteIndex.store(0, std::memory_order_relaxed);
        mReadIndex.store(0, std::memory_order_relaxed);
    }

    size_t getCapacity() const { return mCapacity; }
    size_t capacity() const { return mCapacity; }

    size_t availableRead() const {
        size_t writeIdx = mWriteIndex.load(std::memory_order_acquire);
        size_t readIdx = mReadIndex.load(std::memory_order_relaxed);
        return writeIdx - readIdx;
    }

    size_t availableWrite() const {
        return mCapacity - availableRead();
    }

    void clear() {
        size_t writeIdx = mWriteIndex.load(std::memory_order_relaxed);
        mReadIndex.store(writeIdx, std::memory_order_release);
    }

    size_t write(const float* src, size_t count) {
        size_t freeSpace = availableWrite();
        size_t toWrite = std::min(count, freeSpace);
        if (toWrite == 0) return 0;

        size_t writeIdx = mWriteIndex.load(std::memory_order_relaxed);
        size_t startOffset = writeIdx & mMask;
        size_t firstPart = std::min(toWrite, mCapacity - startOffset);
        size_t secondPart = toWrite - firstPart;

        std::memcpy(&mBuffer[startOffset], src, firstPart * sizeof(float));
        if (secondPart > 0) {
            std::memcpy(&mBuffer[0], src + firstPart, secondPart * sizeof(float));
        }

        mWriteIndex.store(writeIdx + toWrite, std::memory_order_release);
        return toWrite;
    }

    size_t read(float* dst, size_t count) {
        size_t avail = availableRead();
        size_t toRead = std::min(count, avail);
        if (toRead == 0) return 0;

        size_t readIdx = mReadIndex.load(std::memory_order_relaxed);
        size_t startOffset = readIdx & mMask;
        size_t firstPart = std::min(toRead, mCapacity - startOffset);
        size_t secondPart = toRead - firstPart;

        std::memcpy(dst, &mBuffer[startOffset], firstPart * sizeof(float));
        if (secondPart > 0) {
            std::memcpy(dst + firstPart, &mBuffer[0], secondPart * sizeof(float));
        }

        mReadIndex.store(readIdx + toRead, std::memory_order_release);
        return toRead;
    }

private:
    size_t mCapacity;
    size_t mMask;
    std::vector<float> mBuffer;
    alignas(64) std::atomic<size_t> mWriteIndex{0};
    alignas(64) std::atomic<size_t> mReadIndex{0};
};

} // namespace splislices

#endif // SPLISLICES_AUDIO_RING_BUFFER_H
