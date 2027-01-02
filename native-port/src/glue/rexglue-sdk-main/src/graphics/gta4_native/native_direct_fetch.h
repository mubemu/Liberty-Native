#pragma once
#include <cstdint>

namespace rex::graphics::gta4_native {
// In the single-sample shader a 1x guest grid maps every pixel to itself.
// Restrict this to the tested RGBA8 path. Never bypass a filter or average.
template<class Constants>
constexpr bool NativeDirectResolve(const Constants& c, bool single_rgba8,
                                   bool ordinary_pass, bool enabled) {
  return enabled && single_rgba8 && ordinary_pass && !c.mode && !c.flags &&
         !c.source_guest_sample_type && !c.requested_guest_sample_type &&
         !c.physical_source_sample_type && !c.physical_destination_sample_type &&
         !c.destination_guest_sample_type && c.sample_select == 0 &&
         c.source_width && c.source_height &&
         c.source_width == c.destination_width &&
         c.source_height == c.destination_height;
}
}
