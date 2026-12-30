# Changelog

## 1.0.0 · 30 December 2026

First public Android ARM64 client for AYN Thor.

- Separated the Android launcher and GPU driver from the local title runtime. Added an offline runtime packer and a two-step setup screen.
- Simplified graphics to Original, Balanced and Performance with a 75% minimum view distance and traffic setting.
- Adapted Lollipop Native's Vulkan presentation, frame controls and 2× frame generation to Liberty's rendering path. Changed the default present lead to 8.3 ms and history to Strict.
- Added the optional MubEmu Turnip 360 driver with compatibility checks, separate caches and a system-driver recovery option.
- Added live frame controls, a second-screen dashboard, an optional FPS overlay and launcher shortcuts.
