#pragma once

#include <algorithm>
#include <cstdint>
#include <string_view>

namespace gta4::android_graphics {
// Guard the final engine input, including thermal changes and legacy configs.
// Shorter distances can evict collision geometry before the car reaches it.
inline constexpr double kMinimumDistance = 0.75;
inline constexpr double DrawScale(double value) {
  return value >= kMinimumDistance && value <= 1.0 ? value :
         (value < kMinimumDistance ? kMinimumDistance : 1.0);
}
inline constexpr double ThermalScale(double value) {
  return DrawScale(DrawScale(value) * 0.8);
}

// The hint samples CPU work, not display flips. A 30->60 interpolated
// presentation still has one guest-frame budget every 33.3 ms.
struct PowerBudget {
  int64_t period_ns;
  int64_t target_ns;
};
inline constexpr PowerBudget NativePowerBudget(uint32_t cap, double max_ms) {
  const bool at60 = cap == 60;
  const double limit = at60 ? 15.0 : 30.0;
  // Reject NaN and invalid configuration before converting to nanoseconds.
  const double target = max_ms >= 8.0 && max_ms < limit ? max_ms : limit;
  return {at60 ? 16666667 : 33333333, int64_t(target * 1.0e6)};
}

// Keep the game's stock rows and live cosmetic / input choices. Launcher-owned
// quality changes used to appear a second time here, including desktop-only
// plugins, unsupported HDR modes and unbounded caps. Filter before pagination.
inline constexpr bool ShowSetting(std::string_view key) {
  return key == "LR_ASPECT" || key == "LR_DITHER" || key == "LR_MBLUR" ||
         key == "LR_MOTION" || key == "LR_MOUSE_AIM" || key == "LR_TOUCH" ||
         key == "LR_TOUCH_EDIT" || key == "LR_SONY" || key == "LR_SKIPINTRO" ||
         key == "LR_TLAD_GRAIN";
}
}  // namespace gta4::android_graphics
