# Liberty Native

An unofficial Android port of *Grand Theft Auto IV* for the AYN Thor.

**[Download the 1.1.0 APK](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/Liberty-Native-1.1.0-arm64.apk)** · [Release notes](https://github.com/mubemu/Liberty-Native/releases/tag/v1.1.0) · [Checksums](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/SHA256SUMS.txt)

## First setup

1. Install the APK and choose **Select ISO**. Pick your USA Xbox 360 retail 1.00 disc image.
2. Choose **Title Update 8**. Select the package for media ID `6AC07221`, the ZIP containing it, or the matching `default.xexp`.
3. Choose **Install and build**. Keep the app open while it compiles on your device. You can pause and resume compilation.
4. Choose **Play game**. The finished build is saved privately on your device.

You need your own game and update, space for the installed game, and around 1.5 GiB of working space on internal storage. A file provider that cannot read the image directly may require space for a temporary copy. **No PC or runtime ZIP is required to play.**

<img src="UI-previews/setup.png" width="700" alt="Liberty Native launcher with Select ISO highlighted">

**Upgrading from 1.0.0** — Install over the existing app to keep your files. If you see **Build game**, use the installed files. A verified 1.0.0 runtime can still launch a matching older installation.

## Settings

- **Graphics** offers Original, Balanced and Performance. Original is the default.
- **Frame generation** keeps the saved LSFG profile. Import a supported `Lossless.dll` under **LSFG data** to enable it. With no compatible data the default is a native 30 FPS target.
- **Drivers** starts with the system Vulkan driver. [MubEmu Turnip 360](MUBEMU_TURNIP_360.md) is built in for supported devices.
- **Settings** controls the FPS overlay and second display.

[Player guide](docs/guide.md) · [Menu screenshots](UI-previews/README.md) · [Frame generation](LSFG_BUILD.md) · [Changes](CHANGELOG.md)

## Compatibility

Android 10 or later, ARM64 and Vulkan 1.2 are required. Fresh builds use the Xenos Vulkan backend. The Android toolchain was exercised with an existing translation. **A full retail-disc install, gameplay and FPS on the Thor have not been verified for 1.1.0.**

## Source

Download the [complete source ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/Liberty-Native-1.1.0-Source.zip) for the native dependencies. See [Building the APK](BUILDING.md), [the on-device compiler](GENERATOR.md), [dependency versions](DEPENDENCIES.md), [credits](THIRD_PARTY_NOTICES.md) and [license](COPYING).

The downloads exclude game files, title updates, generated game code, private setup resources and Lossless Scaling. This independent project is unaffiliated with Rockstar Games, Take-Two Interactive, Microsoft, AYN or Lossless Scaling.
