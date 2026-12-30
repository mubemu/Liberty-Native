// SPDX-License-Identifier: MIT
#pragma once
// Include after the application's Vulkan headers. No dispatch table or global
// state. Each recording owns one Stream, reset before appending new commands.
#include <cstdint>
#include <limits>

namespace turnipz360 {
constexpr uint32_t kIndex = 1, kDescriptors = 2, kAll = 3;
constexpr uint32_t kAdreno740 = 0x43050a01u;
constexpr uint32_t kDriver050 = 109457507u;
constexpr bool Matches(bool verified_loader, uint32_t vendor, uint32_t device,
                       uint32_t driver_id, uint32_t driver_version) {
  return verified_loader && vendor == 0x5143 && device == kAdreno740 &&
         driver_id == 18 && driver_version == kDriver050;
}

struct Counts {
  uint64_t indexed = 0, same = 0, shifted = 0, binds = 0, elided = 0;
};
struct IndexPlan {
  bool bind = true;
  uint32_t first = 0;
};

class Stream {
 public:
  void Configure(uint32_t features) {
    features_ = features & kAll;
    Invalidate();
  }
  uint32_t features() const { return features_; }
  void Invalidate() {
    InvalidateIndex();
    ForgetSets();
  }
  void InvalidateIndex() { buffer_ = VK_NULL_HANDLE; }
  void ForgetSets() {
    layout_ = VK_NULL_HANDLE;
    known_ = 0;
  }
  Counts TakeCounts() {
    Counts result = counts_;
    counts_ = {};
    return result;
  }

  // The input is exactly one BindIndexBuffer followed by one DrawIndexed with
  // firstIndex zero. Preserve the original byte range using the previous bind
  // only when both ends are representable. No widening to a synthetic offset.
  IndexPlan Indexed(VkBuffer buffer, VkDeviceSize offset, VkIndexType type,
                    uint32_t count) {
    if (!(features_ & kIndex)) return {};
    ++counts_.indexed;
    const uint32_t shift = type == VK_INDEX_TYPE_UINT16 ? 1u : 2u;
    if (!buffer || !count || (type != VK_INDEX_TYPE_UINT16 &&
        type != VK_INDEX_TYPE_UINT32) || (offset & ((1u << shift) - 1))) {
      InvalidateIndex();
      return {};
    }
    if (buffer == buffer_ && type == type_ && offset >= base_) {
      const auto first = (offset - base_) >> shift;
      if (first <= std::numeric_limits<uint32_t>::max() - count) {
        if (first) ++counts_.shifted;
        else ++counts_.same;
        return {false, uint32_t(first)};
      }
    }
    buffer_ = buffer;
    base_ = offset;
    type_ = type;
    return {};
  }

  // Only static graphics sets that are immutable throughout command recording.
  // Preserve the full requested range when any slot changes. A layout change,
  // an unsupported write or a dynamic offset discards the whole observation.
  bool Bind(VkPipelineBindPoint bind_point, VkPipelineLayout layout,
            uint32_t first, uint32_t count, const VkDescriptorSet* sets,
            uint32_t dynamic_offsets) {
    if (!(features_ & kDescriptors) || bind_point != VK_PIPELINE_BIND_POINT_GRAPHICS)
      return true;
    ++counts_.binds;
    constexpr uint32_t slots = 4;
    if (!layout || !sets || !count || dynamic_offsets || first >= slots ||
        count > slots - first) {
      ForgetSets();
      return true;
    }
    if (layout != layout_) {
      layout_ = layout;
      known_ = 0;
    }
    const uint32_t mask = ((1u << count) - 1) << first;
    bool same = (known_ & mask) == mask;
    for (uint32_t i = 0; i < count; ++i) {
      if (!sets[i]) {
        ForgetSets();
        return true;
      }
      if (sets_[first+i] != sets[i]) {
        same = false;
        sets_[first+i] = sets[i];
      }
    }
    known_ |= mask;
    if (same) ++counts_.elided;
    return !same;
  }

 private:
  uint32_t features_ = 0, known_ = 0;
  VkPipelineLayout layout_ = VK_NULL_HANDLE;
  VkDescriptorSet sets_[4]{};
  VkBuffer buffer_ = VK_NULL_HANDLE;
  VkDeviceSize base_ = 0;
  VkIndexType type_ = VK_INDEX_TYPE_UINT16;
  Counts counts_{};
};
}  // namespace turnipz360
