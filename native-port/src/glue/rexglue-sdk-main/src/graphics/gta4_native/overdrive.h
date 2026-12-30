#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <ctime>
#if defined(__ANDROID__)
#include <unistd.h>
#include <sched.h>
#include <dlfcn.h>
#endif
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <vector>
#include <rex/ui/vulkan/device.h>
#include "od_gpu_phase_timing.h"
#include "native_pipeline_cache_probe.h"
#include "liberty_draw_stream.h"

namespace rex::graphics::gta4_native::od {
inline bool option(const char* name) {
  const char* v = std::getenv(name);
  return v && v[0] == '1';
}
inline uint64_t micros() {
  return std::chrono::duration_cast<std::chrono::microseconds>(
      std::chrono::steady_clock::now().time_since_epoch()).count();
}
inline constexpr bool details = false;
inline constexpr bool observe = false;
inline std::atomic<bool> stop_requested{false};
inline constexpr bool measure_gpu = false;
inline const bool bypass = option("OD_BYPASS");
inline const bool adaptive = option("OD_ADAPT");
inline const bool exact = option("OD_DIRECT");
inline const bool warm = !option("OD_NO_WARM");
inline const bool persist = !option("OD_VOLATILE");
inline NativePipelineCacheProbe cache_probe{false};
inline std::atomic<unsigned> pool_mib{32};
inline void site(std::atomic<uint32_t>& counter) {
  if (details) counter.fetch_add(1, std::memory_order_relaxed);
}

inline const bool parallel = option("OD_PARALLEL");
inline const bool ahead = option("OD_AHEAD");
inline const bool optimized = option("OD_OPTIMIZED");
inline constexpr bool capture_phases = false;
inline constexpr bool phases = false;
inline const bool retain = option("OD_RETAIN");
inline const bool hints = option("OD_HINTS");
inline int64_t cpu_us() {
#if defined(CLOCK_THREAD_CPUTIME_ID)
  timespec t{};
  if (!clock_gettime(CLOCK_THREAD_CPUTIME_ID,&t)) return int64_t(t.tv_sec)*1000000+t.tv_nsec/1000;
#endif
  return -1;
}
struct WorkHint {
  void* session = nullptr;
  int tid = 0;
  int (*report)(void*,int64_t) = nullptr;
  void (*close_session)(void*) = nullptr;
  bool failed = false;
  void close() {
    if (session) close_session(session);
    session = nullptr;
  }
  int update(int64_t elapsed_us) {
    if (!hints) return 0;
#if defined(__ANDROID__)
    if (!failed && tid != gettid()) {
      close();
      tid = gettid();
      auto get = reinterpret_cast<void*(*)()>(dlsym(RTLD_DEFAULT, "APerformanceHint_getManager"));
      auto create = reinterpret_cast<void*(*)(void*,const int32_t*,size_t,int64_t)>(
          dlsym(RTLD_DEFAULT, "APerformanceHint_createSession"));
      report = reinterpret_cast<int(*)(void*,int64_t)>(dlsym(RTLD_DEFAULT, "APerformanceHint_reportActualWorkDuration"));
      close_session = reinterpret_cast<void(*)(void*)>(dlsym(RTLD_DEFAULT, "APerformanceHint_closeSession"));
      if (get && create && report && close_session) {
        if (auto mgr = get()) session = create(mgr,&tid,1,16666667);
      }
      failed = !session;
    }
    if (session && elapsed_us > 0 && report(session,elapsed_us*1000) != 0) {
      close(); failed = true;
    }
    if (session) return 1;
#endif
    return 2;
  }
};
using Row = std::array<int64_t, 64>;
inline std::mutex gate;
inline std::array<Row, 512> history{};
inline size_t tail = 0, count = 0;
inline int64_t dropped = 0;
inline void publish(Row row) {
  std::unique_lock lock(gate, std::try_to_lock);
  if (!lock) { ++dropped; return; }
  if (count == history.size()) ++dropped;
  row[23] = dropped;
  history[tail] = row;
  tail = (tail + 1) % history.size();
  count = std::min(count + 1, history.size());
}
inline int drain(int64_t* out, int capacity, int mib) {
  // A negative control message ends a timed-only session. Never free resources
  // on the Java thread. Any pending pools stay alive until normal slot teardown.
  if (mib == -1) stop_requested.store(true, std::memory_order_relaxed);
  if (adaptive && (mib == 8 || mib == 32 || mib == 64 || mib == 96))
    pool_mib.store(unsigned(mib), std::memory_order_relaxed);
  std::lock_guard lock(gate);
  int rows = 0;
  while (count && rows < capacity) {
    const Row& row = history[(tail + history.size() - count) % history.size()];
    std::memcpy(out + rows * row.size(), row.data(), sizeof(row));
    --count;
    ++rows;
  }
  return rows;
}

// Sparse pipeline events are written by the recording thread and compiler workers.
inline std::mutex events_mutex;
inline std::array<std::array<int64_t,3>,2048> events{};
inline size_t first_event = 0, event_count = 0;
inline std::atomic<unsigned> event_drops{0};
inline std::atomic<bool> collect_events{false};
inline void event(int kind, uint32_t id) {
  if (!collect_events.load(std::memory_order_relaxed)) return;
  int64_t when = micros();
  std::unique_lock lock(events_mutex,std::try_to_lock);
  if (!lock || event_count == events.size()) { ++event_drops; return; }
  events[(first_event+event_count++)%events.size()] = {when,kind,id};
}
inline int drain_events(int64_t* out,int capacity) {
  if (capacity < 0) { collect_events.store(false); return 0; }
  std::lock_guard lock(events_mutex);
  out[0] = event_drops.load();
  // Preserve the legacy packet width. Diagnostic summaries have their own event IDs.
  int n = cache_probe.DrainChanged(out + 1, capacity);
  while (event_count && n < capacity) {
    const auto& entry = events[first_event];
    std::copy(entry.begin(),entry.end(),out+1+3*n++);
    first_event=(first_event+1)%events.size();
    --event_count;
  }
  return n;
}
struct Recorder {
  static constexpr unsigned marks = kGpuPhaseMarkCapacity;
  struct Slot {
    VkQueryPool pool{};
    Row row{};
    bool pending = false;
    unsigned used = 0;
    std::array<GpuPhaseMark, marks> phases{};
    bool overflow = false;
  };
  unsigned serial = 0, ahead_frames = 90;
  int64_t driver_bytes = 0, loaded = 0, thread_start = -1;
  std::atomic<int64_t> saved_blob{-1}, saves{0};
  const ui::vulkan::VulkanDevice* device = nullptr;
  Slot* probe = nullptr;
  WorkHint hint;
  void mark(VkCommandBuffer cmd, GpuPhaseGroup group, bool opening, uint32_t object) {
    if (!probe || !probe->pool || size_t(group) >= kGpuPhaseCount) return;
    if (probe->used >= marks) { probe->overflow = true; return; }
    probe->phases[probe->used] = {group, opening, object};
    device->functions().vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                                           probe->pool,2+probe->used++);
  }
  std::array<Slot, 2> slots{};
  Row work{};
  bool active = observe;
  void start_frame() {
    active = observe && !stop_requested.load(std::memory_order_relaxed);
    if (active || hints) start = micros();
    if (active) {
      thread_start = cpu_us();
      work[33] = work[34] = -1;
#if defined(__ANDROID__)
      work[33] = sched_getcpu();
      work[34] = gettid();
#endif
    }
  }
  bool attempted = false;
  unsigned bits = 0;
  double period = 0;
  uint64_t start = 0, wait = 0, submit = 0;
  int64_t cache = -1;
  // The memory type -> heap mapping is immutable for this physical device.
  // Budget and usage still come from the separate dynamic budget query.
  VkPhysicalDeviceMemoryProperties topology{};
  uint32_t heap(const ui::vulkan::VulkanDevice* v, uint32_t type) {
    if (!topology.memoryTypeCount) {
      v->vulkan_instance()->functions().vkGetPhysicalDeviceMemoryProperties(
          v->physical_device(), &topology);
    }
    return type < topology.memoryTypeCount ? topology.memoryTypes[type].heapIndex : UINT32_MAX;
  }
  uint32_t last_id = 0;
  bool seen = false;
  LibertyIndexStream<VkCommandBuffer, VkBuffer> index_stream;
  template<class F> uint32_t bind(F fn, VkCommandBuffer cmd, VkBuffer buf,
                                  VkDeviceSize off, VkIndexType type,
                                  uint32_t first, uint32_t count) {
    const uint32_t width = type == VK_INDEX_TYPE_UINT16 ? 2u :
                           type == VK_INDEX_TYPE_UINT32 ? 4u : 0u;
    const auto plan = index_stream.Plan(cmd, buf, off, width, first, count, !bypass);
    if (plan.bind) {
      fn(cmd, buf, off, type);
    } else {
      ++work[17];
    }
    return plan.first;
  }
  void init(const ui::vulkan::VulkanDevice* v) {
    attempted = true;
    if (!measure_gpu) return;
    const auto& api = v->vulkan_instance()->functions();
    VkPhysicalDeviceProperties props{};
    api.vkGetPhysicalDeviceProperties(v->physical_device(), &props);
    period = props.limits.timestampPeriod;
    uint32_t n = 0;
    api.vkGetPhysicalDeviceQueueFamilyProperties(v->physical_device(), &n, nullptr);
    std::vector<VkQueueFamilyProperties> families(n);
    api.vkGetPhysicalDeviceQueueFamilyProperties(v->physical_device(), &n, families.data());
    auto family = v->queue_family_native_offscreen();
    if (family >= n || !(period > 0)) return;
    bits = families[family].timestampValidBits;
    if (!bits || bits > 64) return;
    VkQueryPoolCreateInfo info{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
    info.queryType = VK_QUERY_TYPE_TIMESTAMP;
    info.queryCount = phases ? 2+marks : 2;
    for (auto& s : slots) {
      if (v->functions().vkCreateQueryPool(v->device(), &info, nullptr, &s.pool) != VK_SUCCESS) {
        s.pool = VK_NULL_HANDLE;
        break;
      }
    }
  }
  // Called after the normal slot fence, before beginning another recording.
  void retire(const ui::vulkan::VulkanDevice* v, unsigned i) {
    if (!active) return;
    if (!attempted) init(v);
    auto& s = slots[i];
    if (!s.pending) return;
    s.pending = false;
    if (s.pool) {
      uint64_t r[4+2*marks];
      const size_t words = 4 + 2*s.used;
      std::fill_n(r, words, uint64_t(0));
      const auto result = v->functions().vkGetQueryPoolResults(v->device(), s.pool, 0, 2+s.used,
          words*sizeof(uint64_t), r, 2 * sizeof(uint64_t), VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
      if (result == VK_SUCCESS || result == VK_NOT_READY) {
        const auto decoded = DecodeGpuPhaseSample(std::span(r, words),
            std::span(s.phases.data(), s.used), bits, period, s.overflow);
        s.row[2] = decoded.frame_us;
        std::copy(decoded.phase_us.begin(), decoded.phase_us.end(), s.row.begin() + 54);
      }
    }
    publish(s.row);
  }
  void begin(const ui::vulkan::VulkanDevice* v, unsigned i, VkCommandBuffer cmd) {
    index_stream.Reset();
    probe = nullptr;
    if (!active) return;
    device = v;
    slots[i].used = 0; slots[i].overflow = false;
    if (phases && (!capture_phases || collect_events.load(std::memory_order_relaxed)) &&
        serial++ % 8 == 0) probe = &slots[i];
    if (auto pool = slots[i].pool) {
      v->functions().vkCmdResetQueryPool(cmd, pool, 0, probe ? 2+marks : 2);
      v->functions().vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, pool, 0);
    }
  }
  void end(const ui::vulkan::VulkanDevice* v, unsigned i, VkCommandBuffer cmd) {
    if (!active) return;
    if (auto pool = slots[i].pool)
      v->functions().vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, 1);
  }
  void finish(unsigned i, uint32_t id, bool output) {
    if (work[39] || work[9]>1000) ahead_frames = 45;
    else if (ahead_frames) --ahead_frames;
    if (hints && output) work[63] = hint.update(micros()-start);
    if (!active || !output || (seen && id == last_id)) {
      if (!active) work.fill(0);
      return;
    }
    auto now = micros();
    seen = true;
    last_id = id;
    work[0] = now;
    work[1] = id;
    work[2] = -1;
    work[3] = submit - start;
    work[4] = now - submit;
    work[14] = cache;
    int64_t cpu_end = cpu_us();
    work[32] = thread_start >= 0 && cpu_end >= thread_start ? cpu_end-thread_start : -1;
    work[51] = driver_bytes; work[52] = loaded; work[53] = saved_blob.load();
    work[54]=work[55]=work[56]=-1;
    work[57] = slots[i].used; work[58] = slots[i].overflow; work[59] = saves.load();
    slots[i].row = work;
    slots[i].pending = true;
    work.fill(0);
  }
  void destroy(const ui::vulkan::VulkanDevice* v) {
    for (auto& slot : slots) {
      if (slot.pool) v->functions().vkDestroyQueryPool(v->device(), slot.pool, nullptr);
      slot = {};
    }
    hint.close();
    topology = {};
    work.fill(0);
    attempted = seen = false;
  }
};
}  // namespace rex::graphics::gta4_native::od
