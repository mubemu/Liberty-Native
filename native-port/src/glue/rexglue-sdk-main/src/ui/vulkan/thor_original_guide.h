#pragma once
#include <cstdint>

namespace rex::ui::vulkan::thor_fg {
// One paint owner and swapchain. Input is accepted, matched presentation
// feedback from the journal. One source cycle must be four panel ticks.
class OriginalGuide {
  using Q = uint64_t;
  Q step_{}, floor_{}, serial_{}, midpoint_{}, original_{};
  Q desired_{}, candidate_{}, previous_{}, offset_{}, pending_{};
  uint32_t id_{};
  bool early_{};
  bool Near(Q delta, Q reference) const {
    return delta >= reference - step_/16 && delta <= reference + step_/16;
  }
  void Drop() {
    early_ = false;
    pending_ = candidate_ = previous_ = 0;
  }
 public:
  void Reset() { *this = {}; }
  bool Tracking() const { return step_ != 0; }
  Q Offset() const { return offset_; }
  bool Request(Q serial, Q step) {
    if (!serial || step < 16200000 || step > 17300000) { Reset(); return false; }
    if (step != step_ || serial < floor_ || serial <= serial_ ||
        (serial_ ? serial - serial_ > 8 : offset_ && serial - floor_ > 8)) {
      Reset();
      step_ = step;
      floor_ = serial;
    } else if (pending_ != offset_) {
      // A policy switch invalidates all outstanding feedback for the old phase.
      const auto next = pending_;
      Reset();
      step_ = step;
      floor_ = serial;
      offset_ = pending_ = next;
    }
    return early_;
  }
  void Display(Q serial, uint32_t id, bool original, Q stamp, Q desired = 0) {
    if (!step_ || serial < floor_) return;
    const auto tick = step_/2;
    if (original) {
      if (serial != serial_ || !id_ || !id || id-1 != id_ || original_ || stamp <= midpoint_) {
        Drop();
        original_ = 0;
        return;
      }
      original_ = stamp;
      const auto gap = stamp - midpoint_;
      candidate_ = 0;
      if (Near(gap,tick)) {
        // Place the common target between the current original's display
        // slot and the midpoint's lateness. Leave at least 900 us either side.
        if (!offset_ && !early_ && desired_ && desired > desired_ &&
            desired-desired_ == step_ && desired <= stamp && desired_ <= midpoint_) {
          const auto late = stamp-desired;
          const auto delta = late < tick/2 ? late+tick/2 : tick;
          if (late <= delta-900000 && midpoint_-desired_ >= delta+900000)
            candidate_ = delta;
        }
        early_ = false;
      } else if (!Near(gap,step_)) {
        if (offset_ || !Near(gap,step_+tick)) Drop();
      }
      // A feedback batch can end with an original and no next midpoint.
      // Do not carry an earlier proposal past contrary or unusable evidence.
      if (!offset_ && pending_ && (!candidate_ || candidate_ > pending_+tick/4 ||
          pending_ > candidate_+tick/4)) pending_ = 0;
      return;
    }
    const bool adjacent = original_ && serial > serial_ && serial-serial_ == 1 &&
        id > id_ && id-id_ == 2 && stamp > original_ && Near(stamp-midpoint_,2*step_);
    if (!adjacent) {
      if (serial_) Drop();
    } else if (Near(original_-midpoint_,tick) && Near(stamp-original_,step_+tick)) {
      // Two complete, compatible 1T/3T observations before a phase change.
      // Give up on an ineffective shift after two further inverse cycles.
      early_ = false;
      if (offset_) {
        if (previous_) Drop();
        else previous_ = offset_;
      } else {
        if (candidate_ && previous_ && candidate_ <= previous_+tick/4 &&
            previous_ <= candidate_+tick/4) pending_ = candidate_;
        previous_ = candidate_;
      }
    } else if (Near(original_-midpoint_,step_+tick) && Near(stamp-original_,tick)) {
      Drop();
      early_ = !offset_;
    } else if (Near(original_-midpoint_,step_) && Near(stamp-original_,step_)) {
      previous_ = 0;
      pending_ = offset_ && pending_ ? offset_ : 0;
    } else Drop();
    midpoint_ = stamp;
    desired_ = desired;
    original_ = 0;
    serial_ = serial;
    id_ = id;
  }
};
} // namespace rex::ui::vulkan::thor_fg
