#pragma once
#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <optional>
#include <utility>
#include <vector>

namespace rex::graphics::gta4_native {
struct NativeImageAllocationKey {
  // flags, type, format, width/height/depth, mip levels, layers, samples,
  // tiling and usage. Only exclusive, unextended creation infos are pooled.
  std::array<uint32_t, 11> fields{};
  bool operator==(const NativeImageAllocationKey&) const = default;
};

// One owner only, as before. The FIFO and bucket chains hold *slot indices*,
// not extra resource owners. The bucket chooses candidates, never compatibility.
// Equal keys are selected oldest-first. A retired allocation never moves just
// because another slot is taken or trimmed.
template <typename Allocation, size_t HeapCount = 0>
class NativeImageReusePool {
 public:
  struct Entry {
    NativeImageAllocationKey key{};
    Allocation allocation{};
    uint64_t bytes = 0;
    uint32_t frame = 0;
  };
  NativeImageReusePool(uint64_t bytes, size_t entries)
      : byte_limit_(bytes), entry_limit_(entries) {}
  NativeImageReusePool(const NativeImageReusePool&) = delete;
  NativeImageReusePool& operator=(const NativeImageReusePool&) = delete;

  // Only called by the owner at frame boundaries. Live images never enter this pool.
  void SetLimits(uint64_t bytes, size_t entries) {
    byte_limit_ = bytes;
    entry_limit_ = entries;
  }
  bool CanRetain(uint64_t bytes, uint64_t last_submission, uint64_t completed_submission) const {
    return bytes && last_submission <= completed_submission && size_ < entry_limit_ &&
           bytes <= byte_limit_ && bytes_ <= byte_limit_ - bytes;
  }
  bool Retain(const NativeImageAllocationKey& key, Allocation allocation, uint64_t bytes,
              uint64_t last_submission, uint64_t completed_submission, uint32_t frame) {
    if (!CanRetain(bytes, last_submission, completed_submission))
      return false;
    size_t id = free_;
    if (id == none) {
      // Lazy, one allocation for all production limits (8..64 MiB / <=128
      // entries). No dependence on image area, live bytes or texture payload.
      if (slots_.empty()) slots_.reserve(128);
      id = slots_.size();
      slots_.emplace_back();
    } else {
      free_ = slots_[id].fifo.next;
    }
    Slot& slot = slots_[id];
    slot.entry.emplace(Entry{key, std::move(allocation), bytes, frame});
    Append(fifo_, id, &Slot::fifo);
    Append(buckets_[Bucket(key)], id, &Slot::bucket);
    if constexpr (HeapCount) {
      const size_t h = slot.entry->allocation.memory_heap;
      if (h < HeapCount) heap_bytes_[h] += bytes;
    }
    floor_ = std::min(floor_, frame);
    bytes_ += bytes;
    ++size_;
    return true;
  }
  std::optional<Entry> Take(const NativeImageAllocationKey& key, uint32_t* comparisons = nullptr) {
    if (comparisons) *comparisons = 0;
    if (!size_) return std::nullopt;
    auto& chain = buckets_[Bucket(key)];
    for (size_t i = chain.head; i != none; i = slots_[i].bucket.next) {
      const Entry& e = *slots_[i].entry;
      if (comparisons) ++*comparisons;
      if (e.key == key) {
        // Account/unlink before moving: a move-only allocation may clear
        // its old heap index. Reset destroys only the moved-from payload.
        Unlink(i, chain);
        auto result = std::move(slots_[i].entry);
        Recycle(i);
        return result;
      }
    }
    return std::nullopt;
  }
  template <typename Release>
  void Trim(uint32_t frame, uint32_t age, size_t maximum, Release release) {
    // floor_ is a lower bound even across nonmonotonic frame numbers. An
    // out-of-order Take may make us scan unnecessarily, never trim early.
    const auto fresh = [=](uint32_t f) { return frame < f || frame - f < age; };
    const auto fits = [&] { return bytes_ <= byte_limit_ && size_ <= entry_limit_; };
    if (!maximum || !size_ || (age && fits() && fresh(floor_))) return;
    uint32_t low = UINT32_MAX;
    for (size_t i = fifo_.head; i != none;) {
      if (!maximum) return;  // keep old conservative bound on a partial trim
      const size_t next = slots_[i].fifo.next;
      Entry& e = *slots_[i].entry;
      if (age && fits() && fresh(e.frame)) {
        low = std::min(low, e.frame);
      } else {
        // Preserve release ordering; capture heap before a callback can
        // mutate a moved/released allocation.
        size_t heap = HeapCount;
        if constexpr (HeapCount) heap = e.allocation.memory_heap;
        release(e.allocation);
        Unlink(i, buckets_[Bucket(e.key)], heap);
        Recycle(i);
        --maximum;
      }
      i = next;
    }
    floor_ = low;
  }
  uint64_t bytes() const { return bytes_; }
  size_t size() const { return size_; }
  const auto& heap_bytes() const { return heap_bytes_; }

