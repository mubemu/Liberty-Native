# Building the Android APK

**To play**, install the [signed APK](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-arm64.apk) and follow the [Android guide](docs/guide.md). The steps below build the installer itself. No disc, title update, prepared runtime, shader pack, game key, save or DLL is needed for either developer build.

## Developer tools

Use Python 3.11 or 3.12, JDK 17, Ninja, CMake 3.31.6, Android platform 35, Build Tools 36.0.0 and NDK r29 (29.0.14206865). Put Python, Java, Ninja and CMake on PATH. Set `ANDROID_HOME` and `ANDROID_NDK_ROOT`. Windows x64 is the tested build environment. Extract to a short path with the file bytes preserved. Use a new workspace outside the checkout.

Download the original [MubEmu Turnip 360 ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/MubEmu-Turnip-360.zip). The APK builder checks the driver hash. Choose one method below to create the compiler kit.

## Option A — Build the native kit from source

Extract the [complete source ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-Source.zip). GitHub's automatic source archives and the Git checkout omit the `dependency-source` folder. Copy that folder from the named archive if needed.

Obtain the matching `recomp-toolchain-v3.apk` from the [Android toolchain release](https://github.com/yassinsolim/mw3-recomp/releases/tag/toolchain-v3). Keep it outside the checkout. The packer checks its digest and uses only the pinned LLVM executable and compiler support files. It never installs that APK or copies its game logic.

The renderer also uses [Microsoft DirectX Shader Compiler v1.8.2505.1](https://github.com/microsoft/DirectXShaderCompiler/tree/v1.8.2505.1) with [Android build changes](mobile/dxc-android.patch). The [build script](mobile/build_dxc.py) checks the Git revisions of DXC and three submodules, exports those commits and builds the Windows table generators and the Android library. Use Git and an x64 LLVM-MinGW host toolchain. The release used LLVM-MinGW 21.1.8 from the 20251216 distribution.

Run from the extracted project root. Adjust the paths for your system. Choose a separate, empty working path for each build. The scripts create those directories.

```powershell
git clone --branch v1.8.2505.1 --depth 1 https://github.com/microsoft/DirectXShaderCompiler.git D:\dxc
git -C D:\dxc submodule update --init external/SPIRV-Headers external/SPIRV-Tools external/DirectX-Headers
python -B mobile/build_dxc.py --source D:\dxc --work D:\dxbuild --mingw D:\llvm-mingw\bin --jobs 6
```

Build the rest of the Android kit with the resulting shader compiler.

```powershell
python -B mobile/build_tools.py --work D:\ln-build --jobs 6 --llvm D:\inputs\recomp-toolchain-v3.apk --dxc D:\dxbuild\arm\lib\libdxcompiler.so
```

The builder checks [the dependency manifest](native-port/sources.sha256) and copies the [native overlay](native-port/overlay.txt) into the workspace. It builds the translator, runtime, title-specific Vulkan renderer, SDL, installer and host objects. Source inputs and generated outputs remain separate. See [native components](native-port/README.md) and [the compiler workflow](GENERATOR.md).

## Option B — Reuse the signed release's compiler kit

A launcher-only change can use a Git checkout and the official 1.1.1 APK. The recovery command reads exactly the twelve [approved compiler and runtime files](mobile/inputs.sha256), verifies each digest, and checks the toolchain and hook inventory. It does not run the APK. Use Option A for native or generator changes.

```powershell
python -B mobile/build_tools.py --work D:\ln-build --from-apk D:\inputs\Liberty-Native-1.1.1-arm64.apk
```

## Package

```powershell
python -B tools/build_android.py --mobile D:\ln-build\input --driver D:\inputs\MubEmu-Turnip-360.zip --output D:\ln-build\Liberty-unsigned.apk
```

This command builds the Vulkan driver proxy and Android launcher, generates a profile tied to the exact tools, checks the release inventory and aligns the APK. Choose a fresh output path. For a signed build, add `--keystore` and `--alias` with your local signing identity and provide `LN_STORE_PASS` in the environment. Set `LN_KEY_PASS` only when it differs. Keep signing materials outside the repository. A differently signed APK cannot be installed as an update over the official release.

## Verify

Check official downloads against [SHA256SUMS.txt](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/SHA256SUMS.txt). Run these checks on an APK with the unmodified release compiler kit.

```powershell
python -B tools/check_release.py D:\inputs\Liberty-Native-1.1.1-arm64.apk
```

The checks cover kit identity, graphics policy, frame settings, interrupted setup and invalid files. Optionally append `--update` and the path of a local multi-region Title Update 8 ZIP to exercise the positive selection check. The test reads the original and works on a temporary copy.

See the [verification notes](verification/README.md) for the physical AYN Thor tests. Locally rebuilt native libraries can have different linker build IDs. The recovery option always requires the exact release files.
