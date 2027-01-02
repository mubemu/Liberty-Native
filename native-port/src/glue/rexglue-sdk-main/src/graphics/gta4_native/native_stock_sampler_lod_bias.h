#pragma once

#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>

#include "native_sampler_lod_bias.h"

namespace rex::graphics::gta4_native {

// The reconstruction helper returns exactly +0 when the target does not
// jitter. Scaled signed fetch integers have only one zero representation; a
// certified positive device limit cannot clamp to -0. The original addition
// of +0 and second clamp then cannot change any output bit or FP status.
template <size_t StageCount, typename ReadBias>
inline bool WriteNativeStockSamplerLodBiases(std::array<uint32_t, StageCount>& output,
                                            uint32_t used_mask, bool temporal_jitter,
                                            float device_limit, ReadBias&& read_bias) {
  static_assert(StageCount > 0 && StageCount <= 32);
  // Classify capability bits without raising FP exceptions for anomalous driver data.
  // Positive finite floats are ordered by their IEEE-754 bit representations.
  const uint32_t bits = std::bit_cast<uint32_t>(device_limit);
  if (temporal_jitter || bits - 0x40000000u > 0x7f7fffffu - 0x40000000u) return false;
  used_mask &= UINT32_MAX >> (32 - StageCount);
  for (uint32_t mask = used_mask; mask; mask &= mask - 1) {
    const uint32_t stage = uint32_t(std::countr_zero(mask));
    output[stage] = std::bit_cast<uint32_t>(NativeSamplerLodBias(read_bias(stage), device_limit));
  }
  return true;
}

}  // namespace rex::graphics::gta4_native
