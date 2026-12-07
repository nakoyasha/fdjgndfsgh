# Modern Android port

`handheld/project/android_modern/` is a Gradle + CMake project that builds the
game for current Android. The legacy `handheld/project/android` (ndk-build, NDK
r10e, stlport, armeabi-v7a, targetSdk 9) is left untouched; the modern
project reuses its assets.

## Build

Requirements: JDK 17+, Android SDK (platform 36). Gradle downloads the NDK
(r29, `29.0.14206865`) and CMake if they are missing.

* Android Studio: *Open* `handheld/project/android_modern`, then *Build ▸ Build APK(s)*.
* Command line: `./build_android_modern.sh debug` (or `release`) from the repo root.
* GitHub: push the repo; `.github/workflows/android-modern.yml` builds the APK
  and attaches it to the workflow run.

The APK lands in `handheld/project/android_modern/app/build/outputs/apk/<type>/`.
`release` is signed with the debug key so it installs out of the box; use your
own signing config before distributing it.

| Setting | Value |
|---|---|
| applicationId | `com.recreation.minecraftpe` (doesn't clash with an official install; change in `app/build.gradle.kts`) |
| Java namespace | `com.mojang.minecraftpe` (unchanged: the JNI symbol names depend on it) |
| minSdk / targetSdk / compileSdk | 21 / 36 / 36 |
| ABIs | arm64-v8a, armeabi-v7a, x86_64 |
| STL | libc++ (static) |
| Page size | 16 KB-compatible (`-z max-page-size=16384`) |

## What changed

### Display cutout, safe area and edge-to-edge
* The window is edge-to-edge, immersive (system bars hidden, swipe to reveal),
  and uses `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` (SHORT_EDGES on Android 9–10).
* `MainActivity` listens for window insets and sends the safe area to native
  code (`nativeOnSafeAreaChanged`): display cutout + rounded display corners
  (Android 12+) + any system bar that is actually visible.
* Native side (`Minecraft::setSafeAreaInsets` / `setSize`):
  * the **3D world renders to the whole screen**, including behind the cutout;
  * the **GUI, HUD and touch controls** are laid out inside the safe rectangle
    (`Minecraft::width/height` are now the safe-area size; `fullWidth/fullHeight`
    are the surface);
  * touch coordinates are translated into safe-area space before reaching the
    game, so buttons and the D-pad line up with what's drawn;
  * every GUI `glScissor` goes through `glScissorGui()`, which adds the safe-area
    offset;
  * menu backgrounds and the in-game dim overlay extend into the cut-out margins
    so there are no bare strips.
* Rotating between the two landscape orientations (`sensorLandscape`) moves the
  safe area with the cutout.

### Android platform layer (`main_android.*`, `AppPlatform_android.h`)
* `ALooper_pollAll` (removed from current NDK headers) → `ALooper_pollOnce`.
* `app_dummy()` removed; the glue's entry point is kept with `-u ANativeActivity_onCreate`.
* Surface size is polled every frame and on resize commands, so split screen,
  freeform windows and foldables work. The old "swap width/height if portrait"
  hack (which stretched the image in a portrait window) is gone.
* `eglSwapInterval(1)` (was 2, i.e. 30 fps on a 60 Hz panel).
* Activity reference taken from `ANativeActivity::clazz` instead of a mutex
  hand-off that broke when the activity was re-created in the same process.
* The game thread is attached to the JVM once; every JNI call runs in a pushed
  local-reference frame and clears pending Java exceptions (no more
  local-reference-table overflows or crashes from a stray exception).
* Missing `return` statements fixed (`initConsts`, `handle_xperia_input`) —
  undefined behaviour that clang turns into crashes.
* `AMOTION_EVENT_ACTION_CANCEL` releases all pointers (gesture navigation can
  cancel a touch stream mid-press).
* The game is saved (and the pause menu opened) when the app goes to the
  background; modern Android kills background processes freely.

### Java layer (`MainActivity`, `MainMenuOptionsActivity`)
* Predictive back: Android 13+ delivers back through `OnBackInvokedCallback`,
  forwarded to the game (`nativeOnBackPressed`); presses that also arrive as
  `KEYCODE_BACK` are de-duplicated natively.
* `supportsTouchscreen()` restored to the original logic (touch everywhere
  except the Xperia Play). The recreation had it inverted, which routed phone
  input through the Xperia-Play touch-pad path.
* Storage: worlds, options and screenshots live in app-specific storage
  (`Android/data/com.recreation.minecraftpe/files/games/com.mojang/…`). No storage
  permission is needed; the folder is reachable from a PC over USB.
  `hasFragileUserData` lets the user keep that data when uninstalling.
* `options.txt` is now written there too (it used to be relative to the process
  working directory, `/`, so in-game options never persisted on Android).
* Vibration via `VibrationEffect`/`VibratorManager`, window size via
  `WindowMetrics`, key characters via `KeyCharacterMap.load` (no NPE for virtual
  devices), bitmaps decoded un-premultiplied.
* A Wi-Fi multicast lock is held while playing so LAN game broadcasts arrive.
* The settings screen pads itself for system bars (Android 15+ forces
  edge-to-edge on every activity).
* Removed: the Verizon/Market licensing activities and `WRITE_EXTERNAL_STORAGE`.

### Manifest
* `exported` on the launcher activity, `appCategory="game"` (keeps the
  landscape lock on large screens under Android 16), `resizeableActivity`,
  `enableOnBackInvokedCallback`, adaptive launcher icon, full `configChanges`
  list so the native surface isn't torn down on every configuration change.

### 64-bit / modern-compiler fixes in shared code
* `StartGamePacket::levelSeed`, `SetTimePacket::time` and the v1 `level.dat`
  fields are `int32_t` on the wire/disk. They were `long`, which is 8 bytes on
  arm64 and would have broken LAN play with 32-bit peers and old saves.
* C++11 narrowing errors (`NetherReactorPattern.cpp`, `RakPeer.cpp`),
  string/macro concatenations rejected as user-defined literals (RakNet
  `PRINTF_64_BIT_MODIFIER`), `register`, `<asm/io.h>` (not in current NDK
  sysroots), a `sys/param.height` typo in `rdlmalloc.h`, missing `<signal.h>`.
* RakNet is compiled from `handheld/src/raknet` (the copy whose headers the
  game includes), not the separate `lib_projects` copy.

## Notes / known limits
* Worlds from an old install under `/sdcard/games/com.mojang` aren't read
  automatically (Android no longer allows it). Copy the `minecraftWorlds`
  folder into the new location above with a file manager or over USB.
* The engine keeps global state that can't be initialised twice, so the
  process ends when the activity is destroyed (all configuration changes are
  handled in place, so this only happens when the game is really closing).
* Rendering is still OpenGL ES 1.x and audio is OpenSL ES; both are still
  supported by Android but deprecated in favour of GLES 2+/Vulkan and AAudio.
