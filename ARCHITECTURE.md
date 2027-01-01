# ChessVision — System Architecture & Implementation Specification

## 1. System Overview & Core Philosophy

**ChessVision** is an offline-first, real-time Android floating chess assistant. It captures frames from an active chessboard on the user's screen, reconstructs and validates the board state into Forsyth–Edwards Notation (FEN), computes optimal continuations via an embedded Stockfish engine, and renders a draggable, translucent **Liquid Glass** overlay showing evaluation metrics and move vectors.

### Core Architectural Principles
1. **Strict Pipeline Decoupling**: Screen capture, computer vision, game-state synchronization, engine evaluation, and overlay rendering operate as independent, reactive stages connected via Kotlin `StateFlow` / `SharedFlow`.
2. **Rules-First Computer Vision**: Raw pixel classification is noisy due to board themes, highlights, and piece-slide animations. Every detected board matrix is gated by chess legality rules (`chesslib`) and temporal frame debouncing before triggering engine analysis.
3. **Zero-Disk Frame Processing**: Captured `MediaProjection` buffers are processed in-memory (`ImageReader` $\rightarrow$ OpenCV `Mat`) and immediately closed—no screenshots are ever written to storage.
4. **Android 14–16 Lifecycle Compliance**: Screen capture runs inside a declared `foregroundServiceType="mediaProjection"` service with single-use projection tokens and automatic teardown callbacks.

---

## 2. Technology Stack

| Layer | Technology / Library | Purpose |
| :--- | :--- | :--- |
| **Language & Concurrency** | Kotlin 2.x, Coroutines, `StateFlow` | Reactive state pipeline & thread isolation |
| **UI & Overlay Canvas** | Jetpack Compose + Custom `Canvas` | Main setup screens & floating Liquid Glass overlay |
| **Chess Engine** | Stockfish (C++ via NDK / CMake) | Local UCI engine analysis (NNUE-enabled) |
| **Chess Rules & FEN** | `com.github.bhlangonijr:chesslib` | Legal move generation, FEN parsing, SAN/UCI mapping |
| **Computer Vision** | OpenCV Android SDK (`org.opencv:opencv`) | Board contour/grid extraction, perceptual diffing, piece classification |
| **System Capture** | `MediaProjection` + `VirtualDisplay` + `ImageReader` | Real-time screen frame acquisition |
| **Floating Window** | `WindowManager` (`TYPE_APPLICATION_OVERLAY`) | Draggable, resizable, minimizable floating assistant |
| **Local Persistence** | Jetpack DataStore (Preferences) | Engine depth, board calibration ROI, overlay coordinates, theme settings |
| **Dependency Injection** | Hilt (Dagger) | Scoping singletons across `Activity` and `ForegroundService` |

---

## 3. Repository & Module Structure

```text
app/
├── src/main/
│   ├── cpp/                                  # Native C++ Layer (NDK + CMake)
│   │   ├── stockfish/                        # Stockfish C++ source tree
│   │   ├── stockfish_jni.cpp                 # Bidirectional pipe bridge (UCI stdin/stdout)
│   │   └── CMakeLists.txt                    # Native build flags (-O3, NEON/dotprod)
│   ├── assets/
│   │   └── nnue/                             # Embedded Stockfish NNUE network file(s)
│   ├── java/com/casipong/chessvision/
│   │   ├── ChessVisionApp.kt                 # @HiltAndroidApp + OpenCV native loader
│   │   ├── core/
│   │   │   ├── model/                        # Immutable domain models
│   │   │   │   ├── BoardSnapshot.kt          # 8x8 Piece matrix + confidence scores
│   │   │   │   ├── EngineEvaluation.kt       # Best move, ponder, centipawn/mate score, PV line
│   │   │   │   ├── OverlayMode.kt            # EXPANDED, COMPACT_PILL, HIDDEN
│   │   │   │   └── PlayerSide.kt             # WHITE, BLACK
│   │   │   ├── chess/                        # Domain chess logic
│   │   │   │   ├── FenBuilder.kt             # Converts 8x8 matrix + metadata -> valid FEN
│   │   │   │   ├── MoveInferenceEngine.kt    # Diffs two board states -> legal UCI Move
│   │   │   │   └── LegalPositionValidator.kt # King count, pawn rank, check legality checks
│   │   │   ├── preferences/
│   │   │   │   └── AssistantPreferences.kt   # DataStore wrapper (depth, threads, saved ROI)
│   │   │   └── di/
│   │   │       └── AppModule.kt              # Hilt providers for CoroutineScopes & Repositories
│   │   ├── engine/                           # Subsystem A: Native Chess Engine
│   │   │   ├── StockfishNativeBridge.kt      # JNI external methods
│   │   │   ├── UciEngineController.kt        # Manages UCI lifecycle, command queue, output Flow
│   │   │   └── EngineSettings.kt             # Threads, Hash MB, MultiPV, MoveTime
│   │   ├── vision/                           # Subsystem B: Screen Capture & Recognition
│   │   │   ├── capture/
│   │   │   │   ├── MediaProjectionHolder.kt  # Holds active single-use MediaProjection instance
│   │   │   │   ├── ScreenFrameGrabber.kt     # VirtualDisplay + ImageReader -> RGBA/Gray Mat
│   │   │   │   └── FrameChangeDetector.kt    # Downsampled L1 pixel diff to drop idle frames
│   │   │   ├── recognition/
│   │   │   │   ├── BoardLocator.kt           # Auto-detects board bounding box (or uses manual ROI)
│   │   │   │   ├── GridSlicer.kt             # Divides board ROI into 64 aligned square Mats
│   │   │   │   ├── PieceClassifier.kt        # Normalized template / feature matching (13 classes)
│   │   │   │   └── OrientationDetector.kt    # Infers White-bottom vs Black-bottom
│   │   │   └── sync/
│   │   │       └── PositionSynchronizer.kt   # Debounces frames & maintains canonical game state
│   │   ├── service/                          # Subsystem C: Android Background & Windowing
│   │   │   ├── ChessAssistantService.kt      # ForegroundService (mediaProjection)
│   │   │   ├── OverlayWindowManager.kt       # WindowManager attach/detach, drag & resize math
│   │   │   ├── OverlayLifecycleOwner.kt      # Custom LifecycleOwner/SavedStateRegistry for Compose
│   │   │   └── ForegroundAppMonitor.kt       # Optional UsageStatsManager target-app watcher
│   │   └── ui/                               # Subsystem D: Jetpack Compose UI
│   │       ├── theme/                        # Dark Liquid Glass tokens, borders, translucent shaders
│   │       ├── components/
│   │       │   ├── MiniChessBoardCanvas.kt   # Hardware-accelerated Canvas board + move arrows
│   │       │   └── EvalBar.kt                # Animated centipawn/mate advantage bar
│   │       ├── main/                         # Setup screen, permissions, engine tuning, manual board test
│   │       └── overlay/                      # Floating UI states (Expanded card vs Minimized bubble)
│   └── AndroidManifest.xml
└── build.gradle.kts