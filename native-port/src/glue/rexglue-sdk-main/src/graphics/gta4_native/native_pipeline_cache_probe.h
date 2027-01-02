#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <mutex>
#include <new>
#include <system_error>
#include <unordered_set>

namespace rex::graphics::gta4_native {

enum class CacheProbeRead : int64_t {
  kInactive = 0,
  kMissing = 1,
  kUnreadable = 2,
  kInvalid = 3,
  kAccepted = 4,
  kDriverRejected = 5,
  kFilesystemError = 6,
  kNoRoot = 7,
};

inline CacheProbeRead CacheProbeOpenFailure(const std::filesystem::path& path) {
  // Classify only failed opens, and only in a diagnostic run. Preserve the
  // actual attempt to open/read; the existence check does not govern loading.
  std::error_code error;
  const auto st = std::filesystem::status(path, error);
  if (error == std::errc::no_such_file_or_directory ||
      (!error && st.type() == std::filesystem::file_type::not_found)) {
    return CacheProbeRead::kMissing;
  }
  if (error && error != std::errc::permission_denied) {
    return CacheProbeRead::kFilesystemError;
  }
  return CacheProbeRead::kUnreadable;
}

class NativePipelineCacheProbe {
 public:
  enum Field : size_t {
    kEpoch,
    kNamespace,
    kDriverRead,
    kRecipeRead,
    kRecipesLoaded,
    kReplayQueued,
    kReplayPublished,
    kReplayBoundReady,
    kReplayDemandTaken,
    kTrackingDropped,
    kFields,
  };
  static constexpr int64_t kBaseEvent = 9;  // 1 through 8 are the old timed pipeline events.
  explicit NativePipelineCacheProbe(bool enabled) : enabled_(enabled) {}
  bool Enabled() const { return enabled_; }

  void Begin() {
    if (!enabled_) return;
    std::lock_guard lock(mutex_);
    const int64_t epoch = values_[kEpoch] + 1;
    values_.fill(0);
    values_[kEpoch] = epoch;
  }
  void Set(Field field, int64_t value) {
    if (!enabled_) return;
    std::lock_guard lock(mutex_);
    values_[field] = value;
  }
  void Add(Field field, int64_t value = 1) {
    if (!enabled_) return;
    std::lock_guard lock(mutex_);
    values_[field] += value;
  }

  // At most one complete sticky snapshot per sampler read, only when changed.
  // Doesn't occupy the timed-event ring and isn't lost before the first scene.
  int DrainChanged(int64_t* triples, int capacity) {
    if (!enabled_ || capacity < int(kFields)) return 0;
    std::lock_guard lock(mutex_);
    if (values_[kEpoch] == 0 || values_ == reported_) return 0;
    for (size_t i = 0; i < kFields; ++i) {
      triples[i * 3] = 0;    // These are states/counters, not timed events.
      triples[i * 3 + 1] = kBaseEvent + i;
      triples[i * 3 + 2] = values_[i];
    }
    reported_ = values_;
    return int(kFields);
  }

 private:
  const bool enabled_;
  std::mutex mutex_;
  std::array<int64_t, kFields> values_{};
  std::array<int64_t, kFields> reported_{};
};

// Recorder-owned. The set is bounded by the actual recipe cap. Only the
// diagnostic run observes binds, and only while an unmatched replay exists.
// Keys are live handles, not truncated CSV hashes. Failure to track must not
// change which pipeline is used or whether a draw succeeds.
template <typename Handle, size_t Limit>
class NativeReplayCoverage {
 public:
  bool Track(Handle handle) {
    if (ready_.size() == Limit) return false;
    try {
      ready_.insert(handle);
      return true;
    } catch (const std::bad_alloc&) {
      return false;
    }
  }
  bool ClaimReadyBind(Handle handle) {
    return !ready_.empty() && ready_.erase(handle) != 0;
  }

 private:
  std::unordered_set<Handle> ready_;
};

}  // namespace rex::graphics::gta4_native
