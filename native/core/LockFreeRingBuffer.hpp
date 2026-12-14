#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <type_traits>

namespace gb::core {

template <typename Value, std::size_t Capacity>
class LockFreeRingBuffer final {
    static_assert(Capacity >= 2 && (Capacity & (Capacity - 1)) == 0);
    static_assert(std::is_trivially_copyable_v<Value>);

    struct Slot {
        std::atomic<std::size_t> sequence{};
        Value value{};
    };

public:
    LockFreeRingBuffer() noexcept {
        for (std::size_t index = 0; index < Capacity; ++index)
            slots_[index].sequence.store(index, std::memory_order_relaxed);
    }

    LockFreeRingBuffer(const LockFreeRingBuffer&) = delete;
    LockFreeRingBuffer& operator=(const LockFreeRingBuffer&) = delete;

    [[nodiscard]] bool tryPush(const Value& value) noexcept {
        std::size_t position = enqueue_.load(std::memory_order_relaxed);
        for (;;) {
            Slot& slot = slots_[position & (Capacity - 1)];
            const std::size_t sequence = slot.sequence.load(std::memory_order_acquire);
            const auto delta = static_cast<std::intptr_t>(sequence) -
                               static_cast<std::intptr_t>(position);
            if (delta == 0) {
                if (enqueue_.compare_exchange_weak(position, position + 1,
                                                   std::memory_order_relaxed)) {
                    slot.value = value;
                    slot.sequence.store(position + 1, std::memory_order_release);
                    return true;
                }
            } else if (delta < 0) {
                return false;
            } else {
                position = enqueue_.load(std::memory_order_relaxed);
            }
        }
    }

    [[nodiscard]] bool tryPop(Value& value) noexcept {
        std::size_t position = dequeue_.load(std::memory_order_relaxed);
        for (;;) {
            Slot& slot = slots_[position & (Capacity - 1)];
            const std::size_t sequence = slot.sequence.load(std::memory_order_acquire);
            const auto delta = static_cast<std::intptr_t>(sequence) -
                               static_cast<std::intptr_t>(position + 1);
            if (delta == 0) {
                if (dequeue_.compare_exchange_weak(position, position + 1,
                                                   std::memory_order_relaxed)) {
                    value = slot.value;
                    slot.sequence.store(position + Capacity, std::memory_order_release);
                    return true;
                }
            } else if (delta < 0) {
                return false;
            } else {
                position = dequeue_.load(std::memory_order_relaxed);
            }
        }
    }

    [[nodiscard]] bool empty() const noexcept {
        const std::size_t position = dequeue_.load(std::memory_order_acquire);
        const Slot& slot = slots_[position & (Capacity - 1)];
        return slot.sequence.load(std::memory_order_acquire) != position + 1;
    }

    [[nodiscard]] static constexpr std::size_t capacity() noexcept {
        return Capacity;
    }

private:
    alignas(64) std::array<Slot, Capacity> slots_{};
    alignas(64) std::atomic<std::size_t> enqueue_{0};
    alignas(64) std::atomic<std::size_t> dequeue_{0};
};

}
