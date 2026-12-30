#pragma once
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <limits>

namespace gta4::half_range {
// Only the native fixed 0.50 view opts in. An adaptive view can pass through
// the same number without acquiring the streaming policy.
inline std::atomic<bool> fixed_half{false};
inline constexpr bool Selected(bool native, bool dynamic, double configured) noexcept {
  return native && !dynamic && configured == 0.5;
}
// At half distance, allow at most the gap to the 75% comparison range.
// Bound the change even for very large LOD models. Never lower a stock value.
inline constexpr float kMaxLead = 75.0f;
inline bool Enabled(bool half, bool modern, bool enabled, uint32_t pending,
                    uint32_t limit) noexcept {
  return half && modern && enabled && pending < limit;
}
inline float Retain(float scale, float radius, bool enabled) noexcept {
  if (!enabled || !std::isfinite(scale) || !std::isfinite(radius) ||
      scale <= 0.0f || radius <= 0.0f) return scale;
  const float span = scale * radius;
  if (!std::isfinite(span) || span <= 0.0f) return scale;
  const float extra = std::min(span * 0.5f, kMaxLead);
  const float result = scale + extra / radius;
  return std::isfinite(result) && result >= scale && result <= 1.5f * scale &&
         std::isfinite(radius * result) ? result : scale;
}
inline float Preload(float margin, double visible, double cap, bool enabled) noexcept {
  if (!enabled || !std::isfinite(margin) || margin < 0.0f || !std::isfinite(visible) ||
      visible <= 0.0 || !std::isfinite(cap) || cap <= margin || margin >= 500.0f)
    return margin;
  const double allowance = std::min(visible * 0.5, double(kMaxLead));
  return static_cast<float>(std::min({double(margin) + allowance, cap, 500.0}));
}
// Two eviction-distance operands only. No edits to entity fields or flags.
float RetentionScale(float published, float radius) noexcept;
}  // namespace gta4::half_range
