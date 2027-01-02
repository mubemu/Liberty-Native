#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <utility>

namespace rex::graphics::gta4_native {

// A shortlist, never a pipeline cache. Collected on the assembly worker, then
// handed to the recorder at its normal idle fence. No pointers to commands,
// guest state, Vulkan objects or transient memory survive the handoff.
class NativePipelineLead {
 public:
  static constexpr size_t kWindow = 12;
  static constexpr size_t kMinimumIndex = 96;
  static constexpr size_t kSets = 4096;
  struct Batch {
    std::array<uint32_t, kWindow> indices{};
    size_t count = 0;
  };

  static constexpr bool Enabled(bool pipelined, bool direct, bool ahead, bool warm,
                                bool bypass, bool requested) {
    return pipelined && direct && ahead && warm && !bypass && requested;
  }

  // The tag indicates *novelty* only. Missing dimensions or collisions may
  // suppress useful work or cause a redundant lookup, never select a PSO.
  // Use values already hot on the assembler; no render-owned memo reads.
  static constexpr uint64_t Hint(uint64_t fixed, uint64_t vs, uint64_t ps,
                                 uint64_t declaration, uint32_t stride, uint32_t kind,
                                 uint32_t primitive, uint32_t color, uint32_t depth) {
    uint64_t tag = fixed ^ (vs * 0xc2b2ae3d27d4eb4full) ^ (ps * 0x165667b19e3779f9ull);
    tag ^= (declaration + 0x9e3779b97f4a7c15ull) * 0x85ebca77c2b2ae63ull;
    tag ^= (uint64_t(stride) << 32) ^ (uint64_t(primitive) << 8) ^ kind;
    tag ^= (uint64_t(color) << 32 | depth) * 0x27d4eb2f165667c5ull;
    tag = (tag ^ (tag >> 32)) * 0x9e3779b97f4a7c15ull;
    return (tag ^ (tag >> 29)) | (uint64_t(1) << 63);
  }

  bool Eligible(size_t index) const {
    return index >= kMinimumIndex && index <= UINT32_MAX && batch_.count < kWindow;
  }
  void Observe(size_t index, uint64_t tag) {
    if (!Eligible(index) || !tag) return;
    auto& set = recent_[tag & (kSets - 1)];
    if (set[0] == tag || set[1] == tag) return;
    set[1] = set[0];
    set[0] = tag;
    batch_.indices[batch_.count++] = static_cast<uint32_t>(index);
  }
  Batch Take() { return std::exchange(batch_, Batch{}); }
  void Reset() {
    batch_ = {};
    recent_.fill({});
  }

  // Do not place a lead behind other work. Use at most one offer per
  // available compiler worker; the ordinary replay and demand lanes win.
  static constexpr size_t Offers(size_t workers, size_t outstanding) {
    const size_t capped = workers > 2 ? 2 : workers;
    return outstanding < capped ? capped - outstanding : 0;
  }

 private:
  std::array<std::array<uint64_t, 2>, kSets> recent_{};
  Batch batch_{};
};

struct NativePipelineLeadMetrics {
  // 96..103: compiler-lifetime snapshots. Take includes inline and in-flight;
  // it is a subset of the existing wait duration, never an additional cost.
  enum Counter : size_t { kChecks, kAdmitted, kPublishedAhead, kBoundReady,
                          kInline, kWorkerTake, kTakeUs, kTrackingDrop, kCount };
  std::array<uint32_t, kCount> values{};
  uint32_t last_reported = 0;
  void Add(Counter counter, uint32_t delta = 1) {
    auto& old = values[counter];
    old = delta > UINT32_MAX - old ? UINT32_MAX : old + delta;
  }
  bool Due(uint32_t frame) const {
    return !(frame & 127u) || values[kAdmitted] != last_reported;
  }
};

}  // namespace rex::graphics::gta4_native
