#pragma once

// Android-only. Borrow the presenter's instance, device and queue. The caller
// serializes Paint and swapchain retirement. Do not hold the queue while pacing.
#include "lsfg_paced.h"
#include "thor_lsfg_panel.h"
#include "thor_cycle.h"
#include "thor_original_guide.h"
#include "thor_pair_probe.h"
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <optional>
#include <rex/ui/vulkan/device.h>
#include <rex/ui/vulkan/instance.h>
#include "thor_present_meter.h"

namespace rex::ui::vulkan {
class ThorLsfg {
 public:
  static int64_t PhaseTime() {
    return phase_time_ns_.load(std::memory_order_relaxed);
  }

  static bool Requested() {
    const auto& control = thor_fg::Settings();
    if (control.Panel()) return control.Get().Wanted();
    // Standalone launchers can specify an initial mode only.
    const auto* resource = std::getenv("THOR_LSFG_RESOURCE");
    const auto* mode = std::getenv("THOR_LSFG_MODE");
    return resource && *resource && mode && mode[0] == '2' && !mode[1];
  }
  // LSFG samples the composed swapchain, after the presenter's guest scaling.
  // Keep all other sizes, including partially initialized surfaces, native.
  static constexpr bool Supported(VkExtent2D extent) {
    return (extent.width == 1280 && extent.height == 720) ||
           (extent.width == 960 && extent.height == 540);
  }

  static bool Compatible(const VulkanDevice* d, const VkSwapchainCreateInfoKHR& desc,
                         VkImageUsageFlags support, uint32_t family) {
    const auto& props = d->properties();
    return d->vulkan_instance()->api_version() >= VK_API_VERSION_1_2 &&
        props.apiVersion >= VK_API_VERSION_1_2 && props.timelineSemaphore &&
        props.shaderStorageImageExtendedFormats && d->queue_family_graphics_compute() == family &&
        Supported(desc.imageExtent) &&
        desc.imageFormat == VK_FORMAT_R8G8B8A8_UNORM && (support & kTransfer) == kTransfer &&
        Requested();
  }

  static constexpr VkImageUsageFlags kTransfer =
      VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

  class QueueGate {
   public:
    QueueGate(const VulkanDevice* d, uint32_t f) : device(d), family(f) { Flip(this, true); }
    VkQueue queue() const { return locked->queue(); }
    static void Flip(void* user, bool acquire) noexcept {
      auto& g = *static_cast<QueueGate*>(user);
      if (acquire) g.locked.emplace(g.device->AcquireQueue(g.family, 0));
      else g.locked.reset();
    }
   private:
    const VulkanDevice* device;
    uint32_t family;
    std::optional<VulkanDevice::Queue::Acquisition> locked;
  };

