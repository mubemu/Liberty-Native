// SPDX-License-Identifier: MIT
// Derived from the Lollipop Native turnipz360::Stream recording helper.
// Liberty's GTA IV path frequently supplies a non-zero firstIndex and uses
// both native buffers and suballocations from a per-frame upload arena.
#pragma once

#include <cstdint>
#include <limits>

namespace rex::graphics::gta4_native {

struct LibertyIndexedDraw {
  bool bind;
  uint32_t first;
};

template <typename CommandBuffer, typename Buffer>
class LibertyIndexStream {
 public:
  void Reset() { buffer_ = {}; }

  // Only rebase within a single live VkBuffer and command recording. The
  // shader sees the same vertex values, signed baseVertex and restart tokens.
  // offset + originalFirst * width == base_ + returnedFirst * width.
  LibertyIndexedDraw Plan(CommandBuffer cmd, Buffer buffer, uint64_t offset,
                          uint32_t width, uint32_t first, uint32_t count,
                          bool enabled = true) {
    constexpr uint32_t limit = std::numeric_limits<uint32_t>::max();
    constexpr uint64_t byte_limit = std::numeric_limits<uint64_t>::max();
    if (!enabled || !cmd || !buffer || !count || (width != 2 && width != 4) ||
        (offset & (width - 1)) || first > limit - count ||
        (uint64_t(first) + count) * width > byte_limit - offset) {
      Reset();
      return {true, first};
    }
    if (cmd == command_ && buffer == buffer_ && width == width_ && offset >= base_) {
      const uint64_t shift = (offset - base_) >> (width == 2 ? 1 : 2);
      if (shift <= limit - first - count)
        return {false, uint32_t(shift) + first};
    }
    command_ = cmd;
    buffer_ = buffer;
    base_ = offset;
    width_ = width;
    return {true, first};
  }

 private:
  CommandBuffer command_{};
  Buffer buffer_{};
  uint64_t base_ = 0;
  uint32_t width_ = 0;
};

}  // namespace rex::graphics::gta4_native
