# Playing on Android

Use the [1.1.0 ARM64 APK](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.0/Liberty-Native-1.1.0-arm64.apk) on a Vulkan 1.2 device running Android 10 or newer. Setup runs on the device. No computer, separate compiler, runtime pack or network connection is needed.

## Before you start

| Item | What to choose |
| --- | --- |
| Disc image | Your Xbox 360 GTA IV USA retail 1.00 ISO |
| Update | Title Update 8 for media ID `6AC07221` |
| Storage | Enough for the game and any episodes, plus 1.5 GiB free internally for the first build |
| Optional frame generation | Your own supported `Lossless.dll` |

The ISO alone does not include the required update. Keep the two inputs available as separate files. For the update you can use the original supported package, a ZIP containing that package, or the matching raw `default.xexp`. A ZIP of the whole disc is unsupported.

## Install and build

1. To install on microSD, open **Game files → Install location** first. Choose a mounted card with enough free space. Saves and compiler files stay internal. Switching locations leaves the previous installation in place.
2. Choose **Select ISO** from the main menu or **Disc image** in **Game files**. Use the Android document picker. A local file is best. If the provider cannot give direct access, setup stages a temporary copy and needs additional space approximately the size of the ISO.
3. Select **Title Update 8**. The app can pick the right package out of a multi-region ZIP without extracting unrelated files.
4. Choose **Install and build**. Installing copies and checks game files. Compiling runs the translation, compiler and linker locally. Keep the app open. Setup adjusts how many compiler jobs run together based on free memory, heat and power saving.
5. Choose **Play game** when setup finishes. Only the installed files and the local build are used on future launches.

<img src="../UI-previews/install.png" width="700" alt="Game files showing the disc and title update as required">

### Pausing or retrying

**Cancel installation** stops the initial file transfer. Start that copy again when ready. **Pause build** keeps the completed compilation work. Choose **Resume build** to continue. An interrupted translation or link restarts that step. Completed compiler outputs are checked before reuse.

If setup reports insufficient space, free space on the selected game volume and internally. If a compiler worker stops, close other apps and try **Resume build**. If the app asks for another disc, check the edition and update. **Clear selection** discards pending copies only. It leaves the selected originals and the installed game alone.

**Rebuild game** recompiles an installed game. A replacement becomes active after validation. If the original ISO grant expires before installation, select it again.

## Updating and optional episodes

Install 1.1.0 over 1.0.0. Avoid uninstalling or clearing app data, which can remove local saves, imported files and game data. Existing verified 1.0.0 setups retain their original launch path. If the launcher offers **Build game**, it can compile from a verified installed retail pair. If the installed files do not match the supported pair, select your original ISO and update.

Choose either episode package in **Game files** when installing the base game, or choose episodes afterward and use **Install episodes**. The base game and supported title update are required.

## Controls and graphics

Use the D-pad or left stick to move and A to select. B returns or cancels edits. On a settings editor, X restores defaults and Start applies changes. Touch works on the same rows, arrow controls and footer buttons.

| Preset | Viewing distance and traffic |
| --- | --- |
| Original | 100%, the default |
| Balanced | 90% |
| Performance | 75%, with lighter texture filtering |

Fresh on-device builds use Xenos Vulkan. The earlier prepared runtime used a different renderer. Settings and performance can differ between them. Start with **System driver**. On a supported Thor, **Drivers** also offers **MubEmu Turnip 360**. A failed graphics startup offers the system driver for one launch.

**Frame generation → LSFG data** accepts a file or a folder containing one supported DLL. Use **Apply** to save the frame settings. [See the default profile and fallback behavior](../LSFG_BUILD.md). **Settings** controls the FPS overlay and second screen. **Add to Cocoon** provides the alternate icon and Android shortcut.

## What has been tested

Release checks cover Android installation and upgrade, input handling, controller navigation, setup validation and compilation from an existing translation. The complete ISO-to-gameplay path and Thor frame rates have not been verified for this version.