  bool Matches(thor_fg::Request request) const {
    return thor_fg::Request{applied_}.SameFlow(request);
  }
  // Must be called only with a swapchain actually created with transfer usage.
  bool Start(const VulkanDevice* d, uint32_t family, VkSwapchainKHR swapchain,
             VkExtent2D extent, const std::vector<VkImage>& images, uint64_t refresh_ns) {
    auto& control=thor_fg::Settings();
    const auto request=control.Get();
    if (engine_ || images.size() < 2 || !Supported(extent)) {
      control.Publish(request,thor_fg::Unsupported);
      return false;
    }
    if(control.Panel() && (!request.Wanted() || !request.Spacing(refresh_ns))) {
      control.Publish(request,thor_fg::Need120);
      return false;
    }
    refresh_ns_=refresh_ns;
    const auto* instance = d->vulkan_instance();
    const char* phase = std::getenv("THOR_PAIR_PHASE");
    phase_enabled_ = phase && phase[0]=='1' && !phase[1];
    const char* timing = std::getenv("THOR_PAIR_TIMING");
    timed_ = timing && timing[0]=='1' && !timing[1] && d->extensions().ext_GOOGLE_display_timing &&
             refresh_ns>=8100000 && refresh_ns<=8650000;
    if (!Requested()) return false;
    const auto* clock=std::getenv("THOR_PANEL_CLOCK");
    cycle_.Start(control.Panel() && timed_ && clock && clock[0]=='1' && !clock[1],refresh_ns);
    if (cycle_.Pending()) {
      // Only the 120 Hz panel needs display feedback. No event is logged.
      auto fn = reinterpret_cast<PFN_vkGetPastPresentationTimingGOOGLE>(
          instance->functions().vkGetDeviceProcAddr(d->device(),"vkGetPastPresentationTimingGOOGLE"));
      probe_.Configure("1",timed_,d->device(),swapchain,fn,refresh_ns,thor_pair_probe::Now());
      if (!probe_.Enabled()) cycle_.Finish();
    }
    // The calibrated clock is gated by the AYN Thor model and board.
    watch_ = cycle_.Pending() && probe_.policy == thor_pair_probe::Policy::Baseline;
    guide_.Reset();
    auto lock = d->AcquireQueue(family, 0);
    thor_lsfg_config c{instance->instance(), d->physical_device(), d->device(), lock.queue(),
        family, instance->functions().vkGetInstanceProcAddr, swapchain, extent,
        images.data(), uint32_t(images.size()), std::getenv("THOR_LSFG_RESOURCE"),
        d->properties().shaderFloat16};
    const auto create=[&](){
      if(request.Percent()==50 && !request.Quality())return thor_lsfg_create(&c);
      return thor_lsfg_create_profile(&c,request.Percent(),request.Quality());
    };
    engine_=create();
    if (!engine_ && c.fp16) {
      c.fp16 = false;
      engine_=create();
    }
    // Seed the optical flow history with two originals. The first raw
    // midpoint of the cold implementation can contain uninitialized motion.
    if (engine_) thor_lsfg_reset(engine_);
    spacing_ns_=Spacing(request);
    if(control.Panel()){
      applied_=request.Key();
      control.Publish(request,engine_?thor_fg::Seeding:thor_fg::Error);
    }
    return engine_ != nullptr;
  }

  void Stop(const VulkanDevice* d, uint32_t family) {
    auto& control=thor_fg::Settings();
    control.Publish(control.Get(),thor_fg::Pending);
    phase_time_ns_.store(0, std::memory_order_relaxed);
    thor_pair_interval_ns.store(0, std::memory_order_relaxed);
    if (engine_) {
      auto lock = d->AcquireQueue(family, 0);
      thor_lsfg_destroy(engine_);
      engine_ = nullptr;
    }
    guide_.Reset(); watch_ = false;
    probe_ = {};
    seen_ = last_ = 0;
    last_us_ = 0;
  }

