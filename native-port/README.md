# Building a personal runtime

This optional native source overlay adapts the prepared Liberty Android 1.0.1 build tree to the runtime expected by the public 1.0.0 client. The base version refers to an earlier development snapshot. The client version and the base version have different roles.

**You must supply the matching base and prepared support files.** They are not in the GitHub downloads. A stock ISO, an upstream desktop checkout or the Android APK alone cannot supply them. This is a local build workflow for owners who already have these inputs.

## Inputs

Use Windows x64 with Python 3.12 and a short path on NTFS. Extract the [source release](https://github.com/mubemu/Liberty-Native/releases/download/v1.0.0/Liberty-Native-1.0.0-Source.zip) or clone the tag. From its root, check your local base.

| Location under your base | Required content |
| --- | --- |
| `src` | Prepared Liberty Android 1.0.1 source and dependencies, including the matching ReXGlue SDK, your generated title sources and host shader tools |
| `baked` | Seven matching local shader build inputs listed in [inputs.json](inputs.json) |
| `tools` | Ninja and CMake 3.31.6 in `cmake-3.31.6-windows-x86_64/bin` |
| `android-ndk-r29` | Android NDK 29.0.14206865 |
| `llvm-mingw-20251216-ucrt-x86_64` | Matching Windows toolchain |

You also need your matching prepared Liberty setup `Resources` folder. The ZIP packer verifies the whole folder against one aggregate fingerprint. Preserve file names, bytes and line endings. Point it directly at the prepared folder, with no extra enclosing directory.

## Compile

Choose a new output folder outside the base and checkout. The build checks the base files before copying, applies the overlay to the copy, and links the existing tool directories with Windows junctions. Keep the original tools installed. Treat those links as read-only.

```powershell
python -B native-port/build_runtime.py D:\Liberty\base D:\Liberty\local --jobs 6
```

The script builds six ARM64 modules, checks the frame-generation outputs and writes the stripped libraries to `D:\Liberty\local\stage`. An existing matching 1.0.0 stage can also be used directly. The APK accepts a complete set from either supported build. Mixing modules is rejected.

## Prepare the ZIP

```powershell
python -B tools/prepare_runtime.py --stage D:\Liberty\local\stage --resources D:\Liberty\Resources --out D:\Liberty\Liberty-runtime.zip
```

Use a fresh output file on an NTFS volume outside the repository. The packer normalizes the GNU build identifier in an in-memory copy of each module, checks the resulting bytes against the app manifest and verifies the support tree. It leaves your original inputs alone.

Copy the ZIP to the Thor and choose **Files → Import runtime**. Keep this file private. Never upload the runtime, game files or support resources to GitHub. [Finish setup](../docs/guide.md)

## When a build fails

- **Unexpected file** means the base or overlay differs from the reviewed snapshot. Use an unmodified matching tree and preserve line endings.
- **Modules differ** means the toolchain or generated inputs produced another runtime. Compare the native build log and verify the inputs. The client loads only reviewed sets.
- **Incomplete setup resources** means the support folder is missing files, contains extra files or uses a different revision. Check its directory level and use the original byte-preserved files.
- The Android client and its developer build are independent of this native tree. [Build the client](../BUILDING.md) without supplying any game data.
