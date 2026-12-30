# Building the game on Android

Liberty uses the Lollipop Native on-device workflow with a Liberty-specific ReXGlue project, host adapters, Xbox service checks and installer. The Android package carries the compiler and runtime. It accepts no externally supplied compiled game module for a new build.

## From disc to Play

1. [SafSourceCopy](source/os/android/app/src/main/java/com/libertyrecomp/SafSourceCopy.java) reads documents selected through Android. A compatible provider supplies a read-only disc descriptor. Other providers use a bounded temporary copy.
2. [TitleUpdate](source/os/android/app/src/main/java/com/libertyrecomp/TitleUpdate.java) selects the verified Title Update 8 package, including from a multi-region ZIP. Archive entry names never become extraction paths. The [native installer](native-port/src/glue/rexglue-sdk-main/gta4-recomp/src/install/gta4_installer.cpp) validates the retail base and update together before publishing game data.
3. [GameBuild](source/os/android/app/src/main/java/com/libertyrecomp/GameBuild.java) copies the executable pair to a private workspace, compares the file identities, and repeats the native compatibility check. Build inputs and tools stay separate.
4. The [ARM64 translator](native-port/src/translate.cpp) loads the [manifest](mobile/hooks/gta4_manifest.toml) and generates C++ from the player's local copy. The generated registration function walks the existing dispatch table. [MobileGenerator](source/os/android/app/src/main/java/com/libertyrecomp/MobileGenerator.java) checks eleven hook inputs and the expected output hashes before writing the local adapter unit.
5. [MobileBuilder](source/os/android/app/src/main/java/com/libertyrecomp/MobileBuilder.java) runs Clang and LLD from the installed native directory. It prepares shared headers once per compilation session and schedules up to five compiler workers. Memory and thermal limits can reduce that number.
6. [MobileLink](source/os/android/app/src/main/java/com/libertyrecomp/MobileLink.java) checks the ARM64 shared object, its startup export, approved dependencies and Xbox service imports. [BuildReceipt](source/os/android/app/src/main/java/com/libertyrecomp/BuildReceipt.java) checks the game identity again and publishes a read-only module using an atomic receipt.

## Resume and upgrades

The recipe binds the tool hashes, compiler flags and Java build logic. Translation reuse requires the same recipe, input pair, header and source inventory. Each compiled object has a receipt containing its source and output hashes. A partial or changed object is compiled again. A successful build removes the temporary workspace. A paused build retains the translation and finished objects for the next attempt.

An active result must match both the current recipe and game inputs. Rebuilding does not retire the previous result until the new one has been validated and published. Android backup is disabled. User-selected game data may be on a card, while executable code is kept in internal, private storage.

## Distribution

The [compiler kit list](mobile/inputs.sha256) covers six ARM64 tools or libraries and five support resources. The C++ runtime, proxy and optional driver have separate packaging checks. The compiler archive contains selected headers and Android platform stubs. The generator archive contains settings, host declarations and checked edits. The link archive contains host adapters, support libraries and an export map.

No ISO, title update, translated game implementation, proprietary game archive, prepared shader cache or Lossless Scaling DLL belongs in a public build. See [verification](verification/README.md) for the limits of the 1.1.0 checks.
