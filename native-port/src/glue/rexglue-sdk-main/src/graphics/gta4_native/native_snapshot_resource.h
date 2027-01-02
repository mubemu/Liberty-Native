#pragma once
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <memory>
#include <memory_resource>
#include <new>
#include <utility>
#include <vector>

namespace rex::graphics::gta4_native {

// Only the render worker allocates. Any retirement thread can return a node
// after its last reference is gone. Producers never dereference the observed
// head. The sole consumer detaches a whole chain, never a competing single
// pop, so a recycled head address cannot cause it to lose a successor.
// Keep all cached nodes allocated until the owning resource is quiescent.
template <class T>
class SnapshotReturns {
 public:
  void Release(T* node) noexcept {
    T* next = ready_.load(std::memory_order_relaxed);
    do {
      node->next = next;
    } while (!ready_.compare_exchange_weak(next, node, std::memory_order_release,
                                          std::memory_order_relaxed));
  }

  T* Take() noexcept {
    if (!local_ && ready_.load(std::memory_order_relaxed))
      local_ = ready_.exchange(nullptr, std::memory_order_acquire);
    if (!local_) return nullptr;
    T* result = local_;
    local_ = result->next;
    return result;
  }

 private:
  // Keep the CAS on the retirement side off the worker's local cache line.
  alignas(64) std::atomic<T*> ready_{nullptr};
  alignas(64) T* local_ = nullptr;
};

// Pipeline, shader and constant version control blocks. Only the render
// worker grows the table. An acquire read publishes immutable class sizes
// to remote deleters. No allocation, vector growth or lock on final release.
class NativeSnapshotResource final : public std::pmr::memory_resource {
 public:
  ~NativeSnapshotResource() override {
    for (void* block : blocks_) ::operator delete(block, std::align_val_t(kAlignment));
  }

 private:
  static constexpr size_t kAlignment = 16;
  static constexpr size_t kChunksPerBlock = 64;
  static constexpr size_t kMaximumClasses = 8;
  struct Link { Link* next; };
  static_assert(sizeof(Link) <= kAlignment && alignof(Link) <= kAlignment);
  struct SizeClass {
    size_t size = 0;
    SnapshotReturns<Link> returned;
    std::byte* unused = nullptr;
    size_t remaining = 0;
  };

  static size_t Rounded(size_t bytes) {
    constexpr size_t max = std::numeric_limits<size_t>::max() / kChunksPerBlock;
    return bytes && bytes <= max - kAlignment ?
        (bytes + kAlignment - 1) & ~(kAlignment - 1) : 0;
  }
  SizeClass* Find(size_t size) noexcept {
    const size_t n = class_count_.load(std::memory_order_acquire);
    for (size_t i=0;i<n;++i) if (classes_[i].size==size) return &classes_[i];
    return nullptr;
  }

  void* do_allocate(size_t bytes, size_t alignment) override {
    const size_t size = Rounded(bytes);
    if (alignment > kAlignment || !size)
      return std::pmr::new_delete_resource()->allocate(bytes,alignment);
    SizeClass* c = Find(size);
    if (!c) {
      const size_t n = class_count_.load(std::memory_order_relaxed);
      if (n == kMaximumClasses) return std::pmr::new_delete_resource()->allocate(bytes,alignment);
      c = &classes_[n];
      c->size = size;
      class_count_.store(n+1,std::memory_order_release);
    }
    if (auto* returned=c->returned.Take()) {
      std::destroy_at(returned);
      return returned;
    }
    if (!c->remaining) {
      auto* block=static_cast<std::byte*>(::operator new(size*kChunksPerBlock,
                                                        std::align_val_t(kAlignment)));
      try {
        blocks_.push_back(block);
      } catch (...) {
        ::operator delete(block,std::align_val_t(kAlignment));
        throw;
      }
      c->unused=block;
      c->remaining=kChunksPerBlock;
    }
    --c->remaining;
    return c->unused+size*c->remaining;
  }

  void do_deallocate(void* pointer, size_t bytes, size_t alignment) override {
    const size_t size=Rounded(bytes);
    if (alignment<=kAlignment && size) {
      if (auto* c=Find(size)) {
        c->returned.Release(std::construct_at(static_cast<Link*>(pointer)));
        return;
      }
    }
    std::pmr::new_delete_resource()->deallocate(pointer,bytes,alignment);
  }
  bool do_is_equal(const std::pmr::memory_resource& other) const noexcept override {
    return this==&other;
  }

  SizeClass classes_[kMaximumClasses];
  std::atomic<size_t> class_count_{0};
  std::vector<void*> blocks_;
};

}  // namespace rex::graphics::gta4_native
