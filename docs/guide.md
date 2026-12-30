# Setting up Liberty Native

The [public Android app](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/Liberty-Native-1.0.0-arm64.apk) runs on ARM64 devices with Android 10 or newer and Vulkan 1.2. The AYN Thor is the target. Game performance and custom driver support vary by device.

## What you need

| Input | Where it comes from |
| --- | --- |
| Liberty Native 1.0.0 APK | [GitHub release](https://github.com/mubemu/Liberty-Native/releases/tag/v1.0.0) |
| Personal runtime ZIP | [Build locally on Windows](../native-port/README.md) using a matching prepared Liberty Android tree, its generated modules and support resources |
| Base game | Your compatible USA Xbox 360 GTA IV disc image (`.iso`) |
| Title Update 8 | Your matching update, version 0.0.8.5 |
| Frame generation | Optional compatible `Lossless.dll` from your own installation |

**Check the runtime prerequisite first.** The source download includes the complete Android client and the changes for the native build. You must already have the prepared 1.0.1 base and matching resource set, or a compatible local 1.0.0 native build and those resources. The tools do not generate these inputs from a retail ISO. GitHub's source ZIP and the GPU driver ZIP cannot be imported as the runtime.

## On your PC

Follow [Building a personal runtime](../native-port/README.md). Transfer the resulting runtime ZIP to a local folder on the Thor. Keep it private. The Android app checks its contents when importing. Leave at least 500 MB free on internal storage for this step, plus space for the game, update and temporary installation files.

## On the Thor

1. Install the APK. The first launch opens **Files**.
2. Choose **Import runtime** and select the ZIP from your PC. Wait for **Step 2 / Install your game**.
3. Choose **Install location**. This selects a folder for the game. Existing files stay where they are.
4. Use **Choose file** for the base ISO and Title Update 8. The two episode inputs are optional.
5. Choose **Install**. Keep the app open and the original files accessible until installation finishes. When the status reads **Ready to play**, choose **Play**.

![The game installer after a verified runtime import](../UI-previews/install.png)

## Controls

| Action | Control |
| --- | --- |
| Switch launcher tabs | LB / RB |
| Confirm selection | A |
| Start from the launcher | Start |
| Open the game menu | Back |
| Switch between Output and Motion in Frame settings | LB / RB |
| Apply frame changes | Start |
| Select frame defaults | X, then Start |
| Cancel changes | B |

**Play → Cocoon & shortcuts** adds a game shortcut. **Play → Second screen** configures the lower display on supported devices.

## Graphics and frame generation

| Preset | Scene | Distance and traffic | Reflections |
| --- | --- | --- | --- |
| Original | 720p | 100% | Original |
| Balanced | 720p | 90% | Reduced |
| Performance | 540p scaled to 720p | 75% | Reduced |

Begin with Original. Try Balanced in crowded areas or Performance when the GPU needs more headroom. Driver and preset changes apply to the next game session. Use **System** if a custom driver fails. [Driver details](../MUBEMU_TURNIP_360.md)

**Graphics → Lossless.dll setup** opens the file picker. Use a compatible owner-supplied file. The app reads its resources as data. It never runs Windows code. Without the optional file, the default game rate remains 30 FPS.

**Graphics → LSFG settings** restores to 30 + LSFG 2×, Synced, 8.3 ms present lead, 100% flow, Quality motion, Strict history and Trail guard on. During play use **Back → Frame settings**. The faster 60 + LSFG 2× mode needs a compatible 120 Hz display. Output is a target. Frames submitted to Android can differ from frames actually displayed.

## Updates and recovery

- The public package ID is `com.mubemu.libertynative`. Keep this installation in place when updating. Uninstalling or clearing its storage can erase local saves and installed data.
- Earlier development packages use separate app storage. Installing this client leaves them in place. The public client cannot see their saves or settings.
- If the runtime is rejected, check the source version and resources, build the full ZIP again, then retry. Never combine libraries from different builds.
- If setup is interrupted, reopen **Files** and select the original documents again. A pending runtime import is separate from the saved game.
- For help, include the device, Android version, preset, driver and exact error message. Keep personal files, game data, runtime archives, save data and DLLs off public issues.
