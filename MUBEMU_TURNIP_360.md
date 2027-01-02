# MubEmu Turnip 360

Liberty uses the same optional Vulkan driver as [Lollipop Native](https://github.com/mubemu/Lollipop-Native), based on Mesa Turnip 26.3.3. The driver is unmodified. The Liberty integration handles hardware checks, driver selection, separate caches and startup recovery.

## Choosing a driver

**System driver** uses Android's driver. The built-in **MubEmu Turnip 360** option is available on a detected Adreno 740 with Android 12 or newer, KGSL, 64-bit ARM and 4 KB pages. The option is unavailable if the hardware cannot be identified. Import custom driver ZIPs only from sources you trust.

Choose a driver in **Drivers**, then start a new game session. The selection applies inside Liberty and leaves other apps alone. If a custom driver fails to start, **Use System once** lets you launch with the system driver while keeping your saved choice.

## Building

The APK includes the driver. Developers can rebuild the client with the [original driver ZIP](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/MubEmu-Turnip-360.zip). Its SHA-256 digest is `7e9bc50b75dfe6f68b1cd6b9b8e5f93dc4e57a50668c06308fbfe4ef647abdb4`.

The [matching driver source](https://github.com/mubemu/Liberty-Native/releases/download/v1.1.1/MubEmu-Turnip-360-Source.zip) includes Mesa, the local patch, build and packaging tools, architecture notes and licenses. See the [component notices](notices/MubEmu-Turnip-360-LICENSES.txt) and [Vulkan loader provenance](source/os/android/native/PROVENANCE.md).
