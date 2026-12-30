// Monotonic source age used to seed or discard LSFG motion history.
#pragma once
#include <cstdint>
#include <time.h>

namespace rex::ui::vulkan {
struct ThorPresentMeter {
  static int64_t Us() {
    timespec t{};
    return clock_gettime(CLOCK_MONOTONIC, &t) ? 0 :
        (int64_t(t.tv_sec) * 1000000 + t.tv_nsec / 1000);
  }
};
}  // namespace rex::ui::vulkan
