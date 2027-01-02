#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <vulkan/vulkan.h>

namespace rex::graphics::gta4_native {

// Device-scoped positive/definite-negative cache for the legacy Vulkan query.
// The cache does not own or reuse images, memory, or Vulkan image views.
// One renderer owns it; its existing recorder/assembly handoff serializes use.
class NativeTextureCapabilityCache {
 public:
  void Reset() noexcept {
    device_ = VK_NULL_HANDLE;
    for (auto& set : sets_) {
      set.entries[0].valid = set.entries[1].valid = false;
      set.replace = 0;
    }
  }

  template <typename Query>
  bool Supports(VkPhysicalDevice device, const VkImageCreateInfo& image, const Query& query) {
    if (!device || image.pNext) return false;
    if (device_ != device) {
      Reset();
      device_ = device;
    }
    // Every legacy query input participates. Extent is deliberately omitted
    // here because it is not a query input; all returned limits are checked
    // below against *this* image (not any previous extent).
    const Key key{uint32_t(image.format), uint32_t(image.imageType), uint32_t(image.tiling),
                  image.usage, image.flags};
    Set& set = sets_[Bucket(key)];
    for (const Entry& entry : set.entries) {
      if (entry.valid && entry.key == key) {
        return entry.supported && WithinLimits(entry.properties, image);
      }
    }
    VkImageFormatProperties properties{};
    const VkResult result = query(device, image.format, image.imageType, image.tiling,
                                  image.usage, image.flags, &properties);
    if (result == VK_SUCCESS || result == VK_ERROR_FORMAT_NOT_SUPPORTED) {
      set.entries[set.replace] = {key, properties, true, result == VK_SUCCESS};
      set.replace ^= 1;
    }
    // Out-of-memory or other unexpected errors are never sticky.
    return result == VK_SUCCESS && WithinLimits(properties, image);
  }

 private:
  using Key = std::array<uint32_t, 5>;
  struct Entry {
    Key key{};
    VkImageFormatProperties properties{};
    bool valid = false;
    bool supported = false;
  };
  // Two-way FIFO prevents common paired format tuples from displacing one
  // another; sharing a bucket never counts as a hit.
  struct Set {
    std::array<Entry, 2> entries{};
    uint8_t replace = 0;
  };
  static constexpr size_t kSets = 32;
  static size_t Bucket(const Key& key) noexcept {
    uint32_t hash = 2166136261u;
    for (uint32_t word : key) hash = (hash ^ word) * 16777619u;
    hash = (hash ^ (hash >> 16)) * 0x7feb352du;
    hash = (hash ^ (hash >> 15)) * 0x846ca68bu;
    return (hash ^ (hash >> 16)) & (kSets - 1);
  }
  // Match ui::vulkan::util::IsImageCreateInfoSupported's limits exactly.
  static bool WithinLimits(const VkImageFormatProperties& properties,
                           const VkImageCreateInfo& image) noexcept {
    return image.extent.width && image.extent.height && image.extent.depth &&
           image.extent.width <= properties.maxExtent.width &&
           image.extent.height <= properties.maxExtent.height &&
           image.extent.depth <= properties.maxExtent.depth && image.mipLevels &&
           image.mipLevels <= properties.maxMipLevels && image.arrayLayers &&
           image.arrayLayers <= properties.maxArrayLayers &&
           (properties.sampleCounts & image.samples) != 0;
  }
  VkPhysicalDevice device_ = VK_NULL_HANDLE;
  std::array<Set, kSets> sets_{};
};

enum class NativeTextureAllocationStep { kCreate, kMemoryType, kAllocate };
struct NativeTextureDedicatedAllocation {
  VkImage image = VK_NULL_HANDLE;
  VkDeviceMemory memory = VK_NULL_HANDLE;
  uint32_t memory_type = UINT32_MAX;
  VkDeviceSize bytes = 0;
};

// This private renderer path accepts only the same plain image creation info
// already approved by Supports(). The shared runtime helper would query it
// again here. This follows the existing ReXGlue/Xenia helper (see LICENSE):
// query actual requirements, choose the original memory type, allocate one memory object,
// and bind at offset zero. No suballocation or handle aliasing.
template <typename DeviceFunctions, typename ChooseMemoryType, typename ReportFailure>
bool AllocateApprovedNativeTexture(const DeviceFunctions& fn, VkDevice device,
                                   const VkImageCreateInfo& create_info, bool dedicated_chain,
                                   const ChooseMemoryType& choose_type,
                                   const ReportFailure& report_failure,
                                   NativeTextureDedicatedAllocation& allocation) {
  VkImage image;
  if (const VkResult result = fn.vkCreateImage(device, &create_info, nullptr, &image);
      result != VK_SUCCESS) {
    report_failure(NativeTextureAllocationStep::kCreate, int32_t(result), 0);
    return false;
  }
  VkMemoryRequirements requirements;
  fn.vkGetImageMemoryRequirements(device, image, &requirements);
  const uint32_t memory_type = choose_type(requirements.memoryTypeBits);
  if (memory_type == UINT32_MAX) {
    report_failure(NativeTextureAllocationStep::kMemoryType, int32_t(requirements.memoryTypeBits),
                   requirements.size);
    fn.vkDestroyImage(device, image, nullptr);
    return false;
  }
  VkMemoryDedicatedAllocateInfo dedicated{};
  dedicated.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO;
  dedicated.image = image;
  VkMemoryAllocateInfo info{};
  info.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
  info.pNext = dedicated_chain ? &dedicated : nullptr;
  info.allocationSize = requirements.size;
  info.memoryTypeIndex = memory_type;
  VkDeviceMemory memory;
  if (const VkResult result = fn.vkAllocateMemory(device, &info, nullptr, &memory);
      result != VK_SUCCESS) {
    report_failure(NativeTextureAllocationStep::kAllocate, int32_t(result), requirements.size);
    fn.vkDestroyImage(device, image, nullptr);
    return false;
  }
  if (fn.vkBindImageMemory(device, image, memory, 0) != VK_SUCCESS) {
    fn.vkDestroyImage(device, image, nullptr);
    fn.vkFreeMemory(device, memory, nullptr);
    return false;
  }
  allocation = {image, memory, memory_type, requirements.size};
  return true;
}

}  // namespace rex::graphics::gta4_native
