# Build inputs

| Component | Version or location |
| --- | --- |
| Android client | [Java, XML and native driver proxy](source/os/android/) |
| SDL Android host | [Bundled Java sources](source/sdl-java/) and [license](notices/SDL3-LICENSE.txt) |
| Java and Android | JDK 17, Android platform 35 and Build Tools 36.0.0 |
| Native build tools | Android NDK r29 (29.0.14206865), Ninja and CMake 3.31.6 |
| libadrenotools | `8fae8ce254dfc1344527e05301e43f37dea2df80` with vendored integration changes |
| liblinkernsbypass | `aa3975893d83ef1bc84c321ec60c65fbf1287887` |
| MubEmu Turnip 360 | [Original driver archive](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/MubEmu-Turnip-360.zip) and [corresponding source](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/MubEmu-Turnip-360-Source.zip) |
| Android Clang and LLD | 19.1.7 from the [toolchain-v3 release](https://github.com/yassinsolim/mw3-recomp/releases/tag/toolchain-v3). See [compiler pins](mobile/toolchain/pack.py). |
| ReXGlue and Xenia | Android SDK 0.9.0 integration, [source inventory](native-port/sources.sha256) and [native overlay](native-port/overlay.txt) |
| Vulkan shader translation | [XenosRecomp adaptation](native-port/src/glue/rexglue-sdk-main/src/graphics/gta4_native/mobile/) and [DXC v1.8.2505.1](https://github.com/microsoft/DirectXShaderCompiler/tree/v1.8.2505.1) with [pinned submodules](mobile/build_dxc.py) |
| Frame generation | PPSSPP-LSFG-Android `b2c37b9e4381c4b03049cd98878bd8bbaaa9fada` with the [Liberty presenter and Lollipop Native integration](LSFG_BUILD.md) |
| Barlow SemiBold | [SIL Open Font License](notices/OFL-Barlow.txt) |

The [named source ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/Liberty-Native-1.1.1-Source.zip) supplies the `dependency-source` folder. The release uses the [listed compiler inputs](mobile/inputs.sha256). See [Building the APK](BUILDING.md) and [component notices](THIRD_PARTY_NOTICES.md).
