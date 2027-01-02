# Liberty Native

An unofficial Android port of *Grand Theft Auto IV* for the AYN Thor.

**[Download the 1.1.1 APK](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-arm64.apk)** · [Release notes](https://github.com/mubemu/Liberty-Native/releases/tag/v1.1.1) · [Checksums](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/SHA256SUMS.txt)

## Updating

Install 1.1.1 over the existing app. Keep your data and saves. When upgrading from 1.1.0, choose **Build game** once to use the restored Vulkan renderer with your installed files. You can keep a verified 1.0.0 setup if its matching runtime is already installed.

## First setup

1. Choose **Select ISO** and pick your USA Xbox 360 retail 1.00 disc image.
2. Choose **Title Update 8** for media ID `6AC07221`. Select the package, a ZIP containing it or the matching `default.xexp`.
3. Choose an **Install mode** if your provider offers one. **Copy files** lets you put the ISO away after installation. **Use ISO in place** skips the large copy. Keep the original ISO in place and accessible whenever you play.
4. Choose **Install and build**. Leave the app open. You can pause compilation and resume it later.
5. Choose **Play game**. The first launch prepares shaders from your game. Subsequent launches reuse them.

Keep about 1.5 GiB free internally for the compiler and enough space for your chosen installation. Some file providers require space for a temporary copy. You supply the game and update. **No PC, runtime ZIP or separate compiler download is required.**

<img src="UI-previews/setup.png" width="700" alt="Liberty Native launcher with Select ISO highlighted">

## Settings

- **Graphics** offers Original, Balanced and Performance. Original is the default. For a higher frame rate, try Performance with **Native 60**. Expect some streets to run below 60 FPS.
- **Frame generation** keeps the saved LSFG profile. Import a supported `Lossless.dll` under **LSFG data** to enable it. With no compatible data the default is a native 30 FPS target.
- **Drivers** starts with the system Vulkan driver. [MubEmu Turnip 360](MUBEMU_TURNIP_360.md) is built in for supported devices.
- **Settings** controls the FPS overlay and second display.

[Player guide](docs/guide.md) · [Menu screenshots](UI-previews/README.md) · [Frame generation](LSFG_BUILD.md) · [Changes](CHANGELOG.md)

## Compatibility

Android 10 or later, ARM64 and Vulkan 1.2 are required. In-app builds use the 1.0.0 title-specific Vulkan renderer adapted for local shader compilation. See the [Thor test results and limits](verification/README.md).

## Source

Download the [complete source ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-Source.zip) for the native dependencies. See [Building the APK](BUILDING.md), [the on-device compiler](GENERATOR.md), [dependency versions](DEPENDENCIES.md), [credits](THIRD_PARTY_NOTICES.md) and [license](COPYING).

The downloads exclude game files, title updates, generated game code, private setup resources and Lossless Scaling. This independent project is unaffiliated with Rockstar Games, Take-Two Interactive, Microsoft, AYN or Lossless Scaling.
