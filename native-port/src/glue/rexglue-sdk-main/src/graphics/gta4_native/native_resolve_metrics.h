// Thor 12.5: explain the *existing* exact equality contract. No statistic
// participates in the decision to skip, publish, clear, or retain an image.
#pragma once
#include "native_resolve_reuse.h"
#include <array>
#include <atomic>
#include <cstdint>
#include <cstddef>

namespace rex::graphics::gta4_native {

enum class ResolveMetric : size_t {
  kCandidates, kHits, kNoRecord, kDestinationState, kDestinationLayout, kDestinationWriter,
  kSourceIdentity, kSourceWriter, kDestinationIdentity, kEpochOnly, kOperationGeometry,
  kTransferCommands, kKnownDestinationBytes, kUnknownSizeTransfers,
  kSourceBarriersEligible, kSourceBarriersElided, kCount
};
inline constexpr size_t kResolveMetricCount = size_t(ResolveMetric::kCount);
static_assert(kResolveMetricCount == 16);

// Only called after the production predicate has rejected a valid request.
// Report the first blocker. Epoch-only means every other key field matched;
// a new command recording NEVER implies that prior commands were submitted.
inline ResolveMetric NativeResolveRejection(
    const NativeResolveReuseKey& request, const NativeResolveReuseRecord* prior,
    bool destination_resolved, bool destination_written, bool layout_ok, uint64_t writer) {
  using M = ResolveMetric;
  if (!prior) return M::kNoRecord;
  if (!destination_resolved || !destination_written) return M::kDestinationState;
  if (!layout_ok) return M::kDestinationLayout;
  if (!writer || writer != prior->destination_writer) return M::kDestinationWriter;
  const auto& old = prior->key;
  if (old.source_image != request.source_image || old.source_view != request.source_view ||
      old.source_lifetime != request.source_lifetime) return M::kSourceIdentity;
  if (old.source_writer != request.source_writer) return M::kSourceWriter;
  if (old.destination_image != request.destination_image ||
      old.destination_lifetime != request.destination_lifetime ||
      old.destination_generation != request.destination_generation) return M::kDestinationIdentity;
  if (old.recording != request.recording) {
    auto previous_request = request;
    previous_request.recording = old.recording;
    if (old == previous_request) return M::kEpochOnly;
  }
  return M::kOperationGeometry;
}

// Logical destination payload of direct transfer calls, never bus traffic.
// Decline to estimate compressed/planar/depth-stencil/unknown formats.
inline constexpr unsigned NativeTransferTexelBytes(VkFormat f) {
  switch (f) {
    case VK_FORMAT_R8_UNORM: return 1;
    case VK_FORMAT_R8G8_UNORM:
    case VK_FORMAT_R16_UNORM:
    case VK_FORMAT_R16_SFLOAT: return 2;
    case VK_FORMAT_R8G8B8A8_UNORM:
    case VK_FORMAT_R8G8B8A8_SRGB:
    case VK_FORMAT_B8G8R8A8_UNORM:
    case VK_FORMAT_B8G8R8A8_SRGB:
    case VK_FORMAT_A2R10G10B10_UNORM_PACK32:
    case VK_FORMAT_A2B10G10R10_UNORM_PACK32:
    case VK_FORMAT_B10G11R11_UFLOAT_PACK32:
    case VK_FORMAT_R16G16_SFLOAT:
    case VK_FORMAT_R16G16_UNORM:
    case VK_FORMAT_R32_SFLOAT: return 4;
    case VK_FORMAT_R16G16B16A16_UNORM:
    case VK_FORMAT_R16G16B16A16_SFLOAT:
    case VK_FORMAT_R32G32_SFLOAT: return 8;
    case VK_FORMAT_R32G32B32A32_SFLOAT: return 16;
    default: return 0;
  }
}

// Recorder-local scratch. A failed/discarded recording is reset on the next
// Begin; only the same outputs that produce a frame row reach Publish.
inline constexpr size_t kResolveWriterBins = 8;
struct NativeResolveFrame {
  std::array<uint64_t, kResolveMetricCount> values{};
  std::array<uint64_t, kResolveWriterBins> detail{};
  bool active = false;
  void Begin(bool enabled) {
    active = enabled;
    if (enabled) { values.fill(0); detail.fill(0); }
  }
  // ID 47 is a FIRST rejection, not necessarily the ONLY rejection. This
  // diagnostic comparison cannot authorize a reuse or edit the stored key.
  void Writer(const NativeResolveReuseKey& request, const NativeResolveReuseKey& old,
              bool latest_draw, bool latest_clear) {
    auto probe = request;
    probe.recording = old.recording;
    probe.source_writer = old.source_writer;
    const unsigned bin = (old.recording != request.recording ? 2u : 0u) +
                         (probe != old ? 1u : 0u);
    ++detail[bin];  // 88/89 same recording; 90/91 cross recording
    detail[4] += latest_draw;   // 92: matched current placement and serial
    detail[5] += latest_clear;  // 93: not the full intervening writer history
  }
  void Narrowed(uint64_t excluded_pixels) {
    if (!excluded_pixels) return;
    ++detail[6];
    detail[7] += excluded_pixels; // logical render area, never physical DRAM
  }
  void Candidate(ResolveMetric outcome) {
    ++values[size_t(ResolveMetric::kCandidates)];
    ++values[size_t(outcome)];
  }
  void Transfer(VkFormat format, uint32_t w, uint32_t h, bool eligible, bool elided) {
    using M = ResolveMetric;
    ++values[size_t(M::kTransferCommands)];
    const unsigned bytes = NativeTransferTexelBytes(format);
    const uint64_t pixels = uint64_t(w) * h;
    if (bytes && pixels && pixels <= UINT64_MAX / bytes)
      values[size_t(M::kKnownDestinationBytes)] += pixels * bytes;
    else
      ++values[size_t(M::kUnknownSizeTransfers)];
    values[size_t(M::kSourceBarriersEligible)] += eligible;
    values[size_t(M::kSourceBarriersElided)] += elided;
  }
};

// Single recorder, as for the frame history. Process-scoped counters survive
// a recorder thread handoff. Only nonzero bins incur an atomic add per frame;
// no atomic operations/queue locks/clock readings on individual resolves.
struct NativeResolveTotals {
  std::array<std::atomic<uint64_t>, kResolveMetricCount> totals{};
  std::array<std::atomic<uint64_t>, kResolveWriterBins> writer_totals{};
  std::atomic<uint64_t> submitted{0};
  std::array<uint32_t, kResolveWriterBins> WriterSnapshot() const {
    std::array<uint32_t, kResolveWriterBins> output;
    for (size_t i = 0; i < output.size(); ++i) {
      const auto total = writer_totals[i].load(std::memory_order_relaxed);
      output[i] = uint32_t(i == 7 ? total / 1024u : total);
    }
    return output;
  }
  template<class Publish>
  void Commit(NativeResolveFrame& frame, int64_t when, Publish&& publish) {
    if (!frame.active) return;
    frame.active = false;
    for (size_t i = 0; i != totals.size(); ++i)
      if (frame.values[i]) totals[i].fetch_add(frame.values[i], std::memory_order_relaxed);
    for (size_t i = 0; i != writer_totals.size(); ++i)
      if (frame.detail[i]) writer_totals[i].fetch_add(frame.detail[i], std::memory_order_relaxed);
    const auto n = submitted.fetch_add(1, std::memory_order_relaxed) + 1;
    if (n != 1 && n % 60) return;
    std::array<uint32_t, kResolveMetricCount> snapshot;
    for (size_t i = 0; i != totals.size(); ++i) {
      const uint64_t total = totals[i].load(std::memory_order_relaxed);
      snapshot[i] = uint32_t(i == size_t(ResolveMetric::kKnownDestinationBytes)
                                 ? total / 1024u : total);
    }
    publish(when, 40, snapshot);
  }
};
}  // namespace rex::graphics::gta4_native
