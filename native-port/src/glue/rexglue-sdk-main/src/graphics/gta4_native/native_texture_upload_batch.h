#pragma once

#include <array>
#include <cassert>
#include <cstddef>
#include <span>
#include <utility>
#include <vector>
#include <vulkan/vulkan_core.h>

namespace rex::graphics::gta4_native {

// Records uploads to distinct, newly initialized images. Image and staging
// allocation ownership remains with the renderer's submission retirement path.
// Consumers must flush before reading any queued image. No image is published
// here, and queued handles must never be destroyed before Flush.
class NativeTextureUploadBatch {
 public:
  static constexpr size_t kCapacity = 128;
  struct Upload {
    VkBuffer buffer = VK_NULL_HANDLE;
    VkImage image = VK_NULL_HANDLE;
    VkImageSubresourceRange range{};
    std::vector<VkBufferImageCopy> copies;
  };

  bool full() const { return used_ == kCapacity; }
  bool empty() const { return !used_; }

  // Only CPU command metadata, never a payload, descriptor or image. A flushed
  // slot owns its capacity until the CPU scratch is released. If all slots
  // are still pending, return fresh storage rather than advancing a flush.
  static constexpr size_t kRetainedCopiesPerSlot = 16;
  std::vector<VkBufferImageCopy> TakeCopyScratch() {
    std::vector<VkBufferImageCopy> scratch;
    if (used_ < uploads_.size()) scratch.swap(uploads_[used_].copies);
    assert(scratch.empty());
    return scratch;
  }
  void Add(Upload upload) {
    assert(!full() && upload.image && upload.buffer && !upload.copies.empty());
    if (used_ < uploads_.size()) {
      uploads_[used_] = std::move(upload);
    } else {
      uploads_.push_back(std::move(upload));
    }
    ++used_;
  }

  template <typename EmitBarriers, typename EmitCopy>
  void Flush(EmitBarriers&& emit_barriers, EmitCopy&& emit_copy) {
    if (empty()) return;
    std::array<VkImageMemoryBarrier, kCapacity> barriers;
    for (size_t i = 0; i < used_; ++i) {
      auto& barrier = barriers[i];
      barrier = {};
      barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
      barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
      barrier.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
      barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
      barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
      barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
      barrier.image = uploads_[i].image;
      barrier.subresourceRange = uploads_[i].range;
    }
    const std::span<const VkImageMemoryBarrier> span(barriers.data(), used_);
    emit_barriers(VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, span);
    for (size_t i = 0; i < used_; ++i) emit_copy(std::as_const(uploads_[i]));
    for (size_t i = 0; i < used_; ++i) {
      auto& barrier = barriers[i];
      barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
      barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
      barrier.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
      barrier.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    }
    emit_barriers(VK_PIPELINE_STAGE_TRANSFER_BIT,
                  VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                  span);
    for (size_t i = 0; i < used_; ++i) {
      auto& slot = uploads_[i];
      slot.buffer = VK_NULL_HANDLE;
      slot.image = VK_NULL_HANDLE;
      slot.range = {};
      if (slot.copies.capacity() > kRetainedCopiesPerSlot) {
        std::vector<VkBufferImageCopy>().swap(slot.copies);
      } else {
        slot.copies.clear();
      }
    }
    used_ = 0;
  }

 private:
  friend class NativeTextureUploadScratch;
  void SwapEmptyScratch(NativeTextureUploadBatch& other) noexcept {
    assert(empty() && other.empty());
    uploads_.swap(other.uploads_);
  }
  void ReleaseEmptyScratch() noexcept {
    assert(empty());
    std::vector<Upload>().swap(uploads_);
  }

  size_t used_ = 0;
  std::vector<Upload> uploads_;
};

// Only the renderer's synchronous recording path borrows this. Teardown uses
// Reset after serializing with that path. Recursive PrepareFrameTextures has
// its own fresh batch, just as before. Ownership of an empty batch is returned
// only after the existing scope guard has recorded uploads on every return.
class NativeTextureUploadScratch {
 public:
  NativeTextureUploadScratch() = default;
  NativeTextureUploadScratch(const NativeTextureUploadScratch&) = delete;
  NativeTextureUploadScratch& operator=(const NativeTextureUploadScratch&) = delete;

  class Lease {
   public:
    explicit Lease(NativeTextureUploadScratch& owner) noexcept {
      if (!owner.borrowed_) {
        owner_ = &owner;
        owner.borrowed_ = true;
        batch_.SwapEmptyScratch(owner.scratch_);
      }
    }
    Lease(const Lease&) = delete;
    Lease& operator=(const Lease&) = delete;
    ~Lease() {
      // A release-build invariant failure cannot publish stale handles into
      // the next recording. Keep ownership local unless Flush emptied it.
      assert(batch_.empty());
      if (!owner_) return;
      if (!owner_->purge_on_return_ && batch_.empty()) batch_.SwapEmptyScratch(owner_->scratch_);
      owner_->purge_on_return_ = false;
      owner_->borrowed_ = false;
    }
    NativeTextureUploadBatch& batch() noexcept { return batch_; }

   private:
    NativeTextureUploadScratch* owner_ = nullptr;
    NativeTextureUploadBatch batch_;
  };

  void Reset() noexcept {
    if (borrowed_) purge_on_return_ = true;
    scratch_.ReleaseEmptyScratch();
  }

 private:
  NativeTextureUploadBatch scratch_;
  bool borrowed_ = false;
  bool purge_on_return_ = false;
};

}  // namespace rex::graphics::gta4_native
