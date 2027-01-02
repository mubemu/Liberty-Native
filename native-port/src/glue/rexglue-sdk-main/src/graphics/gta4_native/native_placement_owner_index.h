#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <unordered_map>

namespace rex::graphics::gta4_native {

// The recorder owns this table exactly as it owned the original unordered_map.
// A hot entry borrows a pointer to the live *map node*, not a snapshot of an
// owner, surface, serial or lifetime. Rehash preserves pointers to elements.
// Collision, erasure and fallback all go through the authoritative table.
template<class Key, class Owner, class Hash>
class NativePlacementOwnerIndex {
  using Map = std::unordered_map<Key, Owner, Hash>;
 public:
  using value_type = typename Map::value_type;
  using iterator = typename Map::iterator;
  explicit NativePlacementOwnerIndex(bool enabled) : enabled_(enabled) {}
  NativePlacementOwnerIndex(const NativePlacementOwnerIndex&) = delete;
  NativePlacementOwnerIndex& operator=(const NativePlacementOwnerIndex&) = delete;

  Owner& operator[](const Key& key) {
    if (!enabled_) return table_[key];
    auto& node = front_[Bucket(key)];
    if (!node || !(node->first == key)) {
      node = std::addressof(*table_.try_emplace(key).first);
    }
    return node->second;
  }

  const Owner* Lookup(const Key& key) const {
    // Reads never populate, mutate or prolong the lifetime of a node.
    if (enabled_) {
      const auto* node = front_[Bucket(key)];
      if (node && node->first == key) return std::addressof(node->second);
    }
    const auto it = table_.find(key);
    return it == table_.end() ? nullptr : std::addressof(it->second);
  }

  iterator erase(iterator it) {
    // Evict even on a bucket collision. Never let allocator address reuse
    // turn a stale pointer into an apparent match on a later lifetime.
    front_[Bucket(it->first)] = nullptr;
    return table_.erase(it);
  }
  void clear() {
    front_.fill(nullptr);
    table_.clear();
  }
  iterator begin() { return table_.begin(); }
  iterator end() { return table_.end(); }
  auto begin() const { return table_.begin(); }
  auto end() const { return table_.end(); }
  size_t size() const { return table_.size(); }

 private:
  static size_t Bucket(const Key& key) {
    // Only an index hint. Full placement, pitch, sample extents and depth
    // equality is required on every hit. Avoid depth/color ping-pong.
    const uint32_t t = key.placement_base_tiles;
    return ((t ^ (t >> 4) ^ (t >> 8)) & 15u) + (key.depth ? 16u : 0u);
  }
  Map table_;
  std::array<value_type*, 32> front_{};
  const bool enabled_;
};

}  // namespace rex::graphics::gta4_native
