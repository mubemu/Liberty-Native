#pragma once

#include <array>
#include <bitset>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <type_traits>

#include <rex/graphics/gta4_native/title_commands.h>

namespace rex::graphics::gta4_native {

// A title binding often repeats the registration of a complete declaration.
// Unlike Lollipop's reusable vertex uploads, these are small immutable values.
// Compare exactly the bytes the worker consumes. Never cache guest pointers,
// assume an address stays immutable, or discard the following Set command.
// Only the producer, under command_capture_mutex_, can access this table.
class LibertyVertexReuse {
  using Command = RegisterVertexDeclarationCommand;
  static_assert(std::is_standard_layout_v<Command> && std::is_trivially_copyable_v<Command>);
  static constexpr size_t kSlots = 128;

  struct Prefix {
    CommandHeader header;
    uint32_t device, declaration, count, max_stream;
  };
  static_assert(sizeof(Prefix) == offsetof(Command, elements));
  static_assert(offsetof(Prefix, declaration) == offsetof(Command, declaration));
  static_assert(offsetof(Prefix, count) == offsetof(Command, element_count));
  static_assert(sizeof(Command) == sizeof(Prefix) + sizeof(VertexElement) * kMaximumVertexElementCount);

  static size_t Size(const void* bytes, size_t n, size_t& slot) {
    if (!bytes || n != sizeof(Command)) return 0;
    Prefix key;
    std::memcpy(&key, bytes, sizeof(key));
    if (key.header.type != CommandType::kRegisterVertexDeclaration ||
        key.header.size != sizeof(Command) || !key.device || !key.declaration ||
        !key.count || key.count > kMaximumVertexElementCount ||
        key.max_stream >= kVertexStreamCount) return 0;
    // The worker indexes by handle alone. Changing the device must replace
    // the old entry for this handle too. Collisions cost only a cache miss.
    slot = (key.declaration * 0x9e3779b9u) >> 25;
    return sizeof(Prefix) + key.count * sizeof(VertexElement);
  }

 public:
  void Reset() { valid_.reset(); }

  bool AlreadyQueued(const void* bytes, size_t n) {
    size_t slot;
    const size_t used = Size(bytes, n, slot);
    if (!used) return false;
    if (!valid_[slot] || std::memcmp(data_[slot].data(), bytes, used)) return false;
    return true;
  }

  // Seed from the validated native copy only. An invalid registration takes
  // the original rejection path and cannot change an earlier binding.
  void RememberValidated(const void* bytes, size_t n) {
    size_t slot;
    const size_t used = Size(bytes, n, slot);
    if (!used) { Reset(); return; }
    std::memcpy(data_[slot].data(), bytes, used);
    valid_.set(slot);
  }


 private:
  std::array<std::array<uint8_t, sizeof(Command)>, kSlots> data_;
  std::bitset<kSlots> valid_{};
};
}  // namespace rex::graphics::gta4_native
