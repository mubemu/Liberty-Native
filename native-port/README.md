# Native components

The [native build script](../mobile/build_tools.py) assembles an Android-only build from [the overlay](overlay.txt) and [pinned dependencies](sources.sha256). The complete 1.1.0 source archive includes `dependency-source` beside this directory. Run the [build instructions](../BUILDING.md) from the project root.

| Component | Purpose |
| --- | --- |
| [CMake entry point](src/CMakeLists.txt) | Android ARM64, Vulkan and native tool packaging |
| [Translator](src/translate.cpp) | Runs ReXGlue in private storage using the shipped project configuration |
| [Host build](src/glue/rexglue-sdk-main/gta4-recomp/CMakeLists.txt) | Compiles the installer and host adapters independently of the game |
| [Installer](src/glue/rexglue-sdk-main/gta4-recomp/src/install/gta4_installer.cpp) | Checks the retail pair and preserves original data archives |
| [Vulkan presentation](src/glue/rexglue-sdk-main/src/ui/vulkan/) | Frame delivery, timing and optional LSFG |
| [Frame backend](vendor/frames/bridge/) | Pinned Android bridge and integration |
| [Compiler kit](../mobile/kit.py) | Stages the restricted headers, link inputs and build tools |

New installations use the SDK's Xenos Vulkan plugin. It translates graphics commands during play. The 1.0.0 title-specific renderer required a separate set of prepared shader resources. Those resources and generated game implementations are excluded from this project and its APK. Verified existing 1.0.0 setups may continue using their installed runtime.

Native support libraries are loaded from the APK's extracted library directory. The launcher and game have separate Android processes. Only a verified app-private result is loaded as the game module. The disc, local build and optional LSFG data stay on the player's device.
