// Liberty Android bridge ABI based on the ReXGlue codegen init_h template.
// Only external names needed by the port hooks are declared here.
#pragma once

//=============================================================================
// Project Configuration
//=============================================================================

#define REX_CONFIG_H_INCLUDED

#define REX_CONFIG_CTR_AS_LOCAL
#define REX_CONFIG_XER_AS_LOCAL
#define REX_CONFIG_CR_AS_LOCAL
#define REX_CONFIG_NON_VOLATILE_AS_LOCAL

#define REX_IMAGE_BASE 0x82000000ull
#define REX_IMAGE_SIZE 0x1300000ull
#define REX_CODE_BASE 0x82140000ull
#define REX_CODE_SIZE 0x94635Cull
#define REX_THUNK_RESERVE_SIZE 0x10000ull

#define REXCRT_HEAP 0

//=============================================================================
// SDK Headers
//=============================================================================

#include <rex/ppc.h>
#include <rex/image_info.h>
#include <rex/logging.h>
#include <rex/chrono/clock.h>
#include <rex/perf/counter.h>
#include <rex/thread/mutex.h>
#include <rex/system/mmio_handler.h>

#include <atomic>
#include <cassert>
#include <csetjmp>
#include <cstdlib>
#include <stdexcept>
#include <string_view>
#include <unordered_map>

//=============================================================================
// Image Info
//=============================================================================

extern const rex::PPCImageInfo PPCImageConfig;
extern PPCFuncMapping PPCFuncMappings[];

//=============================================================================
// Function Definition Macros
//=============================================================================