  // Diagnostics only. Caller guarantees a nonempty, exact-key miss. Return
  // the first unsatisfied filter: format, extent, mip count, or remaining
  // flags/type/layers/samples/tiling/usage. Never authorizes broader reuse.
  uint32_t MissClass(const NativeImageAllocationKey& key) const {
    uint32_t matched = 0;
    const auto& k = key.fields;
    for (size_t i = fifo_.head; i != none; i = slots_[i].fifo.next) {
      const auto& e = slots_[i].entry->key.fields;
      if (e[2] != k[2]) continue;
      matched = std::max(matched, 1u);
      if (e[3] != k[3] || e[4] != k[4] || e[5] != k[5]) continue;
      matched = 2;
      if (e[6] == k[6]) return 3;
    }
    return matched;
  }

 private:
  static constexpr size_t none = std::numeric_limits<size_t>::max();
  static constexpr size_t bucket_count = 256;
  struct Chain { size_t head = none, tail = none; };
  struct Link { size_t prev = none, next = none; };
  struct Slot {
    std::optional<Entry> entry;
    Link fifo, bucket;
  };
  static size_t Bucket(const NativeImageAllocationKey& key) {
    uint32_t h = 2166136261u;
    for (uint32_t f : key.fields) h = (h ^ f) * 16777619u;
    return (h ^ (h >> 11) ^ (h >> 22)) & (bucket_count - 1);
  }
  void Append(Chain& chain, size_t id, Link Slot::* member) {
    slots_[id].*member = Link{chain.tail, none};
    if (chain.tail == none) chain.head = id;
    else (slots_[chain.tail].*member).next = id;
    chain.tail = id;
  }
  void Detach(Chain& chain, size_t id, Link Slot::* member) {
    const Link l = slots_[id].*member;
    if (l.prev == none) chain.head = l.next;
    else (slots_[l.prev].*member).next = l.next;
    if (l.next == none) chain.tail = l.prev;
    else (slots_[l.next].*member).prev = l.prev;
  }
  void Unlink(size_t id, Chain& chain, size_t heap = none) {
    const Entry& e = *slots_[id].entry;
    if constexpr (HeapCount) {
      if (heap == none) heap = e.allocation.memory_heap;
      if (heap < HeapCount) heap_bytes_[heap] -= e.bytes;
    }
    bytes_ -= e.bytes;
    --size_;
    Detach(fifo_, id, &Slot::fifo);
    Detach(chain, id, &Slot::bucket);
  }
  void Recycle(size_t id) {
    slots_[id].entry.reset();
    slots_[id].fifo.next = free_;
    free_ = id;
    if (!size_) floor_ = UINT32_MAX;
  }

  uint64_t byte_limit_ = 0, bytes_ = 0;
  size_t entry_limit_ = 0, size_ = 0, free_ = none;
  uint32_t floor_ = UINT32_MAX;
  Chain fifo_;
  std::array<Chain, bucket_count> buckets_{};
  std::array<uint64_t, HeapCount> heap_bytes_{};
  std::vector<Slot> slots_;
};
}  // namespace rex::graphics::gta4_native
