# Liberty Native

An unofficial Android port of *Grand Theft Auto IV* for the AYN Thor.

**[Download the 1.0.0 APK](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/Liberty-Native-1.0.0-arm64.apk)** · [Release notes](https://github.com/mubemu/Liberty-Native/releases/tag/v1.0.0) · [Checksums](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/SHA256SUMS.txt)

## First setup

**You need a Windows PC and a matching prepared Liberty build tree.** The public APK runs a personal ARM64 runtime. An Xbox 360 ISO alone is insufficient. [Check the required inputs](docs/guide.md) before installing.

1. [Build your runtime ZIP](native-port/README.md) on the PC and copy it to the Thor.
2. Install the APK. Open **Files → Import runtime** and choose your ZIP.
3. Select your own USA Xbox 360 disc image and Title Update 8. Choose **Install**, then **Play**.

<img src="UI-previews/setup.png" width="640" alt="Liberty Native opening on Files with Import runtime and PC setup guide">

## Graphics

Choose **Original**, **Balanced** or **Performance**. The app includes **MubEmu Turnip 360** for compatible Adreno 740 devices. Open **Drivers** to switch between the built-in and system drivers.

Frame generation uses the Lollipop Native Vulkan integration. Import your own compatible `Lossless.dll` under **Graphics** to enable 30 FPS with LSFG 2×. Without it, the default is native 30 FPS.

[Setup guide](docs/guide.md) · [Menu previews](UI-previews/) · [Source and build instructions](BUILDING.md) · [Credits](THIRD_PARTY_NOTICES.md)
