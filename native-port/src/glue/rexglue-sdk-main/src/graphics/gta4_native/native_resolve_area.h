#pragma once
#include <cstdint>
#include <vulkan/vulkan_core.h>

namespace rex::graphics::gta4_native {

// Only RecordResolveConversion's one scissored draw is eligible. No reduction
// of viewport or scissor, no discard of prior pixel data, no change of layout,
// no extra GPU commands and no assumption about the driver's tile mode.
struct NativeResolveArea {
  VkRect2D rect;
  uint64_t excluded_pixels;
};
constexpr NativeResolveArea PlanNativeResolveArea(
    VkExtent2D mip, VkRect2D scissor, const VkRenderingAttachmentInfo& color, bool allow) {
  NativeResolveArea full{{{}, mip}, 0};
  const auto inside = [](int32_t origin, uint32_t extent, uint32_t limit) {
    return origin >= 0 && extent && uint32_t(origin) < limit &&
           extent <= limit - uint32_t(origin);
  };
  if (!allow || color.sType != VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO || color.pNext ||
      !color.imageView || color.imageLayout != VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL ||
      color.resolveMode != VK_RESOLVE_MODE_NONE || color.resolveImageView ||
      color.loadOp != VK_ATTACHMENT_LOAD_OP_LOAD || color.storeOp != VK_ATTACHMENT_STORE_OP_STORE ||
      !inside(scissor.offset.x, scissor.extent.width, mip.width) ||
      !inside(scissor.offset.y, scissor.extent.height, mip.height))
    return full;
  return {scissor, uint64_t(mip.width)*mip.height -
                   uint64_t(scissor.extent.width)*scissor.extent.height};
}
}  // namespace rex::graphics::gta4_native
