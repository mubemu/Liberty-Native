#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>
#include <optional>
#include <span>
#include <vector>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace rex::graphics::gta4_native {

// Each allocation contains whole float4 registers. One tracker
// belongs to one host-visible frame-slot buffer. BeginFrame is called only after
// the slot fence (or unsubmitted rollback); ResetStorage is required whenever
// that buffer is replaced. No shader ABI or per-draw allocation is changed.
class NativeConstantUploadTracker {
 public:
  static constexpr size_t kRegisterBytes = 16;

  void BeginFrame() { written_bytes_ = avoided_bytes_ = 0; }
  size_t avoided_bytes() const { return avoided_bytes_; }
  void ResetStorage(size_t cached_arena_bytes = 0) {
    // One bit per 16-byte register in a cached arena. Allocate only on
    // replacement, never during a draw. Uncached maps need no read tracking.
    valid_.assign(cached_arena_bytes / 1024 + (cached_arena_bytes % 1024 != 0), 0);
    initialized_bytes_ = 0;
    BeginFrame();
  }

  std::optional<size_t> Write(std::span<uint8_t> storage, size_t offset,
                              std::span<const uint8_t> source, bool guest_word_order,
                              bool compare_existing = true) {
    if (offset > initialized_bytes_) return std::nullopt;
    return WriteImpl(storage, offset, source, guest_word_order, compare_existing, false);
  }

  // The frame allocator reserves a whole descriptor bank even when the shader
  // consumes only a prefix. The next draw may therefore legally skip registers.
  std::optional<size_t> WriteReserved(std::span<uint8_t> storage, size_t offset,
                                      std::span<const uint8_t> source,
                                      bool guest_word_order, bool compare_existing) {
    return WriteImpl(storage, offset, source, guest_word_order, compare_existing, true);
  }

  size_t initialized_bytes() const { return initialized_bytes_; }
  size_t written_bytes() const { return written_bytes_; }

 private:
  std::optional<size_t> WriteImpl(std::span<uint8_t> storage, size_t offset,
                                   std::span<const uint8_t> source, bool guest_word_order,
                                   bool compare_existing, bool reserved) {
    if (source.empty() || offset % kRegisterBytes || source.size() % kRegisterBytes ||
        offset > storage.size() || source.size() > storage.size() - offset ||
        initialized_bytes_ > storage.size() ||
        source.size() > std::numeric_limits<size_t>::max() - written_bytes_) {
      return std::nullopt;
    }

    size_t written = 0;
    // Only the initialized, cached prefix may be read. Uninitialized tails and
    // uncached heaps take a single sequential copy/conversion path instead of
    // repeating comparison and initialization branches for every register.
    size_t existing = compare_existing && offset < initialized_bytes_
        ? std::min(source.size(), initialized_bytes_ - offset) : 0;
    if (reserved && !valid_.empty() && existing < source.size()) {
      const size_t end = (offset + source.size()) / kRegisterBytes;
      if ((end - 1) / 64 >= valid_.size()) return std::nullopt;
      bool covered = compare_existing;
      for (size_t reg = (offset + existing) / kRegisterBytes; reg < end;) {
        const size_t bit = reg % 64;
        const size_t n = std::min(end - reg, 64 - bit);
        const uint64_t mask = (UINT64_MAX >> (64 - n)) << bit;
        uint64_t& word = valid_[reg / 64];
        if ((word & mask) != mask) {
          covered = false;
          word |= mask;
        }
        reg += n;
      }
      if (covered) existing = source.size();
    }
    const auto convert = [&](uint8_t* dst, const uint8_t* src, size_t bytes) {
      if (!guest_word_order) { std::memcpy(dst, src, bytes); return; }
      size_t i = 0;
#if defined(__aarch64__)
      // The destination is usually write-combined upload memory: the scalar
      // loop (a 4-byte store per word, ~1.7M per frame at the bridge) was the
      // recorder's hottest code. Swap 16 bytes per register, store 64 at once.
      for (; i + 64 <= bytes; i += 64) {
        uint8x16x4_t block = vld1q_u8_x4(src + i);
        block.val[0] = vrev32q_u8(block.val[0]);
        block.val[1] = vrev32q_u8(block.val[1]);
        block.val[2] = vrev32q_u8(block.val[2]);
        block.val[3] = vrev32q_u8(block.val[3]);
        vst1q_u8_x4(dst + i, block);
      }
      for (; i + 16 <= bytes; i += 16) vst1q_u8(dst + i, vrev32q_u8(vld1q_u8(src + i)));
#endif
      for (; i < bytes; i += sizeof(uint32_t)) {
        uint32_t word;
        std::memcpy(&word, src + i, sizeof(word));
        word = std::byteswap(word);
        std::memcpy(dst + i, &word, sizeof(word));
      }
    };
    size_t relative = 0;
    // Compare initialized cache-line-sized groups. Do not byte-swap
    // native-order shared uniforms. Dispatch once, outside the NEON loop.
#if defined(__aarch64__)
    const auto compare_groups = [&]<bool GuestWordOrder>() {
      for (; existing - relative >= 64; relative += 64) {
        const auto raw = vld1q_u8_x4(source.data() + relative);
        auto* dst = storage.data() + offset + relative;
        const auto old = vld1q_u8_x4(dst);
        for (unsigned i = 0; i != 4; ++i) {
          const auto next = GuestWordOrder ? vrev32q_u8(raw.val[i]) : raw.val[i];
          if (vmaxvq_u8(veorq_u8(old.val[i], next))) {
            vst1q_u8(dst + kRegisterBytes * i, next);
            written += kRegisterBytes;
          }
        }
      }
    };
    if (guest_word_order) compare_groups.template operator()<true>();
    else compare_groups.template operator()<false>();
#else
    for (; existing - relative >= 64; relative += 64) {
      alignas(16) std::array<uint8_t, 64> converted;
      convert(converted.data(), source.data() + relative, converted.size());
      uint8_t* destination = storage.data() + offset + relative;
      if (std::memcmp(destination, converted.data(), converted.size()) == 0) continue;
      for (size_t lane = 0; lane < converted.size(); lane += kRegisterBytes) {
        if (std::memcmp(destination + lane, converted.data() + lane, kRegisterBytes) != 0) {
          std::memcpy(destination + lane, converted.data() + lane, kRegisterBytes);
          written += kRegisterBytes;
        }
      }
    }
#endif
    for (; relative < existing; relative += kRegisterBytes) {
      std::array<uint8_t, kRegisterBytes> converted;
      convert(converted.data(), source.data() + relative, converted.size());
      uint8_t* destination = storage.data() + offset + relative;
      if (std::memcmp(destination, converted.data(), converted.size()) != 0) {
        std::memcpy(destination, converted.data(), converted.size());
        written += kRegisterBytes;
      }
    }
    if (relative < source.size()) {
      convert(storage.data() + offset + relative, source.data() + relative, source.size() - relative);
      written += source.size() - relative;
    }
    if (offset <= initialized_bytes_)
      initialized_bytes_ = std::max(initialized_bytes_, offset + source.size());
    avoided_bytes_ += source.size()-written;
    written_bytes_ += written;
    return written;
  }

  std::vector<uint64_t> valid_;
  size_t initialized_bytes_ = 0;
  size_t written_bytes_ = 0, avoided_bytes_ = 0;
};

}  // namespace rex::graphics::gta4_native
