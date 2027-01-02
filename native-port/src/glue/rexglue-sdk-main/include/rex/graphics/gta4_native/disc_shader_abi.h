#pragma once
#include <cstdint>
namespace rex::graphics::gta4_native {
// A synchronous byte-copy submission before the guest allocates the shader handle.
// No guest pointer is kept by the renderer or serialized into the draw stream.
inline constexpr uint32_t kDiscShaderAbi = 0x4C4E5301;
inline constexpr uint32_t kMaxDiscShaderBytes = 256u * 1024u;
}
