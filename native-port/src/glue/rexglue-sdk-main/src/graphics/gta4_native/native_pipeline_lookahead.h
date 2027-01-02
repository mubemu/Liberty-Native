#pragma once

namespace rex::graphics::gta4_native {

// SnapshotPipeline can return the same object for consecutive draws even
// when their fixed-function states differ. This is only a scan filter. The
// recorder resolves targets and uses its normal exact key on every offer.
class NativePipelineLookahead {
 public:
  constexpr bool Consider(const void* snapshot, unsigned long long fixed, unsigned kind) {
    if (!snapshot || (snapshot == snapshot_ && fixed == fixed_ && kind == kind_)) return false;
    snapshot_ = snapshot;
    fixed_ = fixed;
    kind_ = kind;
    return true;
  }

 private:
  const void* snapshot_ = nullptr;
  unsigned long long fixed_ = 0;
  unsigned kind_ = 0;
};

}  // namespace rex::graphics::gta4_native
