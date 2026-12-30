# Build inputs

| Component | Version or location |
| --- | --- |
| Android client | [Java, XML and native driver proxy](source/os/android/) |
| SDL Android host | [Bundled Java sources](source/sdl-java/) and [license](notices/SDL3-LICENSE.txt) |
| Java and Android | JDK 17, Android platform 35 and Build Tools 36.0.0 |
| Native build tools | Android NDK r29 (29.0.14206865), Ninja and CMake 3.31.6 |
| libadrenotools | `8fae8ce254dfc1344527e05301e43f37dea2df80` with vendored integration changes |
| liblinkernsbypass | `aa3975893d83ef1bc84c321ec60c65fbf1287887` |
| MubEmu Turnip 360 | [Original driver archive](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/MubEmu-Turnip-360.zip) and [corresponding source](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/MubEmu-Turnip-360-Source.zip) |
| Optional native overlay | [Base file hashes](native-port/source-lock.json), [vendor inputs](native-port/vendor-lock.json) and [local shader input fingerprints](native-port/inputs.json) |
| Optional LSFG integration | PPSSPP-LSFG-Android `b2c37b9e4381c4b03049cd98878bd8bbaaa9fada` with Liberty and Lollipop integration [details](LSFG_BUILD.md) |

The client build reads no runtime, user saves, disc data or proprietary DLL. The personal runtime command uses a separate existing build tree. See the [build guide](BUILDING.md) and [local runtime requirements](native-port/README.md).
