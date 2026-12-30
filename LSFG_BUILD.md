# Frame generation

Open **Frame generation → LSFG data**. Select a supported `Lossless.dll` from your own copy of Lossless Scaling or a folder containing one matching file. The app verifies and stores a private copy. It reads the required data without executing Windows code. The APK contains the Android Vulkan backend and controls.

## Liberty defaults

| Control | Default |
| --- | --- |
| Frame rate | 30 + LSFG 2× |
| Pacing | Synced |
| Present lead | 8.3 ms |
| Flow scale | 100% |
| Motion | Quality |
| History | Strict |
| Trail guard | On |

Use left and right to adjust options. **X** restores the defaults in the editor. **Start** or **Apply** saves the changes. **B** cancels edits. Unsupported combinations are disabled. A missing or incompatible import falls back to the selected native rate. At the defaults that means a 30 FPS target. The displayed output target is not a measured frame rate.

The first valid image seeds motion history. A swapchain change resets it. The presentation path counts game and generated frames separately. The 60 + LSFG 2× option needs a suitable 120 Hz surface.

## Source

The [bridge](native-port/vendor/frames/bridge/), [pacing adapters](native-port/vendor/frames/adapters/) and [Vulkan presenter](native-port/src/glue/rexglue-sdk-main/src/ui/vulkan/) are built with the [native runtime](native-port/README.md). The same launcher and live settings record is preserved across app upgrades.

[Source credits](notices/lsfg-vk-ANDROID.md) · [License](notices/lsfg-vk-LICENSE.md)
