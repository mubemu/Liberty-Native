#pragma once

#include <algorithm>
#include <cstdint>
#include <utility>

namespace rex::graphics::gta4_native {

// At unit scale integer-to-float conversion and division by the identical
// representable operand are exact in every FP rounding mode. Keep the old
// expression for dimensions outside that exact range and for scaled axes.
inline float NativeRasterAxisScale(uint32_t logical, uint32_t physical) {
  if (!logical || (logical == physical && logical <= (1u << 24))) return 1.0f;
  return float(physical) / float(logical);
}

// Like the original scissor clamp, logical extents must fit int32_t. For a clamped
// nonnegative endpoint, the original floor / ceil computations reduce to
// these same 64-bit integer quotients. Test the scale once for the pair.
inline std::pair<int32_t, int32_t> ClipNativeRasterAxis(int32_t requested_begin,
                                                       int32_t requested_end,
                                                       uint32_t logical,
                                                       uint32_t physical) {
  const int32_t begin = std::clamp(requested_begin, int32_t(0), int32_t(logical));
  const int32_t end = std::clamp(requested_end, begin, int32_t(logical));
  if (!logical || physical == logical) return {begin, end};
  const uint64_t divisor = logical;
  return {begin ? int32_t(uint64_t(uint32_t(begin)) * physical / divisor) : 0,
          end ? int32_t((uint64_t(uint32_t(end)) * physical + divisor - 1) / divisor) : 0};
}

}  // namespace rex::graphics::gta4_native
