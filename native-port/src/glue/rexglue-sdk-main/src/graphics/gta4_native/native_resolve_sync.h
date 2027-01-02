#pragma once

#include <vulkan/vulkan_core.h>

namespace rex::graphics::gta4_native {

// Vulkan's Render Pass Multisample Resolve Operations specifies these scopes
// for all fixed-function attachment resolves, including depth/stencil formats:
// https://docs.vulkan.org/spec/latest/chapters/renderpass.html#renderpass-resolve-operations
inline constexpr VkPipelineStageFlags kNativeAttachmentResolveStage =
    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
inline constexpr VkAccessFlags kNativeAttachmentResolveRead = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
inline constexpr VkAccessFlags kNativeAttachmentResolveWrite = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;

// The producer's ordinary depth/stencil accesses and retained STORE operation
// also participate in its outgoing barrier. They do not replace resolve access.
inline constexpr VkPipelineStageFlags kNativeDepthStencilResolveStages =
    VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT |
    kNativeAttachmentResolveStage;
inline constexpr VkAccessFlags kNativeStoredDepthStencilResolveSourceAccess =
    VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT |
    kNativeAttachmentResolveRead;

struct NativeTransferResolveBarrierPlan {
  VkPipelineStageFlags source_stages;
  uint32_t first_barrier;
  uint32_t barrier_count;
  bool eligible;
};

// The established transfer-source layout permits reads only. The transition
// into it already made prior writes visible to subsequent transfer reads on
// this queue. An identical read-to-read barrier between the same subresource's
// transfers is redundant. Never remove the independent destination barrier.
constexpr NativeTransferResolveBarrierPlan PlanNativeColorTransferResolveBarriers(
    const VkImageMemoryBarrier& source, const VkImageMemoryBarrier& destination,
    VkPipelineStageFlags source_stages, VkPipelineStageFlags destination_stages,
    VkDeviceMemory source_memory, VkDeviceMemory destination_memory,
    bool examine, bool enabled) {
  const auto& range = source.subresourceRange;
  const bool eligible = examine &&
      source.sType == VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER &&
      destination.sType == VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER &&
      destination.newLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL &&
      destination.dstAccessMask == VK_ACCESS_TRANSFER_WRITE_BIT &&
      source.pNext == nullptr && destination.pNext == nullptr &&
      source.image && destination.image && source.image != destination.image &&
      source_memory && destination_memory && source_memory != destination_memory &&
      source_stages == VK_PIPELINE_STAGE_TRANSFER_BIT &&
      source.srcAccessMask == VK_ACCESS_TRANSFER_READ_BIT &&
      source.dstAccessMask == VK_ACCESS_TRANSFER_READ_BIT &&
      source.oldLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL &&
      source.newLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL &&
      source.srcQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED &&
      source.dstQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED &&
      destination.srcQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED &&
      destination.dstQueueFamilyIndex == VK_QUEUE_FAMILY_IGNORED &&
      range.aspectMask == VK_IMAGE_ASPECT_COLOR_BIT &&
      range.baseMipLevel == 0 && range.levelCount == 1 &&
      range.baseArrayLayer == 0 && range.layerCount == 1 &&
      destination.subresourceRange.aspectMask == VK_IMAGE_ASPECT_COLOR_BIT;
  const bool elide = eligible && enabled;
  // Retain the original stage mask including transfer regardless of
  // eligibility. Only a no-op source memory barrier leaf can disappear.
  return {source_stages | destination_stages, elide ? 1u : 0u, elide ? 1u : 2u, eligible};
}

}  // namespace rex::graphics::gta4_native
