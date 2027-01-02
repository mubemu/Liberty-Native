#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <unordered_map>
#include <vulkan/vulkan_core.h>

namespace rex::graphics::gta4_native {

// Recorder-owned cache for immutable physical-device properties. Unlike
// image capabilities, these answers do not depend on usage, tiling create
// flags, extents, the chosen memory type, or image/guest ownership.
// Reset at the same point as the renderer's old format property map.
class NativeResolveCapabilities {
 public:
  // These are the dense core enum values, not a claim that they are all
  // supported. Extension formats keep the exact Vulkan numeric key.
  static constexpr size_t kCoreCount = size_t(VK_FORMAT_ASTC_12x12_SRGB_BLOCK) + 1;

  template<class Query>
  VkFormatProperties Format(VkFormat format, bool fast, Query&& query) {
    const auto i = uint32_t(format);
    if (fast && i < kCoreCount) {
      auto& bits = seen_[i / 64];
      const uint64_t bit = uint64_t{1} << (i % 64);
      if (bits & bit) return core_[i];
      if (auto value = query(format)) {
        core_[i] = *value;
        bits |= bit;
        return *value;
      }
      return {};
    }
    auto found = sparse_.find(format);
    if (found != sparse_.end()) return found->second;
    if (auto value = query(format)) {
      sparse_.emplace(format, *value);
      return *value;
    }
    return {};
  }

  struct DepthStencil {
    VkResolveModeFlags supportedDepthResolveModes = 0;
    VkResolveModeFlags supportedStencilResolveModes = 0;
    VkBool32 independentResolveNone = VK_FALSE;
    VkBool32 independentResolve = VK_FALSE;
  };

  template<class Query>
  DepthStencil Depth(bool fast, Query&& query) {
    if (!fast) return query();
    if (!depth_) depth_ = query();
    return *depth_;
  }

  void Reset() {
    seen_.fill(0);
    sparse_.clear();
    depth_.reset();
  }

 private:
  std::array<VkFormatProperties, kCoreCount> core_{};
  std::array<uint64_t, (kCoreCount + 63) / 64> seen_{};
  std::unordered_map<VkFormat, VkFormatProperties> sparse_;
  std::optional<DepthStencil> depth_;
};

}  // namespace rex::graphics::gta4_native
