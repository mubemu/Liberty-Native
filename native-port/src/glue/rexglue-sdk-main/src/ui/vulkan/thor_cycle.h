#pragma once
#include <algorithm>
#include <array>
#include <cstdint>

namespace rex::ui::vulkan::thor_fg {
// Private 120 Hz Thor profile only. Android may report exactly 120 Hz for
// a newly attached surface before the first measured refresh is available.
// Use the period measured on this panel across independent gate sessions
// only for that provisional value. Prefer consistent feedback from this
// swapchain as soon as the driver provides it.
class DisplayCycle {
  uint64_t cycle_=0, previous_=0;
  std::array<uint64_t,24> samples_{};
  unsigned n_=0;
  bool pending_=false;
 public:
  void Start(bool thor,uint64_t reported) {
    cycle_=reported;
    previous_=0;
    n_=0;
    pending_=thor && reported>=8100000 && reported<=8650000;
    if (pending_ && reported==8333333) cycle_=8424000;
  }
  bool Pending() const {return pending_;}
  uint64_t Period() const {return cycle_;}
  unsigned Samples() const {return n_;}
  void Finish(){pending_=false;}
  // Only matched, successful present IDs on this swapchain may enter.
  // Each gap may span one to four panel ticks. Reject doubled timestamps,
  // backwards samples and panel mode changes.
  void Actual(uint64_t ns) {
    if (!pending_ || !ns || ns<=previous_) return;
    auto before=previous_;
    previous_=ns;
    if (!before || ns-before>34600000) return;
    auto gap=ns-before;
    const uint64_t ticks=(gap+cycle_/2)/cycle_;
    if (!ticks || ticks>4) return;
    const auto period=(gap+ticks/2)/ticks;
    if (period<8100000 || period>8650000) return;
    samples_[n_++]=period;
    if(n_<samples_.size())return;
    std::sort(samples_.begin(),samples_.end());
    auto middle=(samples_[11]+samples_[12])/2;
    if(samples_[19]-samples_[4]<=16000 && (middle>cycle_+3000 || middle+3000<cycle_))
      cycle_=middle;
    Finish();
  }
};
}  // namespace rex::ui::vulkan::thor_fg
