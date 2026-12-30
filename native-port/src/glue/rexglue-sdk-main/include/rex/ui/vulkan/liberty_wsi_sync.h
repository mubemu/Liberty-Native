// Adapted for Liberty Native from Lollipop Native, thor_wsi_sync.h.
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <vector>

// This header uses the renderer's existing Vulkan declarations.
namespace rex::ui::vulkan {

// A paint fence proves consumption of the *acquire* semaphore only. Presentation
// can still be waiting on the signal. Tie the latter to the acquired image and
// consume the new acquisition in the very submit that signals its semaphore.
// A single paint owner serializes both acquisition and swapchain replacement.
template <size_t Slots>
class LibertyWsiSync {
 public:
  static_assert(Slots > 0);
  LibertyWsiSync() = default;
  LibertyWsiSync(const LibertyWsiSync&) = delete;
  LibertyWsiSync& operator=(const LibertyWsiSync&) = delete;

  template <typename Device>
  bool Create(const Device* owner, size_t images) {
    if (!images || !ready_.empty() || idle_) return false;
    const auto device = owner->device();
    const auto& dfn = owner->functions();
    idle_ = reinterpret_cast<PFN_vkQueueWaitIdle>(
        owner->vulkan_instance()->functions().vkGetDeviceProcAddr(device, "vkQueueWaitIdle"));
    if (!idle_) return false;
    ready_.resize(images, VK_NULL_HANDLE);
    VkSemaphoreCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
    auto create = [&](VkSemaphore& dst) {
      VkSemaphore s = VK_NULL_HANDLE;
      if (dfn.vkCreateSemaphore(device, &ci, nullptr, &s) != VK_SUCCESS) return false;
      dst = s;
      return true;
    };
    for (auto& s : acquire_) if (!create(s)) { Destroy(owner); return false; }
    for (auto& s : ready_) if (!create(s)) { Destroy(owner); return false; }
    return true;
  }

  // Obtain only after retiring the paint fence for this slot.
  VkSemaphore Acquire(size_t slot) const {
    return !closing_ && !unconsumed_ && slot < Slots ? acquire_[slot] : VK_NULL_HANDLE;
  }

  // Call for both SUCCESS and SUBOPTIMAL. The real image count can exceed
  // minImageCount, and reacquisition order is independent of paint serial.
  VkSemaphore Acquired(VkSemaphore acquire, uint32_t index) {
    if (closing_ || !acquire || unconsumed_) return VK_NULL_HANDLE;
    used_ = true;
    unconsumed_ = acquire;
    return index < ready_.size() ? ready_[index] : VK_NULL_HANDLE;
  }

  // The render pass's external dependency has this same first-access stage.
  VkSubmitInfo Draw(const VkSemaphore& signal, uint32_t count, const VkCommandBuffer* commands) const {
    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.waitSemaphoreCount = 1;
    si.pWaitSemaphores = &unconsumed_;
    si.pWaitDstStageMask = &kColor;
    si.commandBufferCount = count;
    si.pCommandBuffers = commands;
    si.signalSemaphoreCount = 1;
    si.pSignalSemaphores = &signal;
    return si;
  }

  void Submitted() { unconsumed_ = VK_NULL_HANDLE; }

  // No calls to this path while cycling images. Quiesce each participating
  // queue only on recreation or shutdown, and never hold two queue locks.
  // A failed paint submit leaves an acquisition to consume, but no image
  // signal to present. Never pass its signaled acquire into a new generation.
  template <typename Device>
  VkResult Retire(const Device* owner, uint32_t present_family) {
    if (!idle_) return VK_SUCCESS;
    if (!closing_) family_ = present_family;
    closing_ = true;
    VkResult result = VK_SUCCESS;
    if (used_) {
      const uint32_t graphics = owner->queue_family_graphics_compute();
      {
        auto lock = owner->AcquireQueue(graphics, 0);
        if (unconsumed_) {
          VkSubmitInfo drain{};
          drain.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
          drain.waitSemaphoreCount = 1;
          drain.pWaitSemaphores = &unconsumed_;
          drain.pWaitDstStageMask = &kAll;
          result = owner->functions().vkQueueSubmit(lock.queue(), 1, &drain, VK_NULL_HANDLE);
          if (result == VK_SUCCESS) Submitted();
        }
        if (result != VK_ERROR_DEVICE_LOST) {
          const VkResult idle = idle_(lock.queue());
          if (idle != VK_SUCCESS) result = idle;
        }
      }
      if (family_ != graphics && result != VK_ERROR_DEVICE_LOST) {
        auto lock = owner->AcquireQueue(family_, 0);
        const VkResult idle = idle_(lock.queue());
        if (idle != VK_SUCCESS) result = idle;
      }
    }
    // On transient OOM retain the generation and refuse all further use.
    // A teardown retry can finish the drain without re-waiting a consumed
    // binary. Device loss permits terminal resource destruction.
    if (result == VK_SUCCESS || result == VK_ERROR_DEVICE_LOST) Destroy(owner);
    return result;
  }

 private:
  static constexpr VkPipelineStageFlags kColor = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
  static constexpr VkPipelineStageFlags kAll = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
  std::array<VkSemaphore, Slots> acquire_{};
  std::vector<VkSemaphore> ready_;
  PFN_vkQueueWaitIdle idle_ = nullptr;
  VkSemaphore unconsumed_ = VK_NULL_HANDLE;
  bool used_ = false;
  bool closing_ = false;
  uint32_t family_ = UINT32_MAX;

  template <typename Device>
  void Destroy(const Device* owner) {
    auto drop = [&](VkSemaphore& s) {
      if (s) owner->functions().vkDestroySemaphore(owner->device(), s, nullptr);
      s = VK_NULL_HANDLE;
    };
    for (auto& s : ready_) drop(s);
    for (auto& s : acquire_) drop(s);
    ready_.clear();
    unconsumed_ = VK_NULL_HANDLE;
    used_ = false;
    closing_ = false;
    family_ = UINT32_MAX;
    idle_ = nullptr;
  }
};

}  // namespace rex::ui::vulkan
