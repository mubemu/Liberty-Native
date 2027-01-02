#pragma once

#include <array>
#include <atomic>
#include <cstdint>

namespace rex::graphics::gta4_native {
// Clock sidecars belong to this renderer. The game-facing command ABI, frame
// row width, event ABI, graphics order, and Vulkan synchronization do not change.
// CPU is CLOCK_THREAD_CPUTIME_ID, wall is the recorder's monotonic clock.
// In particular, the submitting thread is NOT necessarily the simulation thread.
class NativeCpuPath {
 public:
  static constexpr uint32_t kUnknown = UINT32_MAX;
  static constexpr bool Capture(uint32_t id) {
    return id && id != kUnknown && ((id & 15u) == 15u || !(id & 15u));
  }
  static constexpr uint32_t Elapsed(int64_t before, int64_t after) {
    return before < 0 || after < before || after - before >= int64_t(kUnknown)
               ? kUnknown : uint32_t(after - before);
  }

  // Fixed, best-effort frame-path sidecar. IDs 112..127 have the same
  // monotonic timestamp and join to the native frame by guest ID.
  struct FramePath {
    static constexpr int kBaseEvent = 112;
    enum Field : unsigned {
      kGuestId, kPresentSetup, kProducerQueueLock, kProducerBackpressure,
      kProducerPublish, kQueueResidence, kWorkerSetup, kWorkerHandoff,
      kRecorderDispatch, kPreRefresh, kPreCallback, kSlotAwait,
      kCallbackWall, kPostCallback, kPostRefresh, kFenceAcquisition, kFields
    };
    static_assert(kBaseEvent + kFields == 128);
    std::array<uint32_t, kFields> values;
    int64_t ready, refresh, callback, callback_end, refresh_end;
    bool armed = false;
    FramePath() noexcept = default;
    FramePath(const FramePath& source) noexcept { *this = source; }
    FramePath& operator=(const FramePath& source) noexcept {
      armed = source.armed;
      if (armed) {
        values = source.values;
        ready = source.ready;
        refresh = source.refresh;
        callback = source.callback;
        callback_end = source.callback_end;
        refresh_end = source.refresh_end;
      }
      return *this;
    }
    void Arm(uint32_t id) {
      armed = true;
      values.fill(kUnknown);
      values[kGuestId] = id;
      ready = refresh = callback = callback_end = refresh_end = -1;
    }
    void Set(Field field, int64_t begin, int64_t end) { values[field] = Elapsed(begin, end); }
    void AwaitTicks(uint64_t ticks, uint64_t frequency) {
      if (!frequency) return;
      const double us = double(ticks) * 1000000.0 / double(frequency);
      if (us < double(kUnknown)) values[kSlotAwait] = uint32_t(us);
    }
    void Finish(int64_t handoff, int64_t recorder, int64_t end) {
      Set(kWorkerHandoff, handoff, ready);
      Set(kRecorderDispatch, ready, recorder);
      Set(kPreRefresh, recorder, refresh);
      Set(kPreCallback, refresh, callback);
      Set(kCallbackWall, callback, callback_end);
      Set(kPostCallback, callback_end, refresh_end);
      Set(kPostRefresh, refresh_end, end);
    }
  };

  struct Stamp {
    uint32_t id = 0;
    uint32_t guest_interval = kUnknown;
    uint32_t submitter_cpu = kUnknown;
    uint32_t to_worker = kUnknown;
    uint32_t recorder_wait = kUnknown;
    int64_t handoff = -1;
    FramePath frame_path{};
    std::array<uint32_t, 8> Packet(int64_t recorder_start, int64_t published,
                                   int64_t cpu_start, int64_t cpu_end) const {
      return {id, guest_interval, submitter_cpu, to_worker, recorder_wait,
              Elapsed(handoff, recorder_start), Elapsed(recorder_start, published),
              Elapsed(cpu_start, cpu_end)};
    }
  };

  // Called exclusively on the thread capturing each title Present. No clock
  // subtraction across thread switches, title devices, gaps or renderer resets.
  uint32_t OnPresent(uint32_t id, uint32_t device, int64_t wall, int64_t cpu) {
    struct Cursor { uint64_t owner; uint32_t id, device; int64_t wall, cpu; };
    static thread_local Cursor previous{};
    if (!Capture(id)) return 0;
    if (id & 15u) {
      previous = {owner_, id, device, wall, cpu};
      return 0;
    }
    Stamp sample{};
    sample.id = id;
    sample.frame_path.Arm(id);
    if (previous.owner == owner_ && previous.device == device && previous.id + 1 == id) {
      sample.guest_interval = Elapsed(previous.wall, wall);
      if (sample.guest_interval != kUnknown) sample.submitter_cpu = Elapsed(previous.cpu, cpu);
    }
    previous = {};
    // A preallocated, best-effort sidecar. Never wait on another thread; a
    // missed/overwritten sample yields no row, never a different frame's time.
    if (busy_.test_and_set(std::memory_order_acquire)) return 0;
    if (!++sequence_) ++sequence_;
    const uint32_t key = sequence_;
    slots_[key % slots_.size()] = {key, wall, -1, sample};
    busy_.clear(std::memory_order_release);
    return key;
  }

  // Producer owns the queue lock at this point, so dispatch cannot race
  // this stamp. Never block for telemetry; dropped samples stay unknown.
  void OnQueued(uint32_t key, int64_t lock_begin, int64_t lock_end,
                int64_t wait_end, int64_t queued) {
    if (!key || busy_.test_and_set(std::memory_order_acquire)) return;
    auto& slot = slots_[key % slots_.size()];
    if (slot.key == key) {
      slot.queued = queued;
      auto& path = slot.sample.frame_path;
      path.Set(FramePath::kPresentSetup, slot.wall, lock_begin);
      path.Set(FramePath::kProducerQueueLock, lock_begin, lock_end);
      path.Set(FramePath::kProducerBackpressure, lock_end, wait_end);
      path.Set(FramePath::kProducerPublish, wait_end, queued);
    }
    busy_.clear(std::memory_order_release);
  }

  Stamp OnWorker(uint32_t key, uint32_t id, int64_t arrived, int64_t handoff,
                 int64_t dispatch = -1) {
    if (!key || busy_.test_and_set(std::memory_order_acquire)) return {};
    auto& slot = slots_[key % slots_.size()];
    Stamp result{};
    if (slot.key == key && slot.sample.id == id) {
      result = slot.sample;
      slot.key = 0;
      result.to_worker = Elapsed(slot.wall, arrived);
      result.recorder_wait = Elapsed(arrived, handoff);
      result.handoff = handoff;
      result.frame_path.Set(FramePath::kQueueResidence, slot.queued, dispatch);
      result.frame_path.Set(FramePath::kWorkerSetup, dispatch, arrived);
    }
    busy_.clear(std::memory_order_release);
    return result;
  }

 private:
  struct Slot { uint32_t key = 0; int64_t wall = -1, queued = -1; Stamp sample{}; };
  inline static std::atomic<uint64_t> owners_{0};
  const uint64_t owner_ = 1 + owners_.fetch_add(1, std::memory_order_relaxed);
  std::array<Slot, 8> slots_{};
  std::atomic_flag busy_ = ATOMIC_FLAG_INIT;
  uint32_t sequence_ = 0;
};
}  // namespace rex::graphics::gta4_native
