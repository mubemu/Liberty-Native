// Capture-only observation of a potential scoped color clear. No Vulkan commands.
#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <limits>
#include <vulkan/vulkan_core.h>

namespace rex::graphics::gta4_native {

inline constexpr int kNativeResolveClearObservationV1Event = 136;
inline constexpr size_t kNativeResolveClearObservationV1Count = 6;
enum class ResolveClearObservationV1 : size_t {
  AcceptedCaptureFrames, RecordedColorClears, PartialColorClears,
  CandidateColorClears, CandidateFullPixels, CandidateRectanglePixels
};

struct ResolveColorClearWitness {
  bool partial = false;
  bool ordinary_color = false;
  bool initialized_exact_owner = false;
  bool separate_unswapped_attachment = false;
  VkFormat format = VK_FORMAT_UNDEFINED;
  VkImageLayout old_layout = VK_IMAGE_LAYOUT_UNDEFINED;
  VkSampleCountFlagBits samples = VK_SAMPLE_COUNT_1_BIT;
  VkExtent2D extent{};
  VkRect2D rect{};
};

constexpr bool IsObservedScopedClearCandidate(const ResolveColorClearWitness& w) {
  if (!w.partial || !w.ordinary_color || !w.initialized_exact_owner ||
      !w.separate_unswapped_attachment || w.old_layout != VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL ||
      w.samples != VK_SAMPLE_COUNT_1_BIT ||
      (w.format != VK_FORMAT_R8G8B8A8_UNORM && w.format != VK_FORMAT_B8G8R8A8_UNORM)) {
    return false;
  }
  const auto x = w.rect.offset.x, y = w.rect.offset.y;
  const auto a = w.rect.extent;
  const auto b = w.extent;
  return x >= 0 && y >= 0 && a.width && a.height && uint32_t(x) < b.width &&
         uint32_t(y) < b.height && a.width <= b.width - uint32_t(x) &&
         a.height <= b.height - uint32_t(y) && (a.width != b.width || a.height != b.height);
}

inline constexpr uint64_t kResolveClearCounterMax = std::numeric_limits<uint32_t>::max();
inline constexpr uint64_t kResolveClearAreaCounterMax = kResolveClearCounterMax * 1024u;
constexpr uint64_t ResolveClearSaturatingAdd(uint64_t a, uint64_t b, uint64_t cap) {
  return a >= cap || b > cap - a ? cap : a + b;
}

struct NativeResolveClearObservationFrame {
  std::array<uint64_t, kNativeResolveClearObservationV1Count> values{};
  void Reset() noexcept { values.fill(0); }
  void RecordColor(const ResolveColorClearWitness& w) noexcept {
    using M = ResolveClearObservationV1;
    ++values[size_t(M::RecordedColorClears)];
    if (!w.partial) return;
    ++values[size_t(M::PartialColorClears)];
    if (!IsObservedScopedClearCandidate(w)) return;
    ++values[size_t(M::CandidateColorClears)];
    auto& full = values[size_t(M::CandidateFullPixels)];
    auto& rect = values[size_t(M::CandidateRectanglePixels)];
    full = ResolveClearSaturatingAdd(full, uint64_t(w.extent.width) * w.extent.height,
                                    kResolveClearAreaCounterMax);
    rect = ResolveClearSaturatingAdd(rect, uint64_t(w.rect.extent.width) * w.rect.extent.height,
                                    kResolveClearAreaCounterMax);
  }
};

// A single latest cumulative sample, independent of the renderer's drop and
// event ring. Both ends try-lock; missing/intermediate samples are unknown.
// Periodically coalescing is safe for cumulative observations, not per-frame events.
class NativeResolveClearObservationMailbox {
 public:
  using Values = std::array<uint32_t, kNativeResolveClearObservationV1Count>;
  void Publish(int64_t time_us, const Values& values) noexcept {
    std::unique_lock lock(mutex_, std::try_to_lock);
    if (!lock) return;
    time_us_ = time_us;
    values_ = values;
    available_.store(true, std::memory_order_release);
  }
  int AppendAfterLegacy(int64_t* out, int capacity, int prior) noexcept {
    constexpr int n = int(kNativeResolveClearObservationV1Count);
    // More than n free slots, *not* at least n. Preserve both existing
    // transport rows and the consumer's exact n < capacity stop decision.
    if (!out || prior < 0 || capacity <= prior || capacity - prior <= n ||
        !available_.load(std::memory_order_acquire)) return prior;
    std::unique_lock lock(mutex_, std::try_to_lock);
    if (!lock || !available_.load(std::memory_order_relaxed)) return prior;
    for (int i = 0; i < n; ++i) {
      auto* row = out + 1 + 3 * (prior + i);
      row[0] = time_us_;
      row[1] = kNativeResolveClearObservationV1Event + i;
      row[2] = values_[size_t(i)];
    }
    available_.store(false, std::memory_order_release);
    return prior + n;
  }
 private:
  std::mutex mutex_;
  std::atomic<bool> available_{false};
  int64_t time_us_{};
  Values values_{};
};

// Same serialized recorder handoff as the existing resolve monitor. Nothing
// mutates these process totals on individual clears. Publication is sparse and
// independent of the frame and other probe packet ABIs.
class NativeResolveClearObservationTotals {
 public:
  template <typename Publish>
  void CommitAccepted(const NativeResolveClearObservationFrame& frame, int64_t time_us,
                      Publish&& publish) noexcept {
    static_assert(size_t(ResolveClearObservationV1::CandidateRectanglePixels) + 1 ==
                      kNativeResolveClearObservationV1Count);
    const uint64_t n = totals_[0].fetch_add(1, std::memory_order_relaxed) + 1;
    for (size_t i = 1; i < totals_.size(); ++i) {
      if (!frame.values[i]) continue;
      const auto cap = i >= 4 ? kResolveClearAreaCounterMax : kResolveClearCounterMax;
      const auto before = totals_[i].load(std::memory_order_relaxed);
      totals_[i].store(ResolveClearSaturatingAdd(before, frame.values[i], cap),
                       std::memory_order_relaxed);
    }
    if (n != 1 && n % 120) return;
    std::array<uint32_t, kNativeResolveClearObservationV1Count> output{};
    output[0] = uint32_t(n < kResolveClearCounterMax ? n : kResolveClearCounterMax);
    for (size_t i = 1; i < output.size(); ++i) {
      const auto total = totals_[i].load(std::memory_order_relaxed);
      output[i] = uint32_t(i >= 4 ? total / 1024u : total);
    }
    publish(time_us, kNativeResolveClearObservationV1Event, output);
  }

 private:
  std::array<std::atomic<uint64_t>, kNativeResolveClearObservationV1Count> totals_{};
};

}  // namespace rex::graphics::gta4_native
