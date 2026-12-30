# Build the Android client

For setup on the Thor, start with the [APK](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/Liberty-Native-1.0.0-arm64.apk) and [player guide](docs/guide.md). This page builds the public client from source. No game, private APK, local runtime, personal profile or DLL is a client build input.

## Source

Extract the [named source ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/Liberty-Native-1.0.0-Source.zip) or check out the [v1.0.0 tag](https://github.com/mubemu/Liberty-Native/tree/v1.0.0). Preserve file bytes. Download the separate [MubEmu Turnip 360 ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/MubEmu-Turnip-360.zip) and check [SHA256SUMS.txt](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/SHA256SUMS.txt). The matching [driver source](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/MubEmu-Turnip-360-Source.zip) includes the Mesa sources, build scripts and notices.

## Tools

The release was built on Windows x64 with Python 3.12, JDK 17, CMake 3.31.6, Ninja, Android platform 35, Android Build Tools 36.0.0 and NDK r29 (29.0.14206865). Put `java`, `javac`, `cmake` and `ninja` on PATH. Set `ANDROID_HOME` and `ANDROID_NDK_ROOT` to the SDK and NDK directories.

## Build

From the source root, use PowerShell with a fresh output path.

```powershell
python -B tools/build_android.py --driver D:\Inputs\MubEmu-Turnip-360.zip --output D:\Output\Liberty-unsigned.apk
```

The script compiles the Android resources, Java classes, SDL activity layer and Vulkan proxy. It adds the NDK C++ runtime, the original pinned driver, notices and the two local runtime fingerprints. It audits the asset and native-library inventory and checks 16 KB ZIP alignment. It makes no network requests.

For an installable APK, supply your own signing key outside the repository and add `--keystore` and `--alias`. Set `LN_STORE_PASS` and, if needed, `LN_KEY_PASS` in the build environment using a local secret manager. Keep passwords out of scripts and Git. A different signing certificate cannot update the official release in place.

```powershell
python -B tools/build_android.py --driver D:\Inputs\MubEmu-Turnip-360.zip --keystore D:\Keys\owner.p12 --alias owner --output D:\Output\Liberty-signed.apk
```

## Personal game runtime

The client starts without a runtime. To play, see [Build a personal runtime](native-port/README.md). The native overlay changes the renderer, presenter, frame generation and device integration in your existing build. The personal ZIP stays outside the source tree and must never be published.

[Dependency versions](DEPENDENCIES.md) · [Graphics and LSFG](LSFG_BUILD.md) · [Notices](THIRD_PARTY_NOTICES.md)
