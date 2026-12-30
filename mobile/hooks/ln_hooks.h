#pragma once
#include <bit>
#include <cstdint>
#include "gta4_mouse_aim_policy.h"
// Handheld adapters, implemented by the native bridge.
namespace ln {
bool NativeRenderer();
float DistanceLimit(uint8_t*);
bool SlidersOwned(uint8_t*);
uint32_t SliderPosition(uint8_t*,int32_t,uint32_t);
uint8_t SliderDisplay(uint8_t*,int32_t,uint32_t);
double SliderStart(double,double);
bool ModernWorld();
float Preload(uint8_t*,uint32_t,uint32_t,double,double,float);
void Classify(uint8_t*,uint32_t,uint32_t,double,uint32_t);
bool Deadlines(uint8_t*,uint32_t);
uint64_t Rank(uint32_t);
bool Before(uint64_t,uint32_t,uint64_t,uint32_t);
gta4::input::MouseRotation Rotate(uint8_t*,uint32_t,uint32_t,double,bool=true);
void ApplyMouse(uint8_t*,uint32_t,const gta4::input::MouseRotation&,uint32_t,uint32_t,uint32_t,uint32_t);
float MouseFloat(uint8_t*,uint32_t);
bool HoldingAim(uint8_t*,uint32_t);
void StoreMouse(uint8_t*,uint32_t,uint32_t);
}
namespace gta4::frontend_menu { void DrawSliders(PPCContext&,uint8_t*); }
