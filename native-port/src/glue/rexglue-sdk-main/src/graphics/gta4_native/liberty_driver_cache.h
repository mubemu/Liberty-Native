// Android pipeline cache envelope, adapted from Lollipop Native's thor_pipe_store.
// Recipes have an independent format. Only the unmodified Vulkan payload goes
// to vkCreatePipelineCache. Checksums detect interrupted or corrupted writes.
#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cstdint>
#include <cstring>
#include <optional>
#include <span>
#include <string_view>
#include <xxhash.h>

namespace rex::graphics::gta4_native::liberty_cache {

static_assert(std::endian::native == std::endian::little);
inline constexpr size_t kMaxBytes = 64u * 1024u * 1024u;
inline constexpr size_t kHeader = 128;
using Prefix = std::array<uint8_t, kHeader>;
using Bytes = std::span<const uint8_t>;

template <typename T>
inline void Store(Prefix& out, size_t offset, T value) {
  std::memcpy(out.data() + offset, &value, sizeof(value));
}
template <typename T>
inline T Load(Bytes in, size_t offset) {
  T value{};
  std::memcpy(&value, in.data() + offset, sizeof(value));
  return value;
}

inline int Nibble(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

// The caller supplies the *mapped* ELF digest, never a driver label or the
// name of an imported directory. An unverified import remains memory only.
template <typename Identity>
inline std::optional<Prefix> MakeIdentity(const Identity& id, uint32_t driver_id,
                                          uint32_t render_path, uint64_t recipe,
                                          std::string_view mapped) {
  Prefix h{};
  std::memcpy(h.data(), "LN11PIPE", 8);
  const bool system = mapped == "system";
  const uint32_t data[] = {1u, kHeader, id.title_id, id.vendor_id, id.device_id, id.driver_version,
                           id.api_version, driver_id, id.renderer_abi, render_path,
                           0x100u /* translation epoch */ | (system ? 1u : 2u), 0u};
  static_assert(sizeof(data) == 48);
  std::memcpy(h.data()+8, data, sizeof(data));
  static_assert(sizeof(id.uuid) == 16);
  std::memcpy(h.data()+56, id.uuid.data(), 16);
  if (!system) {
    if (mapped.size() != 64) return std::nullopt;
    for (size_t i = 0; i < 32; ++i) {
      const int hi = Nibble(mapped[i*2]), lo = Nibble(mapped[i*2+1]);
      if (hi < 0 || lo < 0) return std::nullopt;
      h[72+i] = uint8_t((hi << 4) | lo);
    }
  }
  Store(h, 104, recipe);
  return h;
}

inline uint64_t Namespace(const Prefix& id) {
  return XXH3_64bits(id.data(), 112);
}

// Validate the driver's own v1 prefix on write and on read. UUID, physical
// device and API/driver revisions still matter even when the ELF is identical.
inline bool NativeHeader(const Prefix& id, Bytes payload) {
  return payload.size() >= 32 && payload.size() <= kMaxBytes &&
         Load<uint32_t>(payload, 0) == 32 && Load<uint32_t>(payload, 4) == 1 &&
         std::memcmp(payload.data()+8, id.data()+20, 8) == 0 &&
         std::memcmp(payload.data()+16, id.data()+56, 16) == 0;
}

inline Prefix Wrap(const Prefix& id, Bytes payload) {
  Prefix out = id;
  // The 64 MiB bound lets us encode the complete length in the last 32-bit
  // word of the fixed prefix. The translation epoch is part of the tag.
  Store(out, 52, uint32_t(payload.size()));
  Store(out, 112, XXH3_64bits(payload.data(), payload.size()));
  Store(out, 120, XXH3_64bits(out.data(), 120));
  return out;
}
inline Bytes Unwrap(const Prefix& id, Bytes file) {
  if (file.size() < kHeader+32 || file.size() > kHeader+kMaxBytes ||
      std::memcmp(file.data(), id.data(), 52) ||
      std::memcmp(file.data()+56, id.data()+56, 56) ||
      Load<uint32_t>(file, 52) != file.size()-kHeader ||
      Load<uint64_t>(file, 120) != XXH3_64bits(file.data(), 120)) return {};
  Bytes payload = file.subspan(kHeader);
  if (!NativeHeader(id, payload) ||
      Load<uint64_t>(file, 112) != XXH3_64bits(payload.data(), payload.size())) return {};
  return payload;
}
}  // namespace rex::graphics::gta4_native::liberty_cache
