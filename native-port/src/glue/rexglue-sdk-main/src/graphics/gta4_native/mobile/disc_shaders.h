#pragma once
#include <cstdint>
#include <cstddef>
#include <vector>

struct ShaderCacheEntry {
  uint64_t hash;
  uint32_t usedTextureMask, specConstantsMask;
  char filename[80];
};
inline constexpr ShaderCacheEntry g_shaderCacheEntries[] = {
#include "interfaces.inc"
};
inline constexpr size_t g_shaderCacheEntryCount = std::size(g_shaderCacheEntries);
static_assert([]{
  for (size_t i=1;i<g_shaderCacheEntryCount;++i)
    if (g_shaderCacheEntries[i-1].hash>=g_shaderCacheEntries[i].hash) return false;
  return true;
}());

namespace ln {
bool QueueShader(const void* data, size_t size);
bool GetShader(const ShaderCacheEntry&, std::vector<uint32_t>& early, std::vector<uint32_t>& late);
}
