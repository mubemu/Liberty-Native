// Transient per-frame-slot shared constants, not a shader, recipe, or disk key.
#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <type_traits>
#include "native_immutable_bindings.h"

namespace rex::graphics::gta4_native {

// The 26-stage key consists only of unsigned integers. Its final five
// alignment bytes are *not* part of equality. Prove dense member storage
// by summing the field sizes up to the last member; on any other layout
// use the original field encoder. XXH is just a probe, never equality.
template <size_t Stages>
inline size_t SharedSlotHash(const SharedConstantSemanticKey<Stages>& key) noexcept {
  using Key = SharedConstantSemanticKey<Stages>;
  static_assert(std::is_standard_layout_v<Key> && std::is_trivially_copyable_v<Key>);
  constexpr size_t end = offsetof(Key, split_postfx_applied) + sizeof(key.split_postfx_applied);
  constexpr size_t payload = (3 * Stages + 32) * sizeof(uint32_t) +
                             9 * sizeof(uint64_t) + 3 * sizeof(uint8_t);
  if constexpr (end == payload) return size_t(XXH3_64bits(&key, end));
  const auto words = NativeSharedKeyWords(key);
  return size_t(XXH3_64bits(words.data(), sizeof(words)));
}

enum class SharedSlotPath : uint8_t { kMemo, kMap, kNew, kFailure };

struct SharedSlotSample {
  uint32_t counts[3]{};
  static constexpr bool Enabled(uint32_t frame) { return (frame & 31u) == 0; }
  void Observe(SharedSlotPath path) {
    const size_t i = size_t(path);
    if (i < 3 && counts[i] < UINT32_MAX) ++counts[i];
  }
  std::array<uint32_t, 4> Wire(bool cached_compare) const {
    return {counts[0], counts[1], counts[2], uint32_t(cached_compare)};
  }
};
static thread_local SharedSlotSample t_shared_slot_sample{};

// Fast mode stores offset + 1 as a uint64_t instead of the allocation
// identity in the same transient semantic map and memo. Only this binder
// reads them. Their generation and the arena index reset together under
// the existing submission fence or rollback. Growth of the backing buffer
// requires both maps to be empty. No pointer, descriptor or owner is kept.
// The independent reservation index still gets monotonically unique IDs.
// Never change fast versus bypass within a process (OD_BYPASS is immutable).
template <class Arena, class Key, class Allocation, class Find, class Create>
inline SharedSlotPath BindSharedSlot(Arena& arena, const Key& key, bool fast, bool use_memo,
                                     uint64_t bytes, uint64_t alignment, Allocation& allocation,
                                     Find&& find, Create&& create) {
  constexpr auto fail = SharedSlotPath::kFailure;
  const bool memo = use_memo && arena.last_shared_identity && key == arena.last_shared_key;
  auto path = memo ? SharedSlotPath::kMemo : SharedSlotPath::kMap;
  auto* entry = memo ? &arena.last_shared_identity : nullptr;
  if (fast) {
    if (!entry) {
      // A zero handle is deliberately unpublished. A failed creation can
      // never yield a hit even if the reservation index already advanced.
      auto result = arena.shared_versions.ProbeOrInsert(key, uint64_t{0});
      if (!result) return fail;
      entry = result.value;
    }
    if (!*entry) {
      if (!arena.next_shared_identity || arena.next_shared_identity == UINT64_MAX ||
          !create(arena.next_shared_identity++) || allocation.offset == UINT64_MAX) return fail;
      // create touches arena.index, never the semantic map holding entry.
      *entry = uint64_t(allocation.offset) + 1;
      path = SharedSlotPath::kNew;
    } else {
      const uint64_t offset = *entry - 1;
      const auto& storage = arena.storage;
      if (!storage.buffer || !storage.mapping || !storage.device_address ||
          !bytes || !alignment || (alignment & (alignment - 1)) || (offset & (alignment - 1)) ||
          offset > storage.capacity || bytes > storage.capacity - offset ||
          offset > UINT64_MAX - storage.device_address || arena.index.in_flight_submission())
        return fail;
      allocation.buffer = storage.buffer;
      allocation.offset = offset;
      allocation.device_address = storage.device_address + offset;
      allocation.mapping = storage.mapping + offset;
      allocation.host_data = allocation.mapping;
    }
  } else {
    if (!entry) entry = arena.shared_versions.Find(key);
    if (!entry) {
      if (!arena.next_shared_identity || arena.next_shared_identity == UINT64_MAX) return fail;
      auto result = arena.shared_versions.Insert(key, arena.next_shared_identity++);
      if (!result || !result.inserted) return fail;
      entry = result.value;
    }
    if (!find(*entry)) {
      if (!create(*entry)) return fail;
      path = SharedSlotPath::kNew;
    }
  }
  if (!memo) {
    arena.last_shared_key = key;
    arena.last_shared_identity = *entry;
  }
  return path;
}

}  // namespace rex::graphics::gta4_native
