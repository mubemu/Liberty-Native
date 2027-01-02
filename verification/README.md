# Liberty Native 1.1.1 on the AYN Thor

These are short runs on one physical Android 13 handheld with an Adreno 740. The [APK inventory](apk-inspection.json) identifies the signed release. We used a local USA retail 1.00 ISO and Title Update 8 for media ID `6AC07221`. Game files and device logs are excluded from the downloads.

## Frame delivery

Android's SurfaceFlinger provided presentation timestamps for the game's surface. Each rate uses elapsed time between unique presented buffers. The frame time in the last column is the 95th percentile. These runs used native output with no LSFG interpolation.

| Build and scene | Graphics and driver | Target | Sample | Mean FPS | 95th percentile |
| --- | --- | ---: | ---: | ---: | ---: |
| 1.1.0, parked at the docks | Original, Turnip 360 | 30 | 21 s | 20.42 | 50.58 ms |
| 1.1.0, dock maneuvers | Original, Turnip 360 | 30 | 62 s | 17.83 | 66.78 ms |
| **1.1.1, parked at the docks** | Original, Turnip 360 | 30 | 25 s | **30.00** | 33.72 ms |
| **1.1.1, dock maneuvers** | Original, Turnip 360 | 30 | 55 s | **30.00** | 33.45 ms |
| **1.1.1, dock exit** | Original, Turnip 360 | 60 | 76 s | **46.61** | 33.70 ms |
| **1.1.1, warehouse streets toward BOABO** | Original, Turnip 360 | 60 | 67 s | **35.71** | 33.72 ms |

The opening taxi position is the closest controlled comparison. Frame delivery rose about 47% there, with mean GPU utilization falling from about 99% to 74%. The dock exit interval starts after the taxi reset. It excludes the preceding approach to the water and the reset itself. Street routes, camera direction and traffic differed. Driving samples include turns, stops, collisions and coasting. The 60 FPS setting is a cap. Frame delivery can fall below it, particularly on busy streets. Shader and pipeline work or streaming can still cause occasional long frames.

Earlier 1.1.1 candidates also reached 29.92 FPS in a 119-second Original street run at a 30 FPS target. With the limit raised to 60, Original averaged 42.13 FPS near the docks and 40.55 FPS in town. Performance averaged 52.12 FPS near the docks and 42.28 FPS in town. These are separate runs on Turnip 360.

A separate clean install exercised **Use ISO in place** on the system driver. The first dock run averaged 27.11 FPS over 98 seconds with a 501 ms hitch. After restarting the game it averaged 29.82 FPS over 94 seconds with a 250 ms worst frame. The two runs followed different paths. Avoid treating the difference as an isolated effect of the cache.

## Setup and upgrades

- Installed the signed APK over the existing app, built the installed game on the Thor and checked the installed APK hash against the release. The final build reached Play in about 3 minutes 4 seconds. A repeat rebuild with intact objects returned to Play in under 3 seconds.
- A separate test installation built from the ISO on microSD using **Use ISO in place** in about 2 minutes 58 seconds. The app reopened its read-only grant after a process restart and streamed game data from the ISO. In this mode the ISO must remain accessible.
- Two earlier full copies from microSD back to the same card took about 8 minutes 40 seconds and 9 minutes 7 seconds including compilation. Write stalls were significant during the second run. The release keeps the original mapped reader with a shared buffer and allows compilation to overlap copying. These measurements do not establish a speedup for full copies.
- Installation times start with **Install and build** or **Build game**, after file selection. They exclude launching and shader preparation. On the in-place test, the counter reached 1,300 compiled shaders after about 55 seconds, then loaded from cache in about two seconds on the next launch. That count is a progress milestone, not a fixed total for every session.

## Package and source

- Confirmed Android v3 signing, the previous signing certificate, ARM64, version code 28, 16 KiB ZIP alignment and all 12 kit hashes. The APK includes the title-specific renderer and DXC. No game module, prepared game shader cache, ISO, title update or Lossless Scaling DLL is distributed.
- Rebuilt the native kit with CMake and Ninja in a separate workspace. Eleven kit files matched byte for byte. The only renderer difference was the 20-byte GNU build ID. Two independent Android DXC builds matched before stripping.
- Ran the [Java checks](HostChecks.java) with [check_release.py](../tools/check_release.py), including frame controls, graphics policy, update selection, invalid inputs, ISO link records, cache damage and cancellation.

These tests do not cover a full playthrough, long thermal sessions, DLC gameplay, LSFG output with a supported DLL, or other device families.
