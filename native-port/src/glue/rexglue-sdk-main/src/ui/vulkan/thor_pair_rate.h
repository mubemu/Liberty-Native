#pragma once
#include <cstdint>
#include <limits>
namespace rex::graphics::thor_pair {
// A producer cap only for the 2x paced output. Never retime a guest timer or
// advertise a different video mode. All waits happen before processing a swap
// packet, with no Vulkan device, queue or paint lock held by the producer.
struct Pacer {
  int64_t previous = 0;
  uint64_t interval = 0;
  int64_t prior_pair = 0;
  void Cancel() { previous=0; interval=0; prior_pair=0; }

  // Trim the existing deadline only if consecutive original returns show
  // the producer running slightly ahead of the paired presenter. Gaps,
  // transitions, stale feedback and unrelated phases leave the cap intact.
  static int64_t PhaseTrim(int64_t ns, int64_t previous, int64_t now,
                           int64_t receipt, int64_t prior) {
    if (ns < 32400000 || ns > 34600000 || previous <= 0 || now < previous ||
        prior <= 0 || receipt <= prior || receipt > now || now-receipt >= ns ||
        receipt-prior < ns-4000000 || receipt-prior > ns+4000000) return 0;
    int64_t phase = previous-receipt;
    // At a very early arrival the newest pair may still be in flight.
    if (phase >= ns-6000000 && phase < ns) phase -= ns;
    // Keep a half-millisecond lead instead of delaying an on-time producer.
    constexpr int64_t target = -500000;
    if (phase < -6000000 || phase >= target) return 0;
    const auto trim = (target-phase)/4;
    return trim > 250000 ? 250000 : trim;
  }

  template <class Now, class Wait>
  bool Pace(uint64_t ns, Now&& now, Wait&& wait, int64_t receipt=0, bool source60=false, bool timed=false) {
    const bool valid=source60 ? (ns>=16200000 && ns<=17300000) : (ns>=32400000 && ns<=34600000);
    if (!valid) { Cancel(); return false; }
    auto t=now();
    const auto prior = prior_pair;
    prior_pair = 0;
    if (interval==ns && previous>0 && t>=previous &&
        previous<=std::numeric_limits<int64_t>::max()-int64_t(ns)) {
      const auto next=previous+int64_t(ns);
      if (t<next) {
        int64_t trim = 0;
        const bool hold_phase=timed && !source60 && receipt>0 && receipt<=t && t-receipt<int64_t(ns);
        if (!hold_phase && receipt>0 && next-t>500000 &&
            next<=std::numeric_limits<int64_t>::max()-250000) {
          trim = PhaseTrim(int64_t(ns),previous,t,receipt,prior);
        }
        wait(next+trim);
        t=now();
        if (t >= next && t-next <= 4000000) prior_pair = receipt;
        // Do not turn each small wake-up delay into permanent phase error.
        // Re-anchor on actual time after a stall or a missing pair.
        if (hold_phase && t>=next && t-next<=500000) t=next;
      }
    }
    // The next anchor is bounded. A stall can never cause a
    // burst of catch-up frames or a second wait in this same packet.
    previous=t;
    interval=ns;
    return true;
  }
};
}  // namespace rex::graphics::thor_pair
