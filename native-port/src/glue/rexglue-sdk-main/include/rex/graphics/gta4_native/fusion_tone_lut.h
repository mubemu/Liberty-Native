#pragma once
#include <array>
#include <cstdint>
namespace rex::graphics::gta4_native {
inline const std::array<uint32_t, 32768> kFusionToneLut = [] {
  std::array<uint32_t, 32768> out{};
  for (unsigned i=0; i<out.size(); ++i) {
    auto channel = [](unsigned n) { return ((n & 31u) * 255 + 15) / 31; };
    out[i] = 0xff000000u | channel(i >> 10) | (channel(i >> 5) << 8) | (channel(i) << 16);
  }
  return out;
}();
}
