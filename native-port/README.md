# Native components

The [native build script](../mobile/build_tools.py) assembles an Android-only build from [the overlay](overlay.txt) and [pinned dependencies](sources.sha256). The complete 1.1.1 source archive includes `dependency-source` beside this directory. Run the [build instructions](../BUILDING.md) from the project root.

| Component | Purpose |
| --- | --- |
| [CMake entry point](src/CMakeLists.txt) | Android ARM64, Vulkan and native tool packaging |
| [Translator](src/translate.cpp) | Runs ReXGlue in private storage using the shipped project configuration |
| [Host build](src/glue/rexglue-sdk-main/gta4-recomp/CMakeLists.txt) | Compiles the installer and host adapters independently of the game |
| [Installer](src/glue/rexglue-sdk-main/gta4-recomp/src/install/gta4_installer.cpp) | Checks the retail pair and preserves original data archives |
| [Vulkan presentation](src/glue/rexglue-sdk-main/src/ui/vulkan/) | Frame delivery, timing and optional LSFG |
| [Frame backend](vendor/frames/bridge/) | Pinned Android bridge and integration |
| [Compiler kit](../mobile/kit.py) | Stages the restricted headers, link inputs and build tools |

The Android build uses the [title-specific Vulkan renderer](src/glue/rexglue-sdk-main/src/graphics/gta4_native/) from the 1.0.0 line. The [on-device shader path](src/glue/rexglue-sdk-main/src/graphics/gta4_native/mobile/disc_shaders.cpp) reads shader containers registered by the local game, checks their interfaces and compiles them to SPIR-V with XenosRecomp and DXC. The public table contains compatibility fingerprints and interface information. No prepared game shader pack is included.

With **Use ISO in place**, the launcher retains read permission for the selected document. The game loads its verified local executable and title update, then redirects its game data drives to a read-only disc device. Update, save and DLC locations stay separate.

Native support libraries are loaded from the APK's extracted library directory. The launcher and game have separate Android processes. Only a verified app-private result is loaded as the game module. The disc, local build and optional LSFG data stay on the player's device.
