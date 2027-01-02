#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

namespace rex::graphics::gta4_native {

// One command recording, not a cumulative counter. A pool miss is counted per
// lookup, not per failed allocator retry. Inputs rejected before lookup are
// not included. Scratch reuse does not imply any GPU work was skipped.
struct NativeTextureBurst {
  std::array<uint32_t, 5> counts{};  // events 72..76
  std::array<uint32_t, 8> probes{};  // events 104..111
  void Reset() noexcept { counts.fill(0); probes.fill(0); }
  void Hit() noexcept { ++counts[0]; }
  void Miss(bool compatible, size_t available) noexcept {
    ++counts[!compatible ? 3 : available ? 2 : 1];
  }
  void Probe(size_t available, uint32_t comparisons) noexcept {
    probes[2] += comparisons;
    if (available > probes[3]) probes[3] = uint32_t(available);
  }
  template <typename Classify>
  void WrongKey(uint32_t comparisons, Classify classify) noexcept {
    ++probes[comparisons != 0];
    // Deterministic sample, not a claim about every missed texture. Counts
    // start at 1 because Miss was already recorded.
    if (((counts[2] - 1u) & 15u) == 0) ++probes[4 + classify()];
  }
  void ScratchReuse() noexcept { ++counts[4]; }
  bool Large() const noexcept {
    return uint64_t(counts[0]) + counts[1] + counts[2] + counts[3] >= 64;
  }
};

}  // namespace rex::graphics::gta4_native
