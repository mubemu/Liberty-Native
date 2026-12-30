#pragma once

#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <cstring>

namespace rex::ui::vulkan::thor_fg {
// The Java thread can request settings but can never touch Vulkan objects.
// The paint owner retires or reseeds them. A completion from an older
// revision cannot re-arm the producer limiter after a request changed.
enum Status : uint32_t {
  Off=0, Pending=1, Seeding=2, Generating=3, Missing=4,
  Unsupported=5, Need120=6, Error=7, Waiting=8
};
struct Request {
  uint64_t value{};
  static constexpr uint64_t kStatus=15, kOn=16, k60=32, kLow=64, kStrict=128;
  static constexpr uint64_t kQuality=4096, kRevision=8192, kOptions=kRevision-1;
  uint32_t Lead() const { return uint32_t(3-((value>>8)&3)); }
  uint32_t Percent() const { return 50+25*uint32_t((value>>10)&3); }
  bool Quality() const { return value&kQuality; }
  bool SameFlow(Request other) const { return ((value^other.value)&(kQuality|3072))==0; }
  Status State() const { return Status(value & kStatus); }
  uint64_t Key() const { return value & ~kStatus; }
  bool Enabled() const { return value & kOn; }
  bool Fast() const { return value & k60; }
  bool Low() const { return value & kLow; }
  bool Strict() const { return value & kStrict; }
  bool Wanted() const {
    return Enabled() && (State()==Pending || State()==Seeding ||
                         State()==Generating || State()==Waiting);
  }
  bool Running() const { return State()==Seeding || State()==Generating; }
  bool NeedsSwapchain(bool transfer, bool ready) const {
    return Wanted() ? !transfer || !ready : transfer || ready;
  }
  // No rounding to 120 from an unverified or 60 Hz surface.
  static constexpr bool Has120(uint64_t ns) { return ns>=8100000 && ns<=8650000; }
  uint64_t Spacing(uint64_t ns) const {
    if (Fast()) return Has120(ns) ? ns : 0;
    return Has120(ns) ? ns*2 : 16666667;
  }
  // Reduce only the generated-to-original submit delay, leaving the
  // original source cap and the 0.5 interpolation position unchanged.
  uint64_t SubmitDelay(uint64_t ns) const { return Low() && ns>1000000 ? ns-1000000 : ns; }
  int64_t GapUs() const { return Strict() ? (Fast()?35000:55000) : 90000; }
};

class Control {
  static bool Is(const char* k,const char* v) {
    const auto* s=std::getenv(k);
    return s && !std::strcmp(s,v);
  }
  static bool Resource() {
    const auto* s=std::getenv("THOR_LSFG_RESOURCE");
    return s && *s;
  }
  const bool panel_=Is("THOR_LSFG_PANEL","1");
  const bool resource_=Resource();
  std::atomic<uint64_t> word_{0};
 public:
  Control() {
    if (panel_) SetAdvanced(resource_ && !Is("THOR_LSFG_MODE","0"),Is("THOR_FRAME_LIMIT","60")?60:30,
                    Is("THOR_LSFG_PACING","1"),!Is("THOR_LSFG_HISTORY","0"),
                    Is("THOR_LSFG_LEAD","3")?3:Is("THOR_LSFG_LEAD","2")?2:1,
                    Is("THOR_LSFG_FLOW","75")?75:Is("THOR_LSFG_FLOW","50")?50:100,
                    !Is("THOR_LSFG_QUALITY","0"));
  }
  bool Panel() const { return panel_; }
  Request Get() const { return {word_.load(std::memory_order_acquire)}; }
  uint32_t Set(uint32_t enable,uint32_t source,uint32_t pacing,uint32_t history) {
    const auto old=Get();
    return SetAdvanced(enable,source,pacing,history,old.Lead(),old.Percent(),old.Quality());
  }
  uint32_t SetAdvanced(uint32_t enable,uint32_t source,uint32_t pacing,uint32_t history,
                       uint32_t lead,uint32_t percent,uint32_t quality) {
    if (!panel_ || enable>1 || (source!=30 && source!=60) || pacing>1 || history>1 ||
        lead<1 || lead>3 || (percent!=50 && percent!=75 && percent!=100) || quality>1) return 0;
    const uint64_t flags=(enable?Request::kOn:0) | (source==60?Request::k60:0) |
                         (pacing?Request::kLow:0) | (history?Request::kStrict:0) |
                         ((3u-lead)<<8) | (((percent-50)/25)<<10) | (quality?Request::kQuality:0);
    const Status state=enable ? (resource_?Pending:Missing) : Off;
    auto old=Get();
    for (;;) {
      if ((old.Key()&Request::kOptions)==flags && old.Key() && (old.Wanted() || !enable)) return 1;
      const auto next=((old.value+Request::kRevision)&~Request::kOptions) | flags | uint64_t(state);
      if (word_.compare_exchange_weak(old.value,next,std::memory_order_acq_rel,
                                     std::memory_order_acquire)) return state!=Missing;
    }
  }
  void Publish(Request current,Status state) {
    if (!panel_ || !current.Wanted() || current.State()==state) return;
    word_.compare_exchange_strong(current.value,current.Key()|uint64_t(state),
                                  std::memory_order_release,std::memory_order_relaxed);
  }
  int Limit(int original) const {
    if (!panel_) return original;
    const auto request=Get();
    if (!request.Fast()) return 30;
    // Keep the ordinary native launch untouched, including an uncapped
    // configuration. Override a 30 cap inherited from app startup.
    return request.Wanted() || original==30 ? 60 : original;
  }
  uint64_t Interval(uint64_t reported) const {
    if (!panel_) return reported;
    const auto request=Get();
    if (!request.Running()) return 0;
    if (request.Fast()) return reported>=16200000 && reported<=17300000 ? reported : 0;
    return reported>=32400000 && reported<=34600000 ? reported : 0;
  }
};
inline Control& Settings() {
  static Control settings;
  return settings;
}
} // namespace rex::ui::vulkan::thor_fg
