#pragma once

namespace rex::graphics::gta4_native {

// Validate the shape before hashing. Never multiply an untrusted count by
// the record size, even when a future format changes the record budget.
template <unsigned long long RecordSize, unsigned long long Limit, typename Header,
          typename Fingerprint>
constexpr bool NativeRecipePayloadValid(const Header& header, unsigned long long build,
                                        unsigned long long bytes, Fingerprint checksum) {
  static_assert(RecordSize > 0);
  return header.schema == 1 && header.build == build && header.record_size == RecordSize &&
         header.count <= Limit && bytes % RecordSize == 0 && bytes / RecordSize == header.count &&
         header.checksum == checksum();
}

// A valid file checksum and recipe shape do not establish that the map key
// names these shader stages. Replay also verifies each current module hash.
template <typename Key, typename Snapshot>
constexpr bool NativeRecipeMatchesKey(const Key& key, const Snapshot& recipe) {
  if (key.temporal_shader || key.empty_fragment ||
      recipe.indexed_descriptors != key.indexed_descriptors ||
      recipe.shaders[0].title_hash != key.vertex_shader_hash || !recipe.shaders[0].code_hash) {
    return false;
  }
  if (recipe.stage_count == 1) return key.pixel_shader_hash == 0;
  return recipe.stage_count == 2 && key.pixel_shader_hash != 0 &&
         recipe.shaders[1].title_hash == key.pixel_shader_hash &&
         recipe.shaders[1].code_hash != 0;
}

// Caller owns records_mutex. Never erase/reinsert here: replay and the two
// waiting lists hold pointers into this unordered_map. A freshly captured
// snapshot supersedes a pending one even when the record budget is full.
template <typename Records, typename Key, typename Snapshot, typename Size>
constexpr bool RememberNativeRecipe(Records& records, const Key& key, const Snapshot& recipe,
                                    Size limit) {
  if (records.size() >= limit && records.find(key) == records.end()) return false;
  records.insert_or_assign(key, recipe);
  return true;
}

// Only one writer is active. Hold records_mutex to read or change revisions,
// releasing it while the serialized snapshot is hashed and written to disk.
class NativeRecipeRevision {
 public:
  using Version = unsigned long long;
  constexpr void Changed() { ++current_; }
  constexpr Version Current() const { return current_; }
  constexpr bool Dirty() const { return current_ != saved_; }
  constexpr void Saved(Version snapshot) { saved_ = snapshot; }

 private:
  Version current_ = 0;
  Version saved_ = 0;
};

}  // namespace rex::graphics::gta4_native
