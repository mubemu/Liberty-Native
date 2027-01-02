// Included after overdrive.h; snapshots share its existing compact event transport.
// Reserve 64 events for high-priority PSO diagnostics. One non-blocking attempt
// queues all values (same timestamp) or explicitly accounts for their loss.
#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <mutex>

namespace rex::graphics::gta4_native::od {

// Two ranges, one capacity check and one lock. A lost diagnostic snapshot
// must not leave a set of writer reasons detached from its denominator.
template <size_t N, size_t M>
inline bool metric_pair_batch(int64_t when, int first_id, const std::array<uint32_t, N>& values,
                              int next_id, const std::array<uint32_t, M>& extra) {
  static_assert(N > 0 && N + M <= 64);
  if (!collect_events.load(std::memory_order_relaxed)) return false;
  std::unique_lock lock(events_mutex, std::try_to_lock);
  if (!lock || event_count + N + M + 64 > events.size()) {
    event_drops.fetch_add(unsigned(N + M), std::memory_order_relaxed);
    return false;
  }
  if (!collect_events.load(std::memory_order_relaxed)) return false;
  for (size_t i = 0; i < N; ++i) {
    events[(first_event + event_count++) % events.size()] =
        {when, int64_t(first_id) + int64_t(i), int64_t(values[i])};
  }
  for (size_t i = 0; i < M; ++i) {
    events[(first_event + event_count++) % events.size()] =
        {when, int64_t(next_id) + int64_t(i), int64_t(extra[i])};
  }
  return true;
}

template <size_t N>
inline bool metric_batch(int64_t when, int first_id, const std::array<uint32_t, N>& values) {
  return metric_pair_batch(when, first_id, values, 0, std::array<uint32_t, 0>{});
}

}  // namespace rex::graphics::gta4_native::od
