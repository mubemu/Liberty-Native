Liberty Native now builds the game on your Android device. The launcher uses the same two-panel layout and controller navigation as Lollipop Native.

**[Download Liberty Native 1.1.0 for ARM64](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/Liberty-Native-1.1.0-arm64.apk)**

### First setup

1. Choose **Select ISO** and select your USA Xbox 360 retail 1.00 disc image.
2. Select **Title Update 8** for media ID `6AC07221`. A ZIP containing the supported update also works.
3. Choose **Install and build**. Leave the app open. You can pause compilation and resume it later.
4. Choose **Play game**.

No PC or separate runtime download is required. Keep space for the installation and about 1.5 GiB of internal working space. Game data, the title update and the optional Lossless Scaling file must come from you.

### Changes

- Added offline ARM64 compilation, progress, pause, resume and verification before launch.
- Simplified graphics to three presets and kept the existing LSFG controls, user defaults and optional MubEmu Turnip 360 driver.
- Added support for multi-region Title Update 8 ZIPs. Only the matching update is staged.
- Preserved a launch path for verified 1.0.0 installations. Install over the old app to retain app data.

### Testing

Android installation, the 1.0.0 upgrade, menu controls, saved settings, update selection, rejection of an invalid ISO, native linking and library loading were checked in an emulator. Compiler tests used an existing translation. Fresh builds use the Xenos Vulkan renderer. **The complete path from a real disc to gameplay and Thor performance remains unverified.**

[Setup guide](https://github.com/mubemu/Liberty-Native/blob/v1.1.0/docs/guide.md) · [Complete source](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/Liberty-Native-1.1.0-Source.zip) · [Checksums](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/SHA256SUMS.txt) · [Previous release](https://github.com/mubemu/Liberty-Native/releases/tag/v1.0.0)
