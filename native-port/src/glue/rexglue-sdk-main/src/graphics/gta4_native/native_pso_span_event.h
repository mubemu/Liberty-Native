#pragma once

#include <cstdint>
#include <limits>

namespace rex::graphics::gta4_native {

// Keep event packet shape and legacy event/cache IDs. These values are paired
// with FiveMinuteLog.PIPELINE_SPAN_BASE_EVENT and PIPELINE_SPANS.
enum class NativePipelineSpanEvent : int {
  kDirectNew = 19,
  kInlineClaim = 20,
  kQueueTake = 21,
  kFallbackCreate = 22,
  kWorkerCompileReport = 23,
};

inline int64_t NativePipelineSpanMicroseconds(uint64_t ticks, uint64_t frequency) {
  if (!frequency) return 0;
  const double us = double(ticks) * 1000000.0 / double(frequency);
  const int64_t limit = std::numeric_limits<int64_t>::max();
  return us >= double(limit) ? limit : int64_t(us);
}

}  // namespace rex::graphics::gta4_native
