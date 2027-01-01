# AGENTS.md — Chesstify Agent Guardrails

## 1. Source of Truth & Scope
- Read `Architecture.md` in the repository root before creating, modifying, or wiring files.
- Root package: `com.android.casipong.chesstify`
- Do **not** run Gradle build, `assembleDebug`, or compilation tasks; the developer handles builds manually.

## 2. Code Generation Standards
- **Complete Files Only**: Output full, copy-paste-ready source files. Never leave `// TODO`, ellipsis comments, or placeholder stubs.
- **Modular File Size**: Keep Kotlin files focused and modular (under 250–300 lines per file); split large Compose screens, Canvas renderers, or CV pipelines into single-responsibility files.
- **Unidirectional State**: Expose immutable `StateFlow` models from ViewModels/Controllers and collect them cleanly in Jetpack Compose (`collectAsStateWithLifecycle()`). Keep business logic and OpenCV calls out of `@Composable` functions.

## 3. Native C++ & Engine Rules (`cpp/` & `engine/`)
- Stockfish is compiled natively via Android NDK and CMake (`app/src/main/cpp/CMakeLists.txt`). Never replace the C++ engine with a JVM chess engine or remote API.
- JNI function names in `stockfish_jni.cpp` must match `com.android.casipong.chesstify.engine.StockfishNativeBridge` verbatim.
- Always validate FEN syntax and board legality via `chesslib` before sending `position fen` commands to Stockfish.
- Keep blocking JNI pipe reads (`nativeReadLine`) strictly on `Dispatchers.IO`.

## 4. Android System & Overlay Constraints (`service/`)
- Declare `ChessAssistantService` with `android:foregroundServiceType="mediaProjection"`.
- Never cache or reuse `MediaProjection` consent intents across sessions.
- Register `MediaProjection.Callback.onStop()` to immediately release `VirtualDisplay`, close `ImageReader`, detach the `WindowManager` overlay, and call `stopSelf()`.
- Attach a custom `LifecycleOwner`, `ViewModelStoreOwner`, and `SavedStateRegistryOwner` (`OverlayLifecycleOwner`) to the root `ComposeView` before calling `windowManager.addView()` with `TYPE_APPLICATION_OVERLAY` and `FLAG_NOT_FOCUSABLE`.

## 5. Computer Vision & Zero-Disk Policy (`vision/`)
- Never write captured frames or debug bitmaps to device storage.
- Call `image.close()` immediately after copying `ImageReader` buffers into OpenCV `Mat` instances.
- Require 3 consecutive identical board classifications (`PositionSynchronizer`) and legal move validation (`MoveInferenceEngine`) before triggering a new engine search.

## 6. UI & Design System (`ui/`)
- Use Jetpack Compose and hardware-accelerated `Canvas` for the chessboard and move vectors.
- Apply the **Dark Liquid Glass** aesthetic: translucent obsidian/slate surfaces (`Color(0xCC0F172A)`), `1.dp` cyan-tinted highlight borders (`Color(0x4D38BDF8)`), and compact floating controls.
