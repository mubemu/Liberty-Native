#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

namespace rex::graphics::gta4_native {

// Tracks commands actually emitted into one command buffer. This owns no GPU
// resources. Reset at recording boundaries and after any external draw path.
// Floating-point state is passed as bits, preserving signed zero and NaN values.
template <size_t DescriptorSetCount>
class NativeDrawStateCache {
 public:
  void Reset() {
    // Failed or external recording paths reset frequently. Stale values are
    // unobservable with their validity bits clear, so keep the payload intact
    // rather than writing all 32 binding slots for every reset.
    dynamic_valid_ = 0;
    vertex_valid_ = 0;
    raster_window_contract_ = RasterWindowContract::kUncertified;
  }

  // Only the normal native draw pipeline and its exact replay have this
  // contract. Callers still Reset after any commands outside this cache.
  enum class RasterWindowContract : uint8_t {
    kUncertified, kOneViewportOneScissorDynamic, kNativeSevenDynamic
  };

  bool UpdatePipeline(uint64_t pipeline,
                      RasterWindowContract contract = RasterWindowContract::kUncertified) {
    const bool changed = Update(kPipeline, pipeline_, pipeline);
    // A static bind clobbers dynamic state. Only the standard title recipe
    // certifies the seven dynamic parameters. Auxiliary, temporal and unknown
    // pipelines continue to invalidate the tracked fields conservatively.
    const bool same_contract = raster_window_contract_ == contract;
    if (!same_contract || (changed && contract == RasterWindowContract::kUncertified))
      dynamic_valid_ &= ~(kViewport | kScissor);
    if (!same_contract || (changed && contract != RasterWindowContract::kNativeSevenDynamic))
      dynamic_valid_ &= ~(kDepthBias | kStencil | kBlendConstants);
    raster_window_contract_ = contract;
    if (!changed) return false;
    // Push constants have a separate layout contract.
    dynamic_valid_ &= ~kPushConstants;
    return true;
  }

  struct DescriptorSpan {
    uint32_t first;
    uint32_t count;
  };

  // Lollipop Native trims a pending bind to its changed contiguous range.
  // Liberty has two static sets followed by a separately managed dynamic UBO.
  // Only reuse the prefix/suffix under the exact same pipeline layout. Never
  // coalesce dynamic offsets or emit multiple calls to skip an interior set.
  DescriptorSpan ChangedDescriptors(uint64_t layout,
                                    const std::array<uint64_t, DescriptorSetCount>& sets,
                                    bool trim = true) {
    uint32_t first = 0, end = DescriptorSetCount;
    if ((dynamic_valid_ & kDescriptors) && layout && layout == descriptors_.layout) {
      while (first < end && sets[first] && sets[first] == descriptors_.values[first]) ++first;
      if (first == end) return {0, 0};
      if (trim) {
        while (end > first + 1 && sets[end - 1] && sets[end - 1] == descriptors_.values[end - 1])
          --end;
      } else {
        first = 0;
      }
    }
    descriptors_ = {layout, sets};
    dynamic_valid_ |= kDescriptors;
    return {first, end - first};
  }
  bool UpdateDescriptors(uint64_t layout,
                         const std::array<uint64_t, DescriptorSetCount>& sets) {
    return ChangedDescriptors(layout, sets).count != 0;
  }
  bool UpdateViewport(const std::array<uint32_t, 6>& bits) {
    return Update(kViewport, viewport_, bits);
  }
  bool UpdateScissor(const std::array<int64_t, 4>& rectangle) {
    return Update(kScissor, scissor_, rectangle);
  }
  bool UpdateDepthBias(const std::array<uint32_t, 3>& bits) {
    return Update(kDepthBias, depth_bias_, bits);
  }
  // Bits 0..2 are reference, compare and write for front. Bits 3..5
  // describe the same fields for back. Compare effective hardware values.
  uint32_t ChangedStencil(const std::array<uint32_t, 6>& faces) {
    const bool valid = (dynamic_valid_ & kStencil) != 0;
    if (valid && stencil_ == faces) return 0;
    uint32_t mask = 0x3f;
    if (valid && raster_window_contract_ == RasterWindowContract::kNativeSevenDynamic) {
      mask = 0;
      for (uint32_t i = 0; i != 6; ++i) mask |= uint32_t(stencil_[i] != faces[i]) << i;
    }
    stencil_ = faces;
    dynamic_valid_ |= kStencil;
    return mask;
  }
  template <typename F>
  static void EmitStencil(uint32_t mask, uint32_t field, bool separate, uint32_t front,
                          uint32_t back, F emit) {
    // Vulkan face bits. Use FRONT_AND_BACK even if just one field changed
    // when separate faces are unavailable on the active device.
    if (!separate) {
      if (mask & (9u << field)) emit(3u, front);
    } else {
      if (mask & (1u << field)) emit(1u, front);
      if (mask & (8u << field)) emit(2u, back);
    }
  }
  bool UpdateStencil(const std::array<uint32_t, 6>& faces) {
    return ChangedStencil(faces) != 0;
  }
  bool UpdateBlendConstants(const std::array<uint32_t, 4>& bits) {
    return Update(kBlendConstants, blend_constants_, bits);
  }
  bool UpdatePushConstants(uint64_t layout, const std::array<uint64_t, 3>& addresses) {
    return Update(kPushConstants, push_constants_, {layout, addresses});
  }

