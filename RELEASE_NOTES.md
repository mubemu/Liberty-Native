Liberty Native 1.1.1 restores the title-specific Vulkan renderer from 1.0.0 and keeps the on-device ISO compiler. The game now prepares its own shaders locally.

**[Download Liberty Native 1.1.1 for ARM64](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-arm64.apk)** · [Checksums](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/SHA256SUMS.txt)

### Updating from 1.1.0

Install the APK over your existing app. Choose **Build game** once. A supported installation can rebuild from the files already on your device. Keep your app data, saves and driver settings in place.

### Faster first setup

1. Choose **Select ISO** and select your own USA Xbox 360 retail 1.00 disc image.
2. Select **Title Update 8** for media ID `6AC07221`. A ZIP containing the supported update also works.
3. In **Game files**, choose **Use ISO in place** under **Install mode** if available to skip the large file copy. Keep the original ISO available whenever you play. The default **Copy files** option lets you put the ISO away after installation.
4. Choose **Install and build**. Keep about 1.5 GiB free internally for compilation and allow space for any files you copy. Choose **Play game** after setup. Shader preparation takes extra time on the first launch.

The installer can build while files copy and reuse checked objects when rebuilding. No PC, separate compiler download or runtime ZIP is needed. The three graphics presets, LSFG defaults and built-in MubEmu Turnip 360 driver remain available. LSFG requires your own supported `Lossless.dll`.

### AYN Thor testing

A fresh in-place setup reached **Play game in about three minutes** on the test Thor. This excludes first-launch shader preparation. A full microSD copy took considerably longer. Cached rebuilds can finish in seconds when all inputs still match.

On Original with MubEmu Turnip 360, the signed build averaged **30.00 FPS** at the opening taxi position, up from **20.42 FPS** on 1.1.0. With Native 60 selected, it averaged **46.61 FPS** at the dock exit and **35.71 FPS** on the warehouse streets toward BOABO. These short driving samples include stops and turns. LSFG was inactive.

For steadier pacing, start with **Original** and **Native 30**. **Native 60** raises the limit. Busy streets can run below 60 FPS, and first visits can still hitch. See [measured frame rates and test conditions](https://github.com/mubemu/Liberty-Native/blob/v1.1.1/verification/README.md).

[Setup guide](https://github.com/mubemu/Liberty-Native/blob/v1.1.1/docs/guide.md) · [Complete source](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-Source.zip) · [Previous release](https://github.com/mubemu/Liberty-Native/releases/tag/v1.1.0)