#define DECLARE_REX_FUNC(name) \
  REX_EXTERN(name);            \
  REX_EXTERN(__imp__##name)

#if defined(__APPLE__)
#define DEFINE_REX_FUNC(name)                                                       \
  extern "C" void __imp__##name(PPCContext& __restrict, uint8_t*);                  \
  __attribute__((weak, noinline)) extern "C" void name(                             \
      [[maybe_unused]] PPCContext& __restrict ctx, uint8_t* base) {                 \
    __imp__##name(ctx, base);                                                       \
  }                                                                                 \
  extern "C" void __imp__##name([[maybe_unused]] PPCContext& __restrict ctx, uint8_t* base)
#else
#define DEFINE_REX_FUNC(name)                                  \
  __attribute__((alias("__imp__" #name))) REX_WEAK_FUNC(name); \
  REX_EXTERN(__imp__##name)
#endif

//=============================================================================
// Function Prologue
//=============================================================================

#if defined(REXGLUE_PROFILE_GUEST_FUNCTIONS) && defined(REXGLUE_ENABLE_PROFILING)
#include <tracy/Tracy.hpp>
#if defined(__clang__)
#define REX_FUNC_PROLOGUE()                     \
  __builtin_assume(((size_t)base & 0x1F) == 0); \
  ZoneNamedN(___tracy_guest_zone, __func__, true)
#elif defined(__GNUC__)
#define REX_FUNC_PROLOGUE()         \
  do {                              \
    if (((size_t)base & 0x1F) != 0) \
      __builtin_unreachable();      \
  } while (0);                      \
  ZoneNamedN(___tracy_guest_zone, __func__, true)
#else
#define REX_FUNC_PROLOGUE() ZoneNamedN(___tracy_guest_zone, __func__, true)
#endif
#else
#if defined(__clang__)
#define REX_FUNC_PROLOGUE() __builtin_assume(((size_t)base & 0x1F) == 0)
#elif defined(__GNUC__)
#define REX_FUNC_PROLOGUE()         \
  do {                              \
    if (((size_t)base & 0x1F) != 0) \
      __builtin_unreachable();      \
  } while (0)
#else
#define REX_FUNC_PROLOGUE() ((void)0)
#endif
#endif

//=============================================================================
// Vector Multiply-Add
//=============================================================================

// vmaddfp (a*b + c) and vnmsubfp (-(a*b - c)). The console's VMX fuses them
// (one rounding); the default keeps the historical two-rounding form. Define
// REX_FUSED_VMADDFP for the fused form (fmla on AArch64).
#if defined(REX_FUSED_VMADDFP)
#include <simde/x86/fma.h>
#define REX_VMADDFP(a, b, c) simde_mm_fmadd_ps((a), (b), (c))
// c - a*b in one rounding (fmls); simde's fmsub is not fused.
#define REX_VNMSUBFP(a, b, c) simde_mm_fnmadd_ps((a), (b), (c))
#else
#define REX_VMADDFP(a, b, c) simde_mm_add_ps(simde_mm_mul_ps((a), (b)), (c))
#define REX_VNMSUBFP(a, b, c)                                     \
  simde_mm_xor_ps(simde_mm_sub_ps(simde_mm_mul_ps((a), (b)), (c)), \
                  simde_mm_castsi128_ps(simde_mm_set1_epi32(int(0x80000000))))
#endif

//=============================================================================
// Memory Barriers
//=============================================================================

// sync/eieio are full barriers, lwsync orders everything but store-to-load,
// isync completes earlier loads before later ones. x86-64 needs no instruction
// for any of them; AArch64 does.
#if defined(__aarch64__) || defined(_M_ARM64)
#define REX_PPC_SYNC() __atomic_thread_fence(__ATOMIC_SEQ_CST)
#define REX_PPC_LWSYNC() __atomic_thread_fence(__ATOMIC_ACQ_REL)
#define REX_PPC_EIEIO() __atomic_thread_fence(__ATOMIC_SEQ_CST)
#define REX_PPC_ISYNC() __atomic_thread_fence(__ATOMIC_ACQUIRE)
#else
#define REX_PPC_SYNC() ((void)0)
#define REX_PPC_LWSYNC() ((void)0)
#define REX_PPC_EIEIO() ((void)0)
#define REX_PPC_ISYNC() ((void)0)
#endif

//=============================================================================
// Memory Access
//=============================================================================

#if REX_PLATFORM_WIN32 || REX_PLATFORM_MAC
#define REX_PHYS_HOST_OFFSET(addr) (((u32)(addr) >= 0xE0000000u) ? 0x1000u : 0u)
#else
#define REX_PHYS_HOST_OFFSET(addr) 0u
#endif

#define REX_RAW_ADDR(x) (base + (u32)(x) + REX_PHYS_HOST_OFFSET(x))

#define REX_LOAD_U8(x) (*(volatile u8*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)))
#define REX_LOAD_U16(x) __builtin_bswap16(*(volatile u16*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)))
#define REX_LOAD_U32(x) __builtin_bswap32(*(volatile u32*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)))
#define REX_LOAD_U64(x) __builtin_bswap64(*(volatile u64*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)))
#define REX_LOAD_STRING(x, len) \
  std::string_view(reinterpret_cast<const char*>(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)), (len))

#define REX_STORE_U8(x, y)  (*(volatile u8*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)) = (y))
#define REX_STORE_U16(x, y) (*(volatile u16*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)) = __builtin_bswap16(y))
#define REX_STORE_U32(x, y) (*(volatile u32*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)) = __builtin_bswap32(y))
#define REX_STORE_U64(x, y) (*(volatile u64*)(base + (u32)(x) + REX_PHYS_HOST_OFFSET(x)) = __builtin_bswap64(y))

#define REX_MEMORY_SIZE 0x100000000ull

//=============================================================================
// MMIO
//=============================================================================

#define REX_IS_MMIO_ADDR(addr) ((addr) >= 0x7F000000u && (addr) < 0x80000000u)

#define REX_MM_STORE_U8(addr, val)                                                         \
  do {                                                                                     \
    u32 _mmio_addr = (addr);                                                               \
    if (REX_IS_MMIO_ADDR(_mmio_addr)) {                                                    \
      rex::runtime::MMIOHandler::global_handler()->CheckStore(_mmio_addr,                  \
                                                              static_cast<u32>(val));      \
    } else {                                                                               \
      *(volatile u8*)(base + _mmio_addr + REX_PHYS_HOST_OFFSET(_mmio_addr)) = (val);       \
    }                                                                                      \
  } while (0)

#define REX_MM_STORE_U16(addr, val)                                                        \
  do {                                                                                     \
    u32 _mmio_addr = (addr);                                                               \
    if (REX_IS_MMIO_ADDR(_mmio_addr)) {                                                    \
      rex::runtime::MMIOHandler::global_handler()->CheckStore(_mmio_addr,                  \
                                                              static_cast<u32>(val));      \
    } else {                                                                               \
      *(volatile u16*)(base + _mmio_addr + REX_PHYS_HOST_OFFSET(_mmio_addr)) =             \
          __builtin_bswap16(val);                                                          \
    }                                                                                      \
  } while (0)

#define REX_MM_STORE_U32(addr, val)                                                        \
  do {                                                                                     \
    u32 _mmio_addr = (addr);                                                               \
    if (REX_IS_MMIO_ADDR(_mmio_addr)) {                                                    \
      rex::runtime::MMIOHandler::global_handler()->CheckStore(_mmio_addr,                  \
                                                              static_cast<u32>(val));      \
    } else {                                                                               \
      *(volatile u32*)(base + _mmio_addr + REX_PHYS_HOST_OFFSET(_mmio_addr)) =             \
          __builtin_bswap32(val);                                                          \
    }                                                                                      \
  } while (0)

#define REX_MM_STORE_U64(addr, val)                                                               \
  do {                                                                                            \
    u32 _mmio_addr = (addr);                                                                      \
    if (REX_IS_MMIO_ADDR(_mmio_addr)) {                                                           \
      u64 _v64 = static_cast<u64>(val);                                                           \
      rex::runtime::MMIOHandler::global_handler()->CheckStore(_mmio_addr,                         \
                                                              static_cast<u32>(_v64 >> 32));      \
      rex::runtime::MMIOHandler::global_handler()->CheckStore(_mmio_addr + 4,                     \
                                                              static_cast<u32>(_v64));            \
    } else {                                                                                      \
      *(volatile u64*)(base + _mmio_addr + REX_PHYS_HOST_OFFSET(_mmio_addr)) =                    \
          __builtin_bswap64(val);                                                                 \
    }                                                                                             \
  } while (0)

#define REX_MM_LOAD_U8(addr)                                           \
  (REX_IS_MMIO_ADDR(addr) ? ({                                         \
    u32 _v;                                                            \
    rex::runtime::MMIOHandler::global_handler()->CheckLoad(addr, &_v); \
    static_cast<u8>(_v);                                               \
  })                                                                   \
                          : *(volatile u8*)(base + (addr) + REX_PHYS_HOST_OFFSET(addr)))

#define REX_MM_LOAD_U16(addr)                                                 \
  (REX_IS_MMIO_ADDR(addr)                                                     \
       ? ({                                                                   \
           u32 _v;                                                            \
           rex::runtime::MMIOHandler::global_handler()->CheckLoad(addr, &_v); \
           static_cast<u16>(_v);                                              \
         })                                                                   \
       : __builtin_bswap16(*(volatile u16*)(base + (addr) + REX_PHYS_HOST_OFFSET(addr))))

#define REX_MM_LOAD_U32(addr)                                                 \
  (REX_IS_MMIO_ADDR(addr)                                                     \
       ? ({                                                                   \
           u32 _v;                                                            \
           rex::runtime::MMIOHandler::global_handler()->CheckLoad(addr, &_v); \
           _v;                                                                \
         })                                                                   \
       : __builtin_bswap32(*(volatile u32*)(base + (addr) + REX_PHYS_HOST_OFFSET(addr))))

#define REX_MM_LOAD_U64(addr)                                                        \
  (REX_IS_MMIO_ADDR(addr)                                                            \
       ? ({                                                                          \
           u32 _hi, _lo;                                                             \
           rex::runtime::MMIOHandler::global_handler()->CheckLoad(addr, &_hi);       \
           rex::runtime::MMIOHandler::global_handler()->CheckLoad((addr) + 4, &_lo); \
           (static_cast<u64>(_hi) << 32) | _lo;                                      \
         })                                                                          \
       : __builtin_bswap64(*(volatile u64*)(base + (addr) + REX_PHYS_HOST_OFFSET(addr))))

//=============================================================================
// Function Dispatch
//=============================================================================

#define REX_CALL_FUNC(x) x(ctx, base)

//=============================================================================
// Indirect Call Dispatch
//
// REX_LOOKUP_FUNC indexes into the per-module dispatch table at
// IMAGE_BASE + IMAGE_SIZE. REX_CALL_INDIRECT_FUNC bounds-checks the target
// against the caller's [REX_CODE_BASE, REX_CODE_BASE + REX_CODE_SIZE +
// REX_THUNK_RESERVE_SIZE) range; out-of-bounds targets and in-bounds
// unregistered slots fall back to rex::runtime::ResolveIndirectFunction,
// which queries the global FunctionDispatcher across every loaded module.
//=============================================================================

#ifdef REXGLUE_ENABLE_PROFILING
#include <rex/perf/counter.h>
#define REX_PROFILE_INDIRECT_DISPATCH() PROFILE_FUNCTION_DISPATCHED()
#else
#define REX_PROFILE_INDIRECT_DISPATCH()
#endif

#define REX_LOOKUP_FUNC(x, y) \
  (*(PPCFunc**)(x + REX_IMAGE_BASE + REX_IMAGE_SIZE + (u64(u32(y) - REX_CODE_BASE) * 2)))

#define REX_CALL_INDIRECT_FUNC(x)                                                          \
  do {                                                                                     \
    REX_PROFILE_INDIRECT_DISPATCH();                                                       \
    uint32_t rex_indirect_target_ = (uint32_t)(x);                                         \
    PPCFunc* rex_indirect_func_;                                                           \
    if ((uint32_t)(rex_indirect_target_ - REX_CODE_BASE) <                                 \
        REX_CODE_SIZE + REX_THUNK_RESERVE_SIZE) [[likely]] {                               \
      rex_indirect_func_ = REX_LOOKUP_FUNC(base, rex_indirect_target_);                    \
    } else {                                                                               \
      rex_indirect_func_ = nullptr;                                                        \
    }                                                                                      \
    if (!rex_indirect_func_) [[unlikely]] {                                                \
      ctx.last_indirect_target = rex_indirect_target_;                                     \
      rex_indirect_func_ = rex::runtime::ResolveIndirectFunction(rex_indirect_target_);    \
    }                                                                                      \
    rex_indirect_func_(ctx, base);                                                         \
  } while (0)


//=============================================================================
// Flush Mode
//=============================================================================

#define REX_SET_FLUSH_MODE(enable) \
  do { if (enable) ctx.fpscr.enableFlushMode(); else ctx.fpscr.disableFlushMode(); } while (0)

//=============================================================================
// Misc
//=============================================================================

#define REX_UNIMPLEMENTED(addr, opcode) \
  throw std::runtime_error("Unimplemented PPC instruction: " opcode)

#define REX_QUERY_TIMEBASE() rex::chrono::Clock::QueryGuestTickCount()

//=============================================================================
// Setjmp/Longjmp
//=============================================================================

inline std::unordered_map<u32, jmp_buf>& get_jmp_buf_map() {
  static thread_local std::unordered_map<u32, jmp_buf> map;
  return map;
}

#define ppc_setjmp(guest_buf_addr) (setjmp(::get_jmp_buf_map()[(guest_buf_addr)]))

[[noreturn]] inline void ppc_longjmp(u32 guest_buf_addr, int val) {
  auto& map = get_jmp_buf_map();
  auto it = map.find(guest_buf_addr);
  if (it != map.end()) {
    longjmp(it->second, val);
  }
  std::abort();
}

//=============================================================================
// Trap Handling
//=============================================================================

inline void ppc_trap(PPCContext& ctx, u8* base, u16 trap_type) {
  switch (trap_type) {
    case 20:
    case 26: {
      auto str = REX_LOAD_STRING(ctx.r3.u32, ctx.r4.u16);
      REXCPU_DEBUG("(service trap) {}", str);
      break;
    }
    case 0:
    case 22:
      REXCPU_WARN("tw/td trap hit (type {})", trap_type);
      break;
    case 25:
      break;
    default:
      REXCPU_WARN("Unknown trap type {}", trap_type);
      break;
  }
}

//=============================================================================
// Interrupt Locks
//=============================================================================

// Interrupt-disabled depth of the calling thread. The count under the global
// lock is non-zero exactly when the caller holds the lock, so mfmsr reads this
// instead of taking the lock: guest sections are a few instructions
// (mfmsr/mtmsrd around lwarx/stwcx.), and the extra lock round trip doubled
// their contention.
inline thread_local i32 ppc_global_lock_depth_ = 0;

#define REX_CHECK_GLOBAL_LOCK() (ppc_global_lock_depth_ ? u64{0} : u64{0x8000})

#define REX_ENTER_GLOBAL_LOCK()                          \
  do {                                                   \
    rex::thread::global_critical_region::LockSpinning(); \
    ++ppc_global_lock_depth_;                            \
  } while (0)

#define REX_LEAVE_GLOBAL_LOCK()                                                             \
  do {                                                                                      \
    assert(ppc_global_lock_depth_ >= 1 && "LeaveGlobalLock called without EnterGlobalLock"); \
    --ppc_global_lock_depth_;                                                               \
    rex::thread::global_critical_region::mutex().unlock();                                  \
  } while (0)

//=============================================================================
// Function Declarations
//=============================================================================

DECLARE_REX_FUNC(CCommandBuffer_Destroy);
DECLARE_REX_FUNC(D3DResource_Release);
DECLARE_REX_FUNC(D3D_MemAllocAligned);
DECLARE_REX_FUNC(ReadFile);
DECLARE_REX_FUNC(__imp__ExGetXConfigSetting);
DECLARE_REX_FUNC(__imp__MmQueryAddressProtect);
DECLARE_REX_FUNC(__imp__RtlInitializeCriticalSection);
DECLARE_REX_FUNC(__restgprlr_28);
DECLARE_REX_FUNC(sub_82140660);
DECLARE_REX_FUNC(sub_82140698);
DECLARE_REX_FUNC(sub_82141F00);
DECLARE_REX_FUNC(sub_82142230);
DECLARE_REX_FUNC(sub_82142F90);
DECLARE_REX_FUNC(sub_82143C88);
DECLARE_REX_FUNC(sub_82143DC8);
DECLARE_REX_FUNC(sub_82144188);
DECLARE_REX_FUNC(sub_82144708);
DECLARE_REX_FUNC(sub_82144800);
DECLARE_REX_FUNC(sub_82145420);
DECLARE_REX_FUNC(sub_82145770);
DECLARE_REX_FUNC(sub_82145968);
DECLARE_REX_FUNC(sub_82146790);
DECLARE_REX_FUNC(sub_82146BE8);
DECLARE_REX_FUNC(sub_82146E98);
DECLARE_REX_FUNC(sub_82149DF0);
DECLARE_REX_FUNC(sub_8214B640);
DECLARE_REX_FUNC(sub_82151B40);
DECLARE_REX_FUNC(sub_82155680);
DECLARE_REX_FUNC(sub_82157F90);
DECLARE_REX_FUNC(sub_82158ED8);
DECLARE_REX_FUNC(sub_82158F28);
DECLARE_REX_FUNC(sub_82159078);
DECLARE_REX_FUNC(sub_8215CB10);
DECLARE_REX_FUNC(sub_82163270);
DECLARE_REX_FUNC(sub_82163CE0);
DECLARE_REX_FUNC(sub_821671F8);
DECLARE_REX_FUNC(sub_821677B8);
DECLARE_REX_FUNC(sub_82168D58);
DECLARE_REX_FUNC(sub_8216CF98);
DECLARE_REX_FUNC(sub_8216D148);
DECLARE_REX_FUNC(sub_8216D490);
DECLARE_REX_FUNC(sub_82174AD8);
DECLARE_REX_FUNC(sub_821778A0);
DECLARE_REX_FUNC(sub_8217C958);
DECLARE_REX_FUNC(sub_8217D3C0);
DECLARE_REX_FUNC(sub_8217D3E0);
DECLARE_REX_FUNC(sub_8218EDB8);
DECLARE_REX_FUNC(sub_8218EE20);
DECLARE_REX_FUNC(sub_8218F0B8);
DECLARE_REX_FUNC(sub_8218F700);
DECLARE_REX_FUNC(sub_8218FF28);
DECLARE_REX_FUNC(sub_82191F00);
DECLARE_REX_FUNC(sub_82192460);
DECLARE_REX_FUNC(sub_821929C8);
DECLARE_REX_FUNC(sub_82192BC8);
DECLARE_REX_FUNC(sub_82192CF0);
DECLARE_REX_FUNC(sub_82192E40);
DECLARE_REX_FUNC(sub_82194438);
DECLARE_REX_FUNC(sub_82199BC8);
DECLARE_REX_FUNC(sub_8219A350);
DECLARE_REX_FUNC(sub_8219A4B8);
DECLARE_REX_FUNC(sub_8219A5C8);
DECLARE_REX_FUNC(sub_8219A6F8);
DECLARE_REX_FUNC(sub_8219FE60);
DECLARE_REX_FUNC(sub_821B3510);
DECLARE_REX_FUNC(sub_821B3538);
DECLARE_REX_FUNC(sub_821B3560);
DECLARE_REX_FUNC(sub_821B3608);
DECLARE_REX_FUNC(sub_821B3700);
DECLARE_REX_FUNC(sub_821B41E8);
DECLARE_REX_FUNC(sub_821B4258);
DECLARE_REX_FUNC(sub_821B42B8);
DECLARE_REX_FUNC(sub_821B4380);
DECLARE_REX_FUNC(sub_821B4768);
DECLARE_REX_FUNC(sub_821B5B20);
DECLARE_REX_FUNC(sub_821B5C90);
DECLARE_REX_FUNC(sub_821BB2D0);
DECLARE_REX_FUNC(sub_821BB3D8);
DECLARE_REX_FUNC(sub_821BC5B0);
DECLARE_REX_FUNC(sub_821BC690);
DECLARE_REX_FUNC(sub_821BC948);
DECLARE_REX_FUNC(sub_821BCA78);
DECLARE_REX_FUNC(sub_821BCF80);
DECLARE_REX_FUNC(sub_821BCFA0);
DECLARE_REX_FUNC(sub_821BD018);
DECLARE_REX_FUNC(sub_821BD0A0);
DECLARE_REX_FUNC(sub_821BD138);
DECLARE_REX_FUNC(sub_821BD218);
DECLARE_REX_FUNC(sub_821BD238);
DECLARE_REX_FUNC(sub_821BD2D8);
DECLARE_REX_FUNC(sub_821BD4C8);
DECLARE_REX_FUNC(sub_821BD528);
DECLARE_REX_FUNC(sub_821BD538);
DECLARE_REX_FUNC(sub_821BE8A0);
DECLARE_REX_FUNC(sub_821BEF30);
DECLARE_REX_FUNC(sub_821BF050);
DECLARE_REX_FUNC(sub_821BF348);
DECLARE_REX_FUNC(sub_821BF490);
DECLARE_REX_FUNC(sub_821BF598);
DECLARE_REX_FUNC(sub_821BF628);
DECLARE_REX_FUNC(sub_821C1460);
DECLARE_REX_FUNC(sub_821C1C78);
DECLARE_REX_FUNC(sub_821C2FA8);
DECLARE_REX_FUNC(sub_821C31A8);
DECLARE_REX_FUNC(sub_821C3930);
DECLARE_REX_FUNC(sub_821C4B90);
DECLARE_REX_FUNC(sub_821C4CD8);
DECLARE_REX_FUNC(sub_821C5148);
DECLARE_REX_FUNC(sub_821C5480);
DECLARE_REX_FUNC(sub_821C5660);
DECLARE_REX_FUNC(sub_821C58E0);
DECLARE_REX_FUNC(sub_821C62C0);
DECLARE_REX_FUNC(sub_821CFD10);
DECLARE_REX_FUNC(sub_821D00F0);
DECLARE_REX_FUNC(sub_821D08A8);
DECLARE_REX_FUNC(sub_821D6260);
DECLARE_REX_FUNC(sub_821D8848);
DECLARE_REX_FUNC(sub_821D8CD8);
DECLARE_REX_FUNC(sub_821DFFE8);
DECLARE_REX_FUNC(sub_821E3788);
DECLARE_REX_FUNC(sub_821EC3F0);
DECLARE_REX_FUNC(sub_821EC8C8);
DECLARE_REX_FUNC(sub_821ED2F0);
DECLARE_REX_FUNC(sub_821F1670);
DECLARE_REX_FUNC(sub_821F1EE0);
DECLARE_REX_FUNC(sub_821F2360);
DECLARE_REX_FUNC(sub_821F2ED0);
DECLARE_REX_FUNC(sub_821F32B8);
DECLARE_REX_FUNC(sub_821F32F8);
DECLARE_REX_FUNC(sub_821F4150);
DECLARE_REX_FUNC(sub_821F5788);
DECLARE_REX_FUNC(sub_821F6098);
DECLARE_REX_FUNC(sub_821F6550);
DECLARE_REX_FUNC(sub_821F6680);
DECLARE_REX_FUNC(sub_821F6E38);
DECLARE_REX_FUNC(sub_821F7208);
DECLARE_REX_FUNC(sub_821F89C0);
DECLARE_REX_FUNC(sub_821F8A78);
DECLARE_REX_FUNC(sub_82203CD8);
DECLARE_REX_FUNC(sub_82204C70);
DECLARE_REX_FUNC(sub_82205C30);
DECLARE_REX_FUNC(sub_82207008);
DECLARE_REX_FUNC(sub_82207118);
DECLARE_REX_FUNC(sub_822072D0);
DECLARE_REX_FUNC(sub_822077D8);
DECLARE_REX_FUNC(sub_82208408);
DECLARE_REX_FUNC(sub_82208F50);
DECLARE_REX_FUNC(sub_822094F8);
DECLARE_REX_FUNC(sub_822118C8);
DECLARE_REX_FUNC(sub_82212758);
DECLARE_REX_FUNC(sub_8221E790);
DECLARE_REX_FUNC(sub_8221FD88);
DECLARE_REX_FUNC(sub_82223CF8);
DECLARE_REX_FUNC(sub_8222A030);
DECLARE_REX_FUNC(sub_8222B7D8);
DECLARE_REX_FUNC(sub_8222BB58);
DECLARE_REX_FUNC(sub_8222CAF8);
DECLARE_REX_FUNC(sub_822343C0);
DECLARE_REX_FUNC(sub_82238988);
DECLARE_REX_FUNC(sub_82238BD0);
DECLARE_REX_FUNC(sub_82238C28);
DECLARE_REX_FUNC(sub_82238D58);
DECLARE_REX_FUNC(sub_82239828);
DECLARE_REX_FUNC(sub_822398C8);
DECLARE_REX_FUNC(sub_8223ADB8);
DECLARE_REX_FUNC(sub_8223F9F0);
DECLARE_REX_FUNC(sub_82240C18);
DECLARE_REX_FUNC(sub_82241428);
DECLARE_REX_FUNC(sub_82243260);
DECLARE_REX_FUNC(sub_822447B8);
DECLARE_REX_FUNC(sub_82244E48);
DECLARE_REX_FUNC(sub_82245428);
DECLARE_REX_FUNC(sub_82245620);
DECLARE_REX_FUNC(sub_82246028);
DECLARE_REX_FUNC(sub_822461F0);
DECLARE_REX_FUNC(sub_822462D0);
DECLARE_REX_FUNC(sub_822463B0);
DECLARE_REX_FUNC(sub_822464D0);
DECLARE_REX_FUNC(sub_822465B0);
DECLARE_REX_FUNC(sub_82246690);
DECLARE_REX_FUNC(sub_82246770);
DECLARE_REX_FUNC(sub_82246850);
DECLARE_REX_FUNC(sub_82246930);
DECLARE_REX_FUNC(sub_82246A10);
DECLARE_REX_FUNC(sub_82246AF0);
DECLARE_REX_FUNC(sub_82246BD0);
DECLARE_REX_FUNC(sub_82246CB0);
DECLARE_REX_FUNC(sub_82246D90);
DECLARE_REX_FUNC(sub_82246E70);
DECLARE_REX_FUNC(sub_82247298);
DECLARE_REX_FUNC(sub_82247378);
DECLARE_REX_FUNC(sub_82247458);
DECLARE_REX_FUNC(sub_82247538);
DECLARE_REX_FUNC(sub_822476C8);
DECLARE_REX_FUNC(sub_82247858);
DECLARE_REX_FUNC(sub_82247938);
DECLARE_REX_FUNC(sub_82247A48);
DECLARE_REX_FUNC(sub_82247BE0);
DECLARE_REX_FUNC(sub_8224D1E0);
DECLARE_REX_FUNC(sub_8224EE98);
DECLARE_REX_FUNC(sub_8224EEF8);
DECLARE_REX_FUNC(sub_8224F4D0);
DECLARE_REX_FUNC(sub_8224FEA8);
DECLARE_REX_FUNC(sub_8224FFC8);
DECLARE_REX_FUNC(sub_82252488);
DECLARE_REX_FUNC(sub_82252A98);
DECLARE_REX_FUNC(sub_82252DE8);
DECLARE_REX_FUNC(sub_82253370);
DECLARE_REX_FUNC(sub_822551E0);
DECLARE_REX_FUNC(sub_82255CC8);
DECLARE_REX_FUNC(sub_82255D00);
DECLARE_REX_FUNC(sub_82256D08);
DECLARE_REX_FUNC(sub_82257450);
DECLARE_REX_FUNC(sub_82258388);
DECLARE_REX_FUNC(sub_82258EC0);
DECLARE_REX_FUNC(sub_82258FB0);
DECLARE_REX_FUNC(sub_8225CD80);
DECLARE_REX_FUNC(sub_8225CE98);
DECLARE_REX_FUNC(sub_8225CF68);
DECLARE_REX_FUNC(sub_8225CF80);
DECLARE_REX_FUNC(sub_8225CFB8);
DECLARE_REX_FUNC(sub_8225CFF8);
DECLARE_REX_FUNC(sub_8225D050);
DECLARE_REX_FUNC(sub_8225D0B8);
DECLARE_REX_FUNC(sub_8225D108);
DECLARE_REX_FUNC(sub_8225D168);
DECLARE_REX_FUNC(sub_8225EF58);
DECLARE_REX_FUNC(sub_8225F480);
DECLARE_REX_FUNC(sub_8225F738);
DECLARE_REX_FUNC(sub_8225FBD0);
DECLARE_REX_FUNC(sub_82260D20);
DECLARE_REX_FUNC(sub_822619E8);
DECLARE_REX_FUNC(sub_82261CA8);
DECLARE_REX_FUNC(sub_82261E48);
DECLARE_REX_FUNC(sub_82261EA8);
DECLARE_REX_FUNC(sub_82263000);
DECLARE_REX_FUNC(sub_82263200);
DECLARE_REX_FUNC(sub_822636F0);
DECLARE_REX_FUNC(sub_8226F428);
DECLARE_REX_FUNC(sub_822705A0);
DECLARE_REX_FUNC(sub_82270A08);
DECLARE_REX_FUNC(sub_82271FF8);
DECLARE_REX_FUNC(sub_8227E948);
DECLARE_REX_FUNC(sub_8227EA50);
DECLARE_REX_FUNC(sub_8227F2E8);
DECLARE_REX_FUNC(sub_8227F458);
DECLARE_REX_FUNC(sub_8227F5B8);
DECLARE_REX_FUNC(sub_8227F608);
DECLARE_REX_FUNC(sub_82297F40);
DECLARE_REX_FUNC(sub_82299AD0);
DECLARE_REX_FUNC(sub_8229C4B8);
DECLARE_REX_FUNC(sub_8229C4F8);
DECLARE_REX_FUNC(sub_8229CD40);
DECLARE_REX_FUNC(sub_8229D258);
DECLARE_REX_FUNC(sub_8229D360);
DECLARE_REX_FUNC(sub_8229D8A8);
DECLARE_REX_FUNC(sub_8229F0F8);
DECLARE_REX_FUNC(sub_8229F9C0);
DECLARE_REX_FUNC(sub_822A86A0);
DECLARE_REX_FUNC(sub_822ABEE0);
DECLARE_REX_FUNC(sub_822AC8D0);
DECLARE_REX_FUNC(sub_822AF3D0);
DECLARE_REX_FUNC(sub_822B0B90);
DECLARE_REX_FUNC(sub_822B0F08);
DECLARE_REX_FUNC(sub_822B25A0);
DECLARE_REX_FUNC(sub_822B2748);
DECLARE_REX_FUNC(sub_822B2B50);
DECLARE_REX_FUNC(sub_822B3268);
DECLARE_REX_FUNC(sub_822B3698);
DECLARE_REX_FUNC(sub_822B4640);
DECLARE_REX_FUNC(sub_822B6560);
DECLARE_REX_FUNC(sub_822B7958);
DECLARE_REX_FUNC(sub_822B7C00);
DECLARE_REX_FUNC(sub_822B7CD8);
DECLARE_REX_FUNC(sub_822B7DD0);
DECLARE_REX_FUNC(sub_822B8178);
DECLARE_REX_FUNC(sub_822BCA90);
DECLARE_REX_FUNC(sub_822BF360);
DECLARE_REX_FUNC(sub_822C7A08);
DECLARE_REX_FUNC(sub_822C7C00);
DECLARE_REX_FUNC(sub_822C89D0);
DECLARE_REX_FUNC(sub_822CC388);
DECLARE_REX_FUNC(sub_822CC940);
DECLARE_REX_FUNC(sub_822CD0E0);
DECLARE_REX_FUNC(sub_822CF200);
DECLARE_REX_FUNC(sub_822CF300);
DECLARE_REX_FUNC(sub_822CFC00);
DECLARE_REX_FUNC(sub_822D10C0);
DECLARE_REX_FUNC(sub_822D1710);
DECLARE_REX_FUNC(sub_822D3230);
DECLARE_REX_FUNC(sub_822D4158);
DECLARE_REX_FUNC(sub_822D7188);
DECLARE_REX_FUNC(sub_822F7AC8);
DECLARE_REX_FUNC(sub_822FAC88);
DECLARE_REX_FUNC(sub_823082C0);
DECLARE_REX_FUNC(sub_823193D8);
DECLARE_REX_FUNC(sub_82333800);
DECLARE_REX_FUNC(sub_8233BA30);
DECLARE_REX_FUNC(sub_8233C110);
DECLARE_REX_FUNC(sub_8233C2F8);
DECLARE_REX_FUNC(sub_8233C3F0);
DECLARE_REX_FUNC(sub_82340A78);
DECLARE_REX_FUNC(sub_82340B88);
DECLARE_REX_FUNC(sub_82341190);
DECLARE_REX_FUNC(sub_82341D58);
DECLARE_REX_FUNC(sub_823435C8);
DECLARE_REX_FUNC(sub_82343A00);
DECLARE_REX_FUNC(sub_82344368);
DECLARE_REX_FUNC(sub_8234A600);
DECLARE_REX_FUNC(sub_82353038);
DECLARE_REX_FUNC(sub_8235DDD8);
DECLARE_REX_FUNC(sub_8235DF98);
DECLARE_REX_FUNC(sub_8235E468);
DECLARE_REX_FUNC(sub_82369828);
DECLARE_REX_FUNC(sub_82369F08);
DECLARE_REX_FUNC(sub_8237FC98);
DECLARE_REX_FUNC(sub_82384518);
DECLARE_REX_FUNC(sub_8238C090);
DECLARE_REX_FUNC(sub_8238E338);
DECLARE_REX_FUNC(sub_82391A10);
DECLARE_REX_FUNC(sub_82391E38);
DECLARE_REX_FUNC(sub_823922C8);
DECLARE_REX_FUNC(sub_823923B0);
DECLARE_REX_FUNC(sub_82392C00);
DECLARE_REX_FUNC(sub_82392D90);
DECLARE_REX_FUNC(sub_8239C468);
DECLARE_REX_FUNC(sub_8239C9B8);
DECLARE_REX_FUNC(sub_823A3DD0);
DECLARE_REX_FUNC(sub_823A5330);
DECLARE_REX_FUNC(sub_823A8F70);
DECLARE_REX_FUNC(sub_823B0B18);
DECLARE_REX_FUNC(sub_823BC0B8);
DECLARE_REX_FUNC(sub_823C0768);
DECLARE_REX_FUNC(sub_823C0E88);
DECLARE_REX_FUNC(sub_823C4510);
DECLARE_REX_FUNC(sub_823C4728);
DECLARE_REX_FUNC(sub_823C5EE0);
DECLARE_REX_FUNC(sub_823C9A08);
DECLARE_REX_FUNC(sub_823CA860);
DECLARE_REX_FUNC(sub_823CCBC8);
DECLARE_REX_FUNC(sub_823CE3A8);
DECLARE_REX_FUNC(sub_823CF550);
DECLARE_REX_FUNC(sub_823CF688);
DECLARE_REX_FUNC(sub_823CF9C0);
DECLARE_REX_FUNC(sub_823D4D60);
DECLARE_REX_FUNC(sub_823D52D0);
DECLARE_REX_FUNC(sub_823D5358);
DECLARE_REX_FUNC(sub_823D5800);
DECLARE_REX_FUNC(sub_823E97D8);
DECLARE_REX_FUNC(sub_823ECD08);
DECLARE_REX_FUNC(sub_823EEEA0);
DECLARE_REX_FUNC(sub_823F2AB0);
DECLARE_REX_FUNC(sub_823F2AC0);
DECLARE_REX_FUNC(sub_823F4860);
DECLARE_REX_FUNC(sub_823F70E8);
DECLARE_REX_FUNC(sub_82423078);
DECLARE_REX_FUNC(sub_82444A30);
DECLARE_REX_FUNC(sub_82463BA8);
DECLARE_REX_FUNC(sub_82467700);
DECLARE_REX_FUNC(sub_82469FD8);
DECLARE_REX_FUNC(sub_82477E30);
DECLARE_REX_FUNC(sub_82477EF0);
DECLARE_REX_FUNC(sub_8247BD88);
DECLARE_REX_FUNC(sub_8247BED8);
DECLARE_REX_FUNC(sub_8247E3B8);
DECLARE_REX_FUNC(sub_8247E4C0);
DECLARE_REX_FUNC(sub_824C85B0);
DECLARE_REX_FUNC(sub_824DC670);
DECLARE_REX_FUNC(sub_824F3418);
DECLARE_REX_FUNC(sub_824F4730);
DECLARE_REX_FUNC(sub_824F4E88);
DECLARE_REX_FUNC(sub_824F5230);
DECLARE_REX_FUNC(sub_824F56F8);
DECLARE_REX_FUNC(sub_824F5D60);
DECLARE_REX_FUNC(sub_824F6208);
DECLARE_REX_FUNC(sub_824F6478);
DECLARE_REX_FUNC(sub_824F6AF0);
DECLARE_REX_FUNC(sub_824F7328);
DECLARE_REX_FUNC(sub_824FF330);
DECLARE_REX_FUNC(sub_82500C08);
DECLARE_REX_FUNC(sub_82500F10);
DECLARE_REX_FUNC(sub_82502B88);
DECLARE_REX_FUNC(sub_82511890);
DECLARE_REX_FUNC(sub_82511C50);
DECLARE_REX_FUNC(sub_82511CD8);
DECLARE_REX_FUNC(sub_825120E8);
DECLARE_REX_FUNC(sub_82515FE0);
DECLARE_REX_FUNC(sub_8251D960);
DECLARE_REX_FUNC(sub_82521D10);
DECLARE_REX_FUNC(sub_82526058);
DECLARE_REX_FUNC(sub_82526268);
DECLARE_REX_FUNC(sub_82526578);
DECLARE_REX_FUNC(sub_8252A508);
DECLARE_REX_FUNC(sub_82544FD0);
DECLARE_REX_FUNC(sub_82545528);
DECLARE_REX_FUNC(sub_825755A0);
DECLARE_REX_FUNC(sub_82575740);
DECLARE_REX_FUNC(sub_825757D0);
DECLARE_REX_FUNC(sub_82575E20);
DECLARE_REX_FUNC(sub_82576060);
DECLARE_REX_FUNC(sub_825760E0);
DECLARE_REX_FUNC(sub_825885B0);
DECLARE_REX_FUNC(sub_8258E080);
DECLARE_REX_FUNC(sub_82598EB0);
DECLARE_REX_FUNC(sub_82598ED0);
DECLARE_REX_FUNC(sub_82598EE8);
DECLARE_REX_FUNC(sub_825B2D70);
DECLARE_REX_FUNC(sub_825B3320);
DECLARE_REX_FUNC(sub_825B3B08);
DECLARE_REX_FUNC(sub_825B4510);
DECLARE_REX_FUNC(sub_825B4560);
DECLARE_REX_FUNC(sub_825B56B0);
DECLARE_REX_FUNC(sub_825B5910);
DECLARE_REX_FUNC(sub_825B5D60);
DECLARE_REX_FUNC(sub_825B6A10);
DECLARE_REX_FUNC(sub_825BE450);
DECLARE_REX_FUNC(sub_825BED00);
DECLARE_REX_FUNC(sub_825C4400);
DECLARE_REX_FUNC(sub_825D1308);
DECLARE_REX_FUNC(sub_825D1468);
DECLARE_REX_FUNC(sub_825D1908);
DECLARE_REX_FUNC(sub_825D1980);
DECLARE_REX_FUNC(sub_825D1A38);
DECLARE_REX_FUNC(sub_825D1AF8);
DECLARE_REX_FUNC(sub_825D1B40);
DECLARE_REX_FUNC(sub_825D1B88);
DECLARE_REX_FUNC(sub_825D1BD0);
DECLARE_REX_FUNC(sub_825D1C18);
DECLARE_REX_FUNC(sub_825D20A0);
DECLARE_REX_FUNC(sub_825D2138);
DECLARE_REX_FUNC(sub_825D2158);
DECLARE_REX_FUNC(sub_825D24C8);
DECLARE_REX_FUNC(sub_825D28A8);
DECLARE_REX_FUNC(sub_825D4CC8);
DECLARE_REX_FUNC(sub_825DAA40);
DECLARE_REX_FUNC(sub_825DD3E8);
DECLARE_REX_FUNC(sub_825DE6E8);
DECLARE_REX_FUNC(sub_825E87C8);
DECLARE_REX_FUNC(sub_825ED3C8);
DECLARE_REX_FUNC(sub_825FE730);
DECLARE_REX_FUNC(sub_82615278);
DECLARE_REX_FUNC(sub_826273A0);
DECLARE_REX_FUNC(sub_8262AE58);
DECLARE_REX_FUNC(sub_8263C3D0);
DECLARE_REX_FUNC(sub_82643870);
DECLARE_REX_FUNC(sub_82647DD0);
DECLARE_REX_FUNC(sub_82664450);
DECLARE_REX_FUNC(sub_8266F7D8);
DECLARE_REX_FUNC(sub_8266FD88);
DECLARE_REX_FUNC(sub_82670840);
DECLARE_REX_FUNC(sub_82671780);
DECLARE_REX_FUNC(sub_8267CFF8);
DECLARE_REX_FUNC(sub_8267D340);
DECLARE_REX_FUNC(sub_8267D528);
DECLARE_REX_FUNC(sub_8267D750);
DECLARE_REX_FUNC(sub_82680278);
DECLARE_REX_FUNC(sub_826C4778);
DECLARE_REX_FUNC(sub_826C4C98);
DECLARE_REX_FUNC(sub_826C4CA8);
DECLARE_REX_FUNC(sub_826C4D78);
DECLARE_REX_FUNC(sub_826C4DD8);
DECLARE_REX_FUNC(sub_826C4E38);
DECLARE_REX_FUNC(sub_826C4E48);
DECLARE_REX_FUNC(sub_826C4E58);
DECLARE_REX_FUNC(sub_826C4FA0);
DECLARE_REX_FUNC(sub_826C5328);
DECLARE_REX_FUNC(sub_826C7980);
DECLARE_REX_FUNC(sub_826C7E98);
DECLARE_REX_FUNC(sub_826C97E8);
DECLARE_REX_FUNC(sub_826CA5C0);
DECLARE_REX_FUNC(sub_826CB110);
DECLARE_REX_FUNC(sub_826CBE28);
DECLARE_REX_FUNC(sub_826CCDB8);
DECLARE_REX_FUNC(sub_826CD660);
DECLARE_REX_FUNC(sub_826CD808);
DECLARE_REX_FUNC(sub_826CDEB8);
DECLARE_REX_FUNC(sub_826CEE80);
DECLARE_REX_FUNC(sub_826D0010);
DECLARE_REX_FUNC(sub_826D0138);
DECLARE_REX_FUNC(sub_826D9BB0);
DECLARE_REX_FUNC(sub_826D9E10);
DECLARE_REX_FUNC(sub_826DA050);
DECLARE_REX_FUNC(sub_826DA0E0);
DECLARE_REX_FUNC(sub_826DA690);
DECLARE_REX_FUNC(sub_826DAC48);
DECLARE_REX_FUNC(sub_826DAD00);
DECLARE_REX_FUNC(sub_826DAD70);
DECLARE_REX_FUNC(sub_826DBCE8);
DECLARE_REX_FUNC(sub_826DBFB0);
DECLARE_REX_FUNC(sub_826DC168);
DECLARE_REX_FUNC(sub_826DCBF0);
DECLARE_REX_FUNC(sub_826DCE68);
DECLARE_REX_FUNC(sub_826DD0C8);
DECLARE_REX_FUNC(sub_826DD150);
DECLARE_REX_FUNC(sub_826DD2C0);
DECLARE_REX_FUNC(sub_826DD580);
DECLARE_REX_FUNC(sub_826DDA10);
DECLARE_REX_FUNC(sub_826DDB48);
DECLARE_REX_FUNC(sub_826DDD90);
DECLARE_REX_FUNC(sub_826DE278);
DECLARE_REX_FUNC(sub_826DE3C8);
DECLARE_REX_FUNC(sub_826DE548);
DECLARE_REX_FUNC(sub_826DEAB8);
DECLARE_REX_FUNC(sub_826DEE10);
DECLARE_REX_FUNC(sub_826DF530);
DECLARE_REX_FUNC(sub_826DF640);
DECLARE_REX_FUNC(sub_826DFA28);
DECLARE_REX_FUNC(sub_826E0A90);
DECLARE_REX_FUNC(sub_826E1F88);
DECLARE_REX_FUNC(sub_826E2738);
DECLARE_REX_FUNC(sub_826E2918);
DECLARE_REX_FUNC(sub_826E2CC8);
DECLARE_REX_FUNC(sub_826E2F50);
DECLARE_REX_FUNC(sub_826E3020);
DECLARE_REX_FUNC(sub_826E30A8);
DECLARE_REX_FUNC(sub_826E3150);
DECLARE_REX_FUNC(sub_826E3740);
DECLARE_REX_FUNC(sub_826E5D50);
DECLARE_REX_FUNC(sub_826E5E18);
DECLARE_REX_FUNC(sub_826E6E48);
DECLARE_REX_FUNC(sub_826E7B50);
DECLARE_REX_FUNC(sub_826E7CC8);
DECLARE_REX_FUNC(sub_826E7F48);
DECLARE_REX_FUNC(sub_826E8160);
DECLARE_REX_FUNC(sub_826E81E0);
DECLARE_REX_FUNC(sub_826E8278);
DECLARE_REX_FUNC(sub_826E82A8);
DECLARE_REX_FUNC(sub_826E8308);
DECLARE_REX_FUNC(sub_826E8380);
DECLARE_REX_FUNC(sub_826E8450);
DECLARE_REX_FUNC(sub_826E85B0);
DECLARE_REX_FUNC(sub_826E8EA8);
DECLARE_REX_FUNC(sub_826E8F10);
DECLARE_REX_FUNC(sub_826E8FF0);
DECLARE_REX_FUNC(sub_826E90C0);
DECLARE_REX_FUNC(sub_826E9300);
DECLARE_REX_FUNC(sub_826E95B8);
DECLARE_REX_FUNC(sub_826E9688);
DECLARE_REX_FUNC(sub_826E9738);
DECLARE_REX_FUNC(sub_826E99A8);
DECLARE_REX_FUNC(sub_826E9BA8);
DECLARE_REX_FUNC(sub_826E9C78);
DECLARE_REX_FUNC(sub_826E9D18);
DECLARE_REX_FUNC(sub_826E9E60);
DECLARE_REX_FUNC(sub_826EAA68);
DECLARE_REX_FUNC(sub_826EB048);
DECLARE_REX_FUNC(sub_826EB5D8);
DECLARE_REX_FUNC(sub_826EB9F8);
DECLARE_REX_FUNC(sub_826EBAA0);
DECLARE_REX_FUNC(sub_826EC048);
DECLARE_REX_FUNC(sub_826EC350);
DECLARE_REX_FUNC(sub_826ED450);
DECLARE_REX_FUNC(sub_826ED600);
DECLARE_REX_FUNC(sub_826EDF48);
DECLARE_REX_FUNC(sub_826EDFE0);
DECLARE_REX_FUNC(sub_826EE9A8);
DECLARE_REX_FUNC(sub_826EEC10);
DECLARE_REX_FUNC(sub_826EEFD0);
DECLARE_REX_FUNC(sub_826EF7D8);
DECLARE_REX_FUNC(sub_826EF9F8);
DECLARE_REX_FUNC(sub_826EFE08);
DECLARE_REX_FUNC(sub_826EFF58);
DECLARE_REX_FUNC(sub_826F0390);
DECLARE_REX_FUNC(sub_826F0520);
DECLARE_REX_FUNC(sub_826F0840);
DECLARE_REX_FUNC(sub_826F0B38);
DECLARE_REX_FUNC(sub_826F1158);
DECLARE_REX_FUNC(sub_826F13C0);
DECLARE_REX_FUNC(sub_826F1468);
DECLARE_REX_FUNC(sub_826F14E8);
DECLARE_REX_FUNC(sub_826F1570);
DECLARE_REX_FUNC(sub_826F15F0);
DECLARE_REX_FUNC(sub_826F2040);
DECLARE_REX_FUNC(sub_826F2358);
DECLARE_REX_FUNC(sub_826F2870);
DECLARE_REX_FUNC(sub_826F3668);
DECLARE_REX_FUNC(sub_826F3B38);
DECLARE_REX_FUNC(sub_826F3DD0);
DECLARE_REX_FUNC(sub_826F4448);
DECLARE_REX_FUNC(sub_826F5B08);
DECLARE_REX_FUNC(sub_826F6C18);
DECLARE_REX_FUNC(sub_826F7050);
DECLARE_REX_FUNC(sub_826F8960);
DECLARE_REX_FUNC(sub_826F8F30);
DECLARE_REX_FUNC(sub_826FDD68);
DECLARE_REX_FUNC(sub_826FDDC0);
DECLARE_REX_FUNC(sub_826FDFD0);
DECLARE_REX_FUNC(sub_826FE808);
DECLARE_REX_FUNC(sub_826FE880);
DECLARE_REX_FUNC(sub_826FE908);
DECLARE_REX_FUNC(sub_826FE9C8);
DECLARE_REX_FUNC(sub_826FEAE0);
DECLARE_REX_FUNC(sub_826FEBE8);
DECLARE_REX_FUNC(sub_826FEFB0);
DECLARE_REX_FUNC(sub_826FF070);
DECLARE_REX_FUNC(sub_826FF108);
DECLARE_REX_FUNC(sub_826FF150);
DECLARE_REX_FUNC(sub_826FF198);
DECLARE_REX_FUNC(sub_826FFCB0);
DECLARE_REX_FUNC(sub_82700108);
DECLARE_REX_FUNC(sub_827004A0);
DECLARE_REX_FUNC(sub_82700AA0);
DECLARE_REX_FUNC(sub_82700E30);
DECLARE_REX_FUNC(sub_827013F8);
DECLARE_REX_FUNC(sub_82701F50);
DECLARE_REX_FUNC(sub_82701F58);
DECLARE_REX_FUNC(sub_82701F88);
DECLARE_REX_FUNC(sub_82701FB0);
DECLARE_REX_FUNC(sub_82702130);
DECLARE_REX_FUNC(sub_82702190);
DECLARE_REX_FUNC(sub_82702C58);
DECLARE_REX_FUNC(sub_82702CA0);
DECLARE_REX_FUNC(sub_82702CD8);
DECLARE_REX_FUNC(sub_82702CF0);
DECLARE_REX_FUNC(sub_82702D08);
DECLARE_REX_FUNC(sub_82702D48);
DECLARE_REX_FUNC(sub_82702D60);
DECLARE_REX_FUNC(sub_82702D78);
DECLARE_REX_FUNC(sub_82702DB8);
DECLARE_REX_FUNC(sub_82702DD0);
DECLARE_REX_FUNC(sub_82702DE8);
DECLARE_REX_FUNC(sub_82702E00);
DECLARE_REX_FUNC(sub_82702E98);
DECLARE_REX_FUNC(sub_82702EF0);
DECLARE_REX_FUNC(sub_82702F18);
DECLARE_REX_FUNC(sub_82702F48);
DECLARE_REX_FUNC(sub_82702F70);
DECLARE_REX_FUNC(sub_82702F90);
DECLARE_REX_FUNC(sub_82703008);
DECLARE_REX_FUNC(sub_82703038);
DECLARE_REX_FUNC(sub_82703050);
DECLARE_REX_FUNC(sub_82703160);
DECLARE_REX_FUNC(sub_82703200);
DECLARE_REX_FUNC(sub_827032B8);
DECLARE_REX_FUNC(sub_82703350);
DECLARE_REX_FUNC(sub_82703590);
DECLARE_REX_FUNC(sub_827038B0);
DECLARE_REX_FUNC(sub_82703938);
DECLARE_REX_FUNC(sub_82703BC0);
DECLARE_REX_FUNC(sub_82703D08);
DECLARE_REX_FUNC(sub_82703DC0);
DECLARE_REX_FUNC(sub_82703F80);
DECLARE_REX_FUNC(sub_82704070);
DECLARE_REX_FUNC(sub_82704180);
DECLARE_REX_FUNC(sub_827041A8);
DECLARE_REX_FUNC(sub_82704288);
DECLARE_REX_FUNC(sub_82704390);
DECLARE_REX_FUNC(sub_827045B8);
DECLARE_REX_FUNC(sub_827047B8);
DECLARE_REX_FUNC(sub_82704AF8);
DECLARE_REX_FUNC(sub_82704D40);
DECLARE_REX_FUNC(sub_82704FE8);
DECLARE_REX_FUNC(sub_82705190);
DECLARE_REX_FUNC(sub_82705300);
DECLARE_REX_FUNC(sub_82705390);
DECLARE_REX_FUNC(sub_82705488);
DECLARE_REX_FUNC(sub_82705998);
DECLARE_REX_FUNC(sub_82705BD0);
DECLARE_REX_FUNC(sub_82706CA8);
DECLARE_REX_FUNC(sub_82707140);
DECLARE_REX_FUNC(sub_82707968);
DECLARE_REX_FUNC(sub_82707D78);
DECLARE_REX_FUNC(sub_827085A8);
DECLARE_REX_FUNC(sub_82708620);
DECLARE_REX_FUNC(sub_82708640);
DECLARE_REX_FUNC(sub_82708770);
DECLARE_REX_FUNC(sub_827087D8);
DECLARE_REX_FUNC(sub_827087E8);
DECLARE_REX_FUNC(sub_827088F0);
DECLARE_REX_FUNC(sub_82708978);
DECLARE_REX_FUNC(sub_827089C8);
DECLARE_REX_FUNC(sub_82708A18);
DECLARE_REX_FUNC(sub_82708A48);
DECLARE_REX_FUNC(sub_82708A78);
DECLARE_REX_FUNC(sub_82708B18);
DECLARE_REX_FUNC(sub_8270C9A8);
DECLARE_REX_FUNC(sub_82711A28);
DECLARE_REX_FUNC(sub_82718420);
DECLARE_REX_FUNC(sub_82718AE8);
DECLARE_REX_FUNC(sub_82726AA8);
DECLARE_REX_FUNC(sub_82729AC0);
DECLARE_REX_FUNC(sub_8272C3A0);
DECLARE_REX_FUNC(sub_8272E098);
DECLARE_REX_FUNC(sub_82737A08);
DECLARE_REX_FUNC(sub_82770AC0);
DECLARE_REX_FUNC(sub_82777710);
DECLARE_REX_FUNC(sub_82778050);
DECLARE_REX_FUNC(sub_827788E0);
DECLARE_REX_FUNC(sub_82782F58);
DECLARE_REX_FUNC(sub_82782FC8);
DECLARE_REX_FUNC(sub_827830C0);
DECLARE_REX_FUNC(sub_82783140);
DECLARE_REX_FUNC(sub_82783208);
DECLARE_REX_FUNC(sub_82783248);
DECLARE_REX_FUNC(sub_827832E8);
DECLARE_REX_FUNC(sub_82783380);
DECLARE_REX_FUNC(sub_82783960);
DECLARE_REX_FUNC(sub_82783F98);
DECLARE_REX_FUNC(sub_827842D8);
DECLARE_REX_FUNC(sub_827845E0);
DECLARE_REX_FUNC(sub_827847F0);
DECLARE_REX_FUNC(sub_82784960);
DECLARE_REX_FUNC(sub_82784C48);
DECLARE_REX_FUNC(sub_82785008);
DECLARE_REX_FUNC(sub_82785940);
DECLARE_REX_FUNC(sub_827859C8);
DECLARE_REX_FUNC(sub_82785AE0);
DECLARE_REX_FUNC(sub_82785D30);
DECLARE_REX_FUNC(sub_82786088);
DECLARE_REX_FUNC(sub_82786628);
DECLARE_REX_FUNC(sub_827869B0);
DECLARE_REX_FUNC(sub_82786B18);
DECLARE_REX_FUNC(sub_82786ED0);
DECLARE_REX_FUNC(sub_82787108);
DECLARE_REX_FUNC(sub_82787210);
DECLARE_REX_FUNC(sub_82787340);
DECLARE_REX_FUNC(sub_82789010);
DECLARE_REX_FUNC(sub_82789678);
DECLARE_REX_FUNC(sub_8278CCE8);
DECLARE_REX_FUNC(sub_8278CEB8);
DECLARE_REX_FUNC(sub_8278D0C8);
DECLARE_REX_FUNC(sub_8278D608);
DECLARE_REX_FUNC(sub_827923F0);
DECLARE_REX_FUNC(sub_82792778);
DECLARE_REX_FUNC(sub_82793FC8);
DECLARE_REX_FUNC(sub_82794008);
DECLARE_REX_FUNC(sub_82794088);
DECLARE_REX_FUNC(sub_827941F0);
DECLARE_REX_FUNC(sub_82795298);
DECLARE_REX_FUNC(sub_82795348);
DECLARE_REX_FUNC(sub_82795438);
DECLARE_REX_FUNC(sub_82795560);
DECLARE_REX_FUNC(sub_82795588);
DECLARE_REX_FUNC(sub_827955D0);
DECLARE_REX_FUNC(sub_827955F0);
DECLARE_REX_FUNC(sub_82795608);
DECLARE_REX_FUNC(sub_82795618);
DECLARE_REX_FUNC(sub_827A9A20);
DECLARE_REX_FUNC(sub_827BB138);
DECLARE_REX_FUNC(sub_827C9998);
DECLARE_REX_FUNC(sub_827C9E78);
DECLARE_REX_FUNC(sub_827C9EF8);
DECLARE_REX_FUNC(sub_827CD7B0);
DECLARE_REX_FUNC(sub_827CFC98);
DECLARE_REX_FUNC(sub_827CFD20);
DECLARE_REX_FUNC(sub_827CFE18);
DECLARE_REX_FUNC(sub_827D04D8);
DECLARE_REX_FUNC(sub_827D0D00);
DECLARE_REX_FUNC(sub_827D4268);
DECLARE_REX_FUNC(sub_827D7658);
DECLARE_REX_FUNC(sub_827D7FA8);
DECLARE_REX_FUNC(sub_82801730);
DECLARE_REX_FUNC(sub_828019F8);
DECLARE_REX_FUNC(sub_82802150);
DECLARE_REX_FUNC(sub_82807308);
DECLARE_REX_FUNC(sub_828076C8);
DECLARE_REX_FUNC(sub_828086B8);
DECLARE_REX_FUNC(sub_82808720);
DECLARE_REX_FUNC(sub_82844200);
DECLARE_REX_FUNC(sub_828453F8);
DECLARE_REX_FUNC(sub_82845600);
DECLARE_REX_FUNC(sub_82845668);
DECLARE_REX_FUNC(sub_828458C8);
DECLARE_REX_FUNC(sub_82845AB8);
DECLARE_REX_FUNC(sub_82846780);
DECLARE_REX_FUNC(sub_82846AE8);
DECLARE_REX_FUNC(sub_8284DAD8);
DECLARE_REX_FUNC(sub_8284E5C0);
DECLARE_REX_FUNC(sub_8284E5E0);
DECLARE_REX_FUNC(sub_82853400);
DECLARE_REX_FUNC(sub_828534E0);
DECLARE_REX_FUNC(sub_82853560);
DECLARE_REX_FUNC(sub_828BD1D8);
DECLARE_REX_FUNC(sub_828BD250);
DECLARE_REX_FUNC(sub_828BD310);
DECLARE_REX_FUNC(sub_828BD648);
DECLARE_REX_FUNC(sub_828BDAD8);
DECLARE_REX_FUNC(sub_828BE580);
DECLARE_REX_FUNC(sub_828BE5A0);
DECLARE_REX_FUNC(sub_828BEC78);
DECLARE_REX_FUNC(sub_828BF280);
DECLARE_REX_FUNC(sub_828BF420);
DECLARE_REX_FUNC(sub_828BF708);
DECLARE_REX_FUNC(sub_828BF880);
DECLARE_REX_FUNC(sub_828BFBE8);
DECLARE_REX_FUNC(sub_828BFC00);
DECLARE_REX_FUNC(sub_828C0160);
DECLARE_REX_FUNC(sub_828C01E0);
DECLARE_REX_FUNC(sub_828C0338);
DECLARE_REX_FUNC(sub_828C15C8);
DECLARE_REX_FUNC(sub_828C2290);
DECLARE_REX_FUNC(sub_828C4338);
DECLARE_REX_FUNC(sub_828C4578);
DECLARE_REX_FUNC(sub_828C64C8);
DECLARE_REX_FUNC(sub_828C6568);
DECLARE_REX_FUNC(sub_828C6620);
DECLARE_REX_FUNC(sub_828C8A50);
DECLARE_REX_FUNC(sub_828C8DB0);
DECLARE_REX_FUNC(sub_828C8E80);
DECLARE_REX_FUNC(sub_828C8F38);
DECLARE_REX_FUNC(sub_828CC9D0);
DECLARE_REX_FUNC(sub_828CCD60);
DECLARE_REX_FUNC(sub_828D3058);
DECLARE_REX_FUNC(sub_828D41A8);
DECLARE_REX_FUNC(sub_828D4268);
DECLARE_REX_FUNC(sub_828D9260);
DECLARE_REX_FUNC(sub_828D9608);
DECLARE_REX_FUNC(sub_828D9620);
DECLARE_REX_FUNC(sub_828D9768);
DECLARE_REX_FUNC(sub_828DA250);
DECLARE_REX_FUNC(sub_828DC7F0);
DECLARE_REX_FUNC(sub_828DFF00);
DECLARE_REX_FUNC(sub_828E0048);
DECLARE_REX_FUNC(sub_828E7000);
DECLARE_REX_FUNC(sub_829093B0);
DECLARE_REX_FUNC(sub_8290FD90);
DECLARE_REX_FUNC(sub_82910118);
DECLARE_REX_FUNC(sub_8291DF00);
DECLARE_REX_FUNC(sub_8291F2C8);
DECLARE_REX_FUNC(sub_8291F330);
DECLARE_REX_FUNC(sub_8292F0E8);
DECLARE_REX_FUNC(sub_8292F130);
DECLARE_REX_FUNC(sub_8292F250);
DECLARE_REX_FUNC(sub_8292F2C0);
DECLARE_REX_FUNC(sub_8292FAB8);
DECLARE_REX_FUNC(sub_8292FDE0);
DECLARE_REX_FUNC(sub_8292FFD0);
DECLARE_REX_FUNC(sub_82930078);
DECLARE_REX_FUNC(sub_829302A8);
DECLARE_REX_FUNC(sub_829304A0);
DECLARE_REX_FUNC(sub_829335B0);
DECLARE_REX_FUNC(sub_8296E310);
DECLARE_REX_FUNC(sub_8296E480);
DECLARE_REX_FUNC(sub_8297CE78);
DECLARE_REX_FUNC(sub_829DB4E8);
DECLARE_REX_FUNC(sub_829DB628);
DECLARE_REX_FUNC(sub_829DB888);
DECLARE_REX_FUNC(sub_829DB9B8);
DECLARE_REX_FUNC(sub_829DB9C0);
DECLARE_REX_FUNC(sub_829DBA18);
DECLARE_REX_FUNC(sub_829DBA98);
DECLARE_REX_FUNC(sub_829DBAA8);
DECLARE_REX_FUNC(sub_829DBAB0);
DECLARE_REX_FUNC(sub_829E4A70);
DECLARE_REX_FUNC(sub_829E4F08);
DECLARE_REX_FUNC(sub_829E4F90);
DECLARE_REX_FUNC(sub_829ED378);
DECLARE_REX_FUNC(sub_829ED580);
DECLARE_REX_FUNC(sub_829F04F8);
DECLARE_REX_FUNC(sub_829F0920);
DECLARE_REX_FUNC(sub_829F0E10);
DECLARE_REX_FUNC(sub_829F5000);
DECLARE_REX_FUNC(sub_829F5050);
DECLARE_REX_FUNC(sub_829F5110);
DECLARE_REX_FUNC(sub_829F52E8);
DECLARE_REX_FUNC(sub_829F5628);
DECLARE_REX_FUNC(sub_829F56E8);
DECLARE_REX_FUNC(sub_829F58B8);
DECLARE_REX_FUNC(sub_829F5920);
DECLARE_REX_FUNC(sub_829F6080);
DECLARE_REX_FUNC(sub_829F6630);
DECLARE_REX_FUNC(sub_829F6AA8);
DECLARE_REX_FUNC(sub_829F7208);
DECLARE_REX_FUNC(sub_829F7428);
DECLARE_REX_FUNC(sub_829F7C38);
DECLARE_REX_FUNC(sub_829F8710);
DECLARE_REX_FUNC(sub_829F8C80);
DECLARE_REX_FUNC(sub_829F8F40);
DECLARE_REX_FUNC(sub_829F9118);
DECLARE_REX_FUNC(sub_829F9418);
DECLARE_REX_FUNC(sub_829F9810);
DECLARE_REX_FUNC(sub_829F9E58);
DECLARE_REX_FUNC(sub_82A01A20);
DECLARE_REX_FUNC(sub_82A15060);
DECLARE_REX_FUNC(sub_82A153C0);
DECLARE_REX_FUNC(sub_82A21680);
DECLARE_REX_FUNC(sub_82A21700);
DECLARE_REX_FUNC(sub_82A21BA8);
DECLARE_REX_FUNC(sub_82A21BF0);
DECLARE_REX_FUNC(sub_82A21F70);
DECLARE_REX_FUNC(sub_82A26DF8);
DECLARE_REX_FUNC(sub_82A29D08);
DECLARE_REX_FUNC(sub_82A2BBD8);
DECLARE_REX_FUNC(sub_82A355E0);
DECLARE_REX_FUNC(sub_82A3A890);
DECLARE_REX_FUNC(sub_82A3AA08);
DECLARE_REX_FUNC(sub_82A3B540);
DECLARE_REX_FUNC(sub_82A3B690);
DECLARE_REX_FUNC(sub_82A3B7B0);
DECLARE_REX_FUNC(sub_82A3BAA8);
DECLARE_REX_FUNC(sub_82A3BE18);
DECLARE_REX_FUNC(sub_82A3BF50);
DECLARE_REX_FUNC(sub_82A3C2B8);
DECLARE_REX_FUNC(sub_82A3CC68);
DECLARE_REX_FUNC(sub_82A3DAB0);
DECLARE_REX_FUNC(sub_82A3DF50);
DECLARE_REX_FUNC(sub_82A3DF60);
DECLARE_REX_FUNC(sub_82A3E348);
DECLARE_REX_FUNC(sub_82A3E910);
DECLARE_REX_FUNC(sub_82A3EDA8);
DECLARE_REX_FUNC(sub_82A3F268);
DECLARE_REX_FUNC(sub_82A41520);
DECLARE_REX_FUNC(sub_82A416B8);
DECLARE_REX_FUNC(sub_82A42168);
DECLARE_REX_FUNC(sub_82A424A8);
DECLARE_REX_FUNC(sub_82A42760);
DECLARE_REX_FUNC(sub_82A42930);
DECLARE_REX_FUNC(sub_82A42AC0);
DECLARE_REX_FUNC(sub_82A42BA8);
DECLARE_REX_FUNC(sub_82A42CB8);
DECLARE_REX_FUNC(sub_82A44168);
DECLARE_REX_FUNC(sub_82A441F8);
DECLARE_REX_FUNC(sub_82A44850);
DECLARE_REX_FUNC(sub_82A44970);
DECLARE_REX_FUNC(sub_82A44B78);
DECLARE_REX_FUNC(sub_82A457B0);
DECLARE_REX_FUNC(sub_82A467D8);
DECLARE_REX_FUNC(sub_82A46D70);
DECLARE_REX_FUNC(sub_82A46DA0);
DECLARE_REX_FUNC(sub_82A46EA8);
DECLARE_REX_FUNC(sub_82A46FB0);
DECLARE_REX_FUNC(sub_82A47E28);
DECLARE_REX_FUNC(sub_82A4A3C8);
DECLARE_REX_FUNC(sub_82A4A600);
DECLARE_REX_FUNC(sub_82A4DAB0);
DECLARE_REX_FUNC(sub_82A4F0E0);
DECLARE_REX_FUNC(sub_82A4F7E0);
DECLARE_REX_FUNC(sub_82A50160);
DECLARE_REX_FUNC(sub_82A503C8);
DECLARE_REX_FUNC(sub_82A50820);
DECLARE_REX_FUNC(sub_82A53058);
DECLARE_REX_FUNC(sub_82A58008);
