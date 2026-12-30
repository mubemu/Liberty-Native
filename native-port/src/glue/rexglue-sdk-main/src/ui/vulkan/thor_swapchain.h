#pragma once
// A transfer-capable surface can still reject the requested image usage
// combination. Retry once with the untouched native configuration. A failed
// vkCreateSwapchainKHR retires oldSwapchain too, so never supply it twice.
namespace rex::ui::vulkan::thor_swapchain {
template<class Create>
VkResult Open(Create create, VkDevice device, VkSwapchainCreateInfoKHR& info,
              VkSwapchainKHR& result, bool& transfer, VkPresentModeKHR native_mode,
              VkImageUsageFlags native_usage) {
  result = VK_NULL_HANDLE;
  VkResult status = create(device, &info, nullptr, &result);
  if (status == VK_SUCCESS) return status;
  result = VK_NULL_HANDLE;
  if (!transfer || (status != VK_ERROR_INITIALIZATION_FAILED &&
                    status != VK_ERROR_FORMAT_NOT_SUPPORTED &&
                    status != VK_ERROR_FEATURE_NOT_PRESENT &&
                    status != VK_ERROR_OUT_OF_DEVICE_MEMORY)) return status;
  transfer = false;
  info.oldSwapchain = VK_NULL_HANDLE;
  info.imageUsage = native_usage;
  info.presentMode = native_mode;
  status = create(device, &info, nullptr, &result);
  if (status != VK_SUCCESS) result = VK_NULL_HANDLE;
  return status;
}
}  // namespace rex::ui::vulkan::thor_swapchain
