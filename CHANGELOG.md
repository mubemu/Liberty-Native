# Changes

## 1.1.1

- Restore the 1.0.0 title-specific Vulkan renderer for Android builds made from an ISO. Compile the player's shaders locally on first use and cache them for future launches.
- Reuse uploaded font textures, retain recently visited textures when memory permits and display shader preparation progress.
- Offer **Use ISO in place** on compatible Android file providers. **Copy files** stays the default.
- Start compilation during a full install where memory and temperature allow. Check saved compiler objects on rebuild and relink a complete set directly.
- Reduce APK download size and verify an existing TurnipZ installation before downloading the same files again.
- Keep the three presets, controller navigation, LSFG settings and native 30 and 60 FPS options.

## 1.1.0

- Build directly on Android from a supported USA Xbox 360 retail disc and Title Update 8.
- Read compatible ISO documents directly and select the matching update from a multi-region ZIP.
- Pause and resume compilation. Validate the module and input pair before enabling Play.
- Use Xenos Vulkan for new builds and retain the verified older runtime for matching 1.0.0 installs.
- Adopt Lollipop Native's two-panel launcher, Barlow type, controller prompts and settings editors in Liberty colors.
- Keep three graphics presets, the saved LSFG profile, second-screen options and built-in MubEmu Turnip 360.
- Add native and compiler dependency sources to the named release ZIP.

## 1.0.0

The [first public release](https://github.com/mubemu/Liberty-Native/releases/tag/v1.0.0) introduced the launcher, local runtime setup, Vulkan driver selection, frame generation and Thor display controls.
