#pragma once

namespace rex::graphics::gta4_native {

// Renderer feedback only. The guest owns the base scale, model selection,
// streaming requests and collision. No world state can be inferred from FPS.
struct NativeDrawDistance {
  double factor = 1.0;
  double published = 1.0;
  double interval_ms = 33.3;
  unsigned long long last_tick = 0;
  unsigned window_frames = 0;
  double window_ms = 0.0;
  double fps[3] = {30.0, 30.0, 30.0};
  unsigned windows_since_drop = 1000;

  // The cvar is formatted to three decimal places. Allow rounding and float
  // storage error, but leave a replacement from another writer alone.
  constexpr bool OwnsReduction(double observed) const {
    return published < 1.0 && observed >= published - 0.000501 &&
           observed <= published + 0.000501;
  }

  constexpr bool NeedsPublication() const {
    const double delta = factor - published;
    return delta >= 0.0099 || delta <= -0.0099 || (factor == 1.0 && published != 1.0);
  }

  constexpr void Reset() { *this = NativeDrawDistance{}; }

  // Invalidate observations only: the configured distance and last published
  // factor still belong to this session. Unfilled history uses zero FPS.
  constexpr void ResetEvidence(unsigned long long anchor) {
    last_tick = anchor;
    interval_ms = 0.0;
    window_frames = 0;
    window_ms = 0.0;
    fps[0] = fps[1] = fps[2] = 0.0;
  }

  // Duplicate timestamps are ignored without losing good observations.
  // A clock discontinuity or long pause cannot count towards adaptation.
  constexpr bool Sample(unsigned long long now, unsigned long long frequency, double minimum,
                        bool* discontinuity = nullptr) {
    if (discontinuity) *discontinuity = false;
    const auto last = last_tick;
    if (!frequency || now < last ||
        (last && double(now - last) * 1000.0 / double(frequency) > 250.0)) {
      ResetEvidence(frequency ? now : 0);
      if (discontinuity) *discontinuity = true;
      return false;
    }
    if (!last || now == last) {
      last_tick = now;
      return false;
    }
    last_tick = now;
    const double elapsed = double(now - last) * 1000.0 / double(frequency);
    const double dt = elapsed < 100.0 ? elapsed : 100.0;
    interval_ms = interval_ms ? interval_ms * 0.9 + dt * 0.1 : dt;
    ++window_frames;
    window_ms += dt;
    if (window_ms >= 1000.0) {
      fps[2] = fps[1];
      fps[1] = fps[0];
      fps[0] = window_frames * 1000.0 / window_ms;
      window_frames = 0;
      window_ms = 0.0;
      ++windows_since_drop;
      if (fps[1] > 0.0 && fps[0] < 27.0 && fps[1] < 27.0) {
        if (windows_since_drop >= 2) {
          factor -= 0.05;
          windows_since_drop = 0;
        }
      } else if (fps[2] > 0.0 && windows_since_drop >= 10 &&
                 (fps[0] + fps[1] + fps[2]) / 3.0 >= 28.5) {
        factor += 0.02;
      }
    }
    if (factor < minimum) factor = minimum;
    if (factor > 1.0) factor = 1.0;
    return true;
  }
};

}  // namespace rex::graphics::gta4_native
