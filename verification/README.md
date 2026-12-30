# Liberty Native 1.1.0 checks

[APK details and hashes](apk-inspection.json) cover the signed public build. The [Java checks](HostChecks.java) run with [tools/check_release.py](../tools/check_release.py). The source archive excludes private inputs, compiled game implementations and test fixtures.

| Area | Coverage |
| --- | --- |
| Package | Android ARM64, version code 27, Android v3 signature, 1.0.0 signer match, ZIP alignment, driver and nested kit inventories |
| Android installation | Clean install and in-place upgrade from 1.0.0 in the Android emulator |
| Launcher | Controller navigation, touch, three presets, frame profile, Apply, Cancel, Defaults, persistence after process restart, second display settings, shortcuts and Android file picker |
| Setup | Selection of a matching Title Update 8 from a multi-region ZIP, rejection of an invalid disc image, rejection of an invalid executable by the translator |
| Native kit | Clean CMake and Ninja build, matching tool and runtime hashes, verified extraction from the signed APK |
| Compilation | ARM64 compilation and linking from an existing local translation, including the startup and hook units |
| Recovery | Host-side stop and resume, rejection of a changed update, incomplete translation detection, recompiling only one damaged object |
| Loading | Android linker, read-only publication and loading of the module, SDL, runtime and Xenos Vulkan libraries in an isolated test app |

The test device was an Android emulator with ARM64 translation. Test inputs were kept outside the release. No retail ISO was available. The supported ISO-to-translation step, starting a game from that disc, playing through the city, performance, heat, physical controls, dual-screen hardware, the optional driver and LSFG output on the Thor remain unverified for this version. Frame targets in the menu are settings.
