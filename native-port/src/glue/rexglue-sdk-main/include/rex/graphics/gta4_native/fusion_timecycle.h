#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

namespace rex::graphics::gta4_native {
struct FusionTimecycle {
  std::array<float, 5> values{};
};
// The Xenos renderer uses the lighting values supplied by the running game.
// Keep the host hook signatures without embedding a title-specific lighting table.
inline bool SampleFusionTimecycle(float, uint32_t, uint32_t, float, FusionTimecycle&) {
  return false;
}

inline const FusionTimecycle* FindFusionModifier(uint32_t) {
  return nullptr;
}
inline void ApplyFusionModifier(FusionTimecycle& values, const FusionTimecycle& modifier,
                                 float weight) {
  if (!std::isfinite(weight) || weight <= 0) return;
  weight = std::min(weight, 1.0f);
  for (size_t i = 0; i < values.values.size(); ++i)
    if (modifier.values[i] >= 0)
      values.values[i] = values.values[i]*(1-weight) + modifier.values[i]*weight;
}
}  // namespace rex::graphics::gta4_native
