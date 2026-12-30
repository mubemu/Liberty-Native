# Frame generation

The Android client includes the launcher, live controls and importer. The Vulkan implementation is built with the [personal runtime](native-port/README.md). The optional compatible `Lossless.dll` comes from the player. The Android bridge uses it as data and does not execute Windows code.

## Default controls

| Control | Value |
| --- | --- |
| Frame rate | 30 + LSFG 2× |
| Pacing | Synced |
| Present lead | 8.3 ms |
| Flow scale | 100% |
| Motion | Quality |
| History | Strict |
| Trail guard | On |

Select **Graphics → Restore frame defaults** inside **LSFG settings**, or open **Back → Frame settings** during play, press **X** and apply with **Start**. The launcher and game share [the same preference record](source/os/android/app/src/main/java/com/libertyrecomp/FrameOptions.java). Missing or incomplete preferences fall back to these values.

The 30 FPS mode targets one generated frame between eligible originals. The source rate drops back to native 30 FPS if the optional file is absent. The 60 FPS input mode requires a compatible 120 Hz display to generate at 2×. A displayed frame can still be dropped even after Android accepts a submission.

## Integration

The native build combines the [pinned sources](native-port/vendor/frames/pinned/), [bridge](native-port/vendor/frames/bridge/), [timing and motion adapters](native-port/vendor/frames/adapters/) and [Liberty presenter](native-port/src/glue/rexglue-sdk-main/src/ui/vulkan/). It checks the generated outputs against [the reviewed hashes](native-port/frames-outputs.json). No DLL is needed to compile.

The first valid game image seeds motion history. An interruption or a recreated swapchain resets that history. The presenter maintains separate counts for original and generated submissions. The launcher and second-screen dashboard do not record a session log.

[Source provenance](notices/lsfg-vk-ANDROID.md) · [License](notices/lsfg-vk-LICENSE.md)