  // true means the binary waits were consumed. Never present a second time.
  bool Present(QueueGate& lock, const VkPresentInfoKHR& info, uint64_t serial,
               VkExtent2D source, VkResult& result) {
    if (!engine_) return false;
    auto& control=thor_fg::Settings();
    const auto request=control.Get();
    if (control.Panel()) {
      // A flow change after image acquisition is handled on the next paint.
      // The current image still has to be presented once by the ordinary path.
      if (!request.Wanted() || !Matches(request)) { Clear(); return false; }
      if (request.Key()!=applied_) {
        Clear();
        spacing_ns_=Spacing(request);
        if (!spacing_ns_) { control.Publish(request,thor_fg::Need120); return false; }
        applied_=request.Key();
      }
    }
    const auto now = ThorPresentMeter::Us();
    // A repaint is still a duplicate after Clear has dropped flow history.
    // Keep a separate watermark for this presenter's swapchain lifetime.
    const bool fresh = serial > seen_;
    if (fresh) seen_ = serial;
    // Liberty has no 1000-frame title-screen transition. Start on the first
    // valid full-size game output and let the original two-frame warmup run.
    if (!Supported(source) || !fresh || info.pNext) {
      control.Publish(request,thor_fg::Waiting);
      Clear();
      return false;
    }
    // Never estimate motion across a source-resolution change. The runtime
    // dimensions remain those of the actual swapchain until it is recreated.
    if (last_ && (serial != last_+1 || now-last_us_ > request.GapUs() || now <= last_us_ ||
                  source.width != source_.width || source.height != source_.height)) Clear();
    uint32_t added = 0;
    bool consumed;
    const bool observe = watch_ && request.Lead() == 3;
    if (probe_.Enabled() && timed_ && !request.Fast() && !request.Low() &&
        (cycle_.Pending() || observe)) {
      thor_pair_probe::Capture pair{probe_.policy};
      pair.advance = observe && guide_.Request(serial,spacing_ns_);
      pair.offset = observe && !pair.advance ? guide_.Offset() : 0;
      pair.reuse = observe;
      {
        thor_pair_probe::Scope scope(&pair);
        consumed = thor_lsfg_present_tuned(engine_,lock.queue(),&info,spacing_ns_,&added,
            &result,QueueGate::Flip,&lock,true,request.Lead());
      }
      const auto invalid = probe_.invalid;
      const bool ok = consumed && added==1 && (result==VK_SUCCESS || result==VK_SUBOPTIMAL_KHR);
      probe_.Register(serial,pair,ok);
      if (!ok || probe_.invalid != invalid) guide_.Reset();
    } else {
      consumed = thor_lsfg_present_tuned(engine_, lock.queue(), &info,
          request.SubmitDelay(spacing_ns_), &added, &result, QueueGate::Flip,
          &lock, timed_ && !request.Low() && !request.Fast(),request.Lead());
    }
    if (!consumed) {
      Clear();
      control.Publish(request,thor_fg::Error);
      return false;
    }
    source_ = source;
    last_ = serial;
    last_us_ = now;
    const bool ok = result==VK_SUCCESS || result==VK_SUBOPTIMAL_KHR;
    thor_pair_interval_ns.store(ok ? spacing_ns_*2 : 0, std::memory_order_relaxed);
    if (control.Panel()) {
      const bool recover=result==VK_ERROR_OUT_OF_DATE_KHR || result==VK_ERROR_SURFACE_LOST_KHR;
      control.Publish(request,ok ? (added==1?thor_fg::Generating:thor_fg::Seeding)
                                 : (recover?thor_fg::Pending:thor_fg::Error));
    }
    if (phase_enabled_) {
      // The CP uses the same steady_clock. This is a CPU queue return,
      // never a display timestamp. Keep only intact paced pairs.
      const int64_t stamp = ok && added==1
          ? std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now().time_since_epoch()).count() : 0;
      phase_time_ns_.store(stamp, std::memory_order_relaxed);
    }
    // Accepted midpoint submissions only. The panel may display or drop them.
    if (ok && added == 1) {
      liberty_accepted_pairs.fetch_add(1, std::memory_order_relaxed);
    }
    return true;
  }

  void ReportTimings() {
    if (!probe_.Enabled() || (!cycle_.Pending() && !guide_.Tracking())) return;
    const bool calibrating = cycle_.Pending();
    probe_.Drain([&](const thor_pair_probe::Entry& e,const VkPastPresentationTimingGOOGLE& r){
      cycle_.Actual(r.actualPresentTime);
      guide_.Display(e.serial,e.mark.id,e.original,r.actualPresentTime,r.desiredPresentTime);
    });
    if (probe_.errors || (probe_.polls>=32 && !probe_.reported)) {
      guide_.Reset();
      watch_ = false;
    }
    if(calibrating){
      // End calibration after 32 bounded queries even when the presentation
      // engine supplies no usable feedback.
      if (probe_.polls>=32 || probe_.errors)cycle_.Finish();
      if(!cycle_.Pending()){
        const auto request=thor_fg::Settings().Get();
        if(request.Key()==applied_)spacing_ns_=Spacing(request);
      }
    }
  }

 private:
  thor_pair_probe::Journal probe_{};
  thor_fg::DisplayCycle cycle_{};
  thor_fg::OriginalGuide guide_{};
  bool watch_=false;
  uint64_t Spacing(const thor_fg::Request& request) const {
    return request.Spacing(request.Fast() || request.Low() ? refresh_ns_ : cycle_.Period());
  }
  // A single producer and one active presenter already share the pair cap.
  // This carries only an advisory timestamp, not dependent object state.
  inline static std::atomic<int64_t> phase_time_ns_{0};
  bool phase_enabled_ = false, timed_ = false;
  void Clear() {
    guide_.Reset();
    phase_time_ns_.store(0, std::memory_order_relaxed);
    thor_pair_interval_ns.store(0, std::memory_order_relaxed);
    if (last_) thor_lsfg_reset(engine_);
    last_ = 0;
    last_us_ = 0;
  }
  thor_lsfg* engine_{};
  uint64_t refresh_ns_=0, applied_=0;
  VkExtent2D source_{};
  uint64_t seen_ = 0;
  uint64_t spacing_ns_ = 16666667, last_ = 0;
  int64_t last_us_ = 0;
};
}  // namespace rex::ui::vulkan
