#pragma once

#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <span>

namespace rex::graphics::gta4_native::od {

inline constexpr size_t kGpuPhaseMarkCapacity = 64;
enum class GpuPhaseGroup : uint8_t { kWorld, kLighting, kPostFx, kCount };
inline constexpr size_t kGpuPhaseCount = size_t(GpuPhaseGroup::kCount);
static_assert(kGpuPhaseCount == 3, "The Overdrive packet has exactly three phase fields");

// Maps the real top-level guest hooks, not individual local light markers.
// Kept generic to leave the timer and its minimal platform tests independent
// from other portions of the title command ABI.
template <typename TitleRenderPhase>
constexpr GpuPhaseGroup GroupForGpuPhase(TitleRenderPhase phase) {
  switch (phase) {
    case TitleRenderPhase::kSceneToGBuffer: return GpuPhaseGroup::kWorld;
    case TitleRenderPhase::kLightsToScreen: return GpuPhaseGroup::kLighting;
    case TitleRenderPhase::kCompositePostFx: return GpuPhaseGroup::kPostFx;
    default: return GpuPhaseGroup::kCount;
  }
}

struct GpuPhaseMark {
  GpuPhaseGroup group;
  bool opening;
  uint32_t object;
};

struct GpuPhaseSample {
  int64_t frame_us = -1;
  std::array<int64_t, kGpuPhaseCount> phase_us{-1, -1, -1};
};

inline int64_t GpuTicksToUs(uint64_t ticks, double period_ns) {
  const double rounded = double(ticks) * period_ns / 1000.0 + 0.5;
  if (!(rounded >= 0 && rounded < double(std::numeric_limits<int64_t>::max()))) {
    return -1;
  }
  return int64_t(rounded);
}

// Vulkan results are interleaved timestamp/availability, with the frame
// envelope first. No value is trusted without its availability flag. Work in
// frame-relative ticks to constrain each phase to its own submitted buffer.
inline GpuPhaseSample DecodeGpuPhaseSample(std::span<const uint64_t> results,
                                           std::span<const GpuPhaseMark> marks,
                                           unsigned timestamp_bits, double period_ns,
                                           bool overflow) {
  GpuPhaseSample sample;
  if (!timestamp_bits || timestamp_bits > 64 || !std::isfinite(period_ns) || period_ns <= 0 ||
      results.size() < 4 || !results[1] || !results[3]) {
    return sample;
  }
  const uint64_t mask = UINT64_MAX >> (64 - timestamp_bits);
  const uint64_t frame_ticks = (results[2] - results[0]) & mask;
  if (!frame_ticks) {
    return sample;
  }
  sample.frame_us = GpuTicksToUs(frame_ticks, period_ns);
  if (overflow || marks.empty() || marks.size() > kGpuPhaseMarkCapacity ||
      marks.size() > (results.size() - 4) / 2 || sample.frame_us < 0) {
    return sample;
  }

  struct Scope {
    std::array<uint32_t, kGpuPhaseMarkCapacity> objects;
    size_t depth = 0;
    uint64_t opened = 0, last_tick = 0, total = 0;
    bool invalid = false, closed = false;
  };
  std::array<Scope, kGpuPhaseCount> scopes{};
  for (size_t i = 0; i < marks.size(); ++i) {
    const GpuPhaseMark& mark = marks[i];
    const size_t group = size_t(mark.group);
    if (group >= scopes.size()) {
      return sample;
    }
    Scope& scope = scopes[group];
    if (scope.invalid) {
      continue;
    }
    if (!results[5 + 2 * i]) {
      scope.invalid = true;
      continue;
    }
    const uint64_t tick = (results[4 + 2 * i] - results[0]) & mask;
    if (tick > frame_ticks || tick < scope.last_tick) {
      scope.invalid = true;
      continue;
    }
    scope.last_tick = tick;
    if (mark.opening) {
      if (!scope.depth) {
        scope.opened = tick;
      }
      scope.objects[scope.depth++] = mark.object;
    } else if (!scope.depth || scope.objects[scope.depth - 1] != mark.object) {
      scope.invalid = true;
    } else if (!--scope.depth) {
      // Count only outermost intervals within this phase. Different phases
      // can overlap, and must not be added up as a frame budget.
      scope.total += tick - scope.opened;
      scope.closed = true;
    }
  }
  for (size_t i = 0; i < scopes.size(); ++i) {
    const Scope& scope = scopes[i];
    if (!scope.invalid && !scope.depth && scope.closed) {
      sample.phase_us[i] = GpuTicksToUs(scope.total, period_ns);
    }
  }
  return sample;
}

}  // namespace rex::graphics::gta4_native::od