  // Vertex buffer bindings are command-buffer state that survives pipeline
  // and render-pass changes. Keep command-buffer identity in each key, even
  // when calls alternate command buffers, and never compare an invalid slot.
  bool UpdateVertexBuffer(uint64_t command_buffer, uint32_t binding, uint64_t buffer,
                          uint64_t offset) {
    if (binding >= vertex_buffers_.size()) return true;
    const uint32_t bit = uint32_t(1) << binding;
    auto& previous = vertex_buffers_[binding];
    const VertexBinding value{command_buffer, buffer, offset};
    if ((vertex_valid_ & bit) && previous == value) return false;
    previous = value;
    vertex_valid_ |= bit;
    return true;
  }

 private:
  enum DynamicBit : uint32_t {
    kPipeline = 1u << 0,
    kDescriptors = 1u << 1,
    kViewport = 1u << 2,
    kScissor = 1u << 3,
    kDepthBias = 1u << 4,
    kStencil = 1u << 5,
    kBlendConstants = 1u << 6,
    kPushConstants = 1u << 7,
  };

  template <typename Value>
  bool Update(DynamicBit bit, Value& last, const Value& value) {
    if ((dynamic_valid_ & bit) && last == value) return false;
    last = value;
    dynamic_valid_ |= bit;
    return true;
  }

  template <size_t Count>
  struct LayoutValues {
    uint64_t layout;
    std::array<uint64_t, Count> values;
    bool operator==(const LayoutValues&) const = default;
  };
  struct VertexBinding {
    uint64_t command_buffer;
    uint64_t buffer;
    uint64_t offset;
    bool operator==(const VertexBinding&) const = default;
  };

  uint32_t dynamic_valid_ = 0;
  uint32_t vertex_valid_ = 0;
  RasterWindowContract raster_window_contract_ = RasterWindowContract::kUncertified;
  uint64_t pipeline_ = 0;
  LayoutValues<DescriptorSetCount> descriptors_{};
  std::array<uint32_t, 6> viewport_{};
  std::array<int64_t, 4> scissor_{};
  std::array<uint32_t, 3> depth_bias_{};
  std::array<uint32_t, 6> stencil_{};
  std::array<uint32_t, 4> blend_constants_{};
  LayoutValues<3> push_constants_{};
  std::array<VertexBinding, 32> vertex_buffers_{};
};

}  // namespace rex::graphics::gta4_native
