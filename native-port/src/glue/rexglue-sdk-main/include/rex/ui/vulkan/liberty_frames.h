#pragma once
#include <cstdint>

// Only the presenter owns the Vulkan backend. The title and the power sampler
// can query a live rate without changing the startup configuration on disk.
#if defined(__ANDROID__)
extern "C" __attribute__((visibility("default"))) uint32_t liberty_frame_limit_v1(uint32_t initial);
extern "C" __attribute__((visibility("default"))) uint32_t liberty_frames_status_v1();
namespace rex::ui::vulkan {
bool PaceLibertyPair();
}
#endif
