package com.android.casipong.chesstify.vision.recognition

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import com.android.casipong.chesstify.ChesstifyApp
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.service.ChessAppMonitor
import com.android.casipong.chesstify.service.ChessAssistantService
import com.android.casipong.chesstify.vision.capture.CapturedFrame
import com.android.casipong.chesstify.vision.capture.ScreenFrameGrabber
import com.android.casipong.chesstify.vision.sync.FastOccupancyOutcome
import com.android.casipong.chesstify.vision.sync.LiveGameSyncManager
import com.android.casipong.chesstify.vision.sync.OpeningReachabilitySolver
import com.android.casipong.chesstify.vision.sync.SyncSignatureUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Immutable
data class VisionDetectionResult(
    val snapshot: BoardSnapshot? = null,
    val boardLeft: Int = 0,
    val boardTop: Int = 0,
    val boardRight: Int = 0,
    val boardBottom: Int = 0,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val bottomSide: PlayerSide = PlayerSide.WHITE,
    val confidence: Float = 0f,
    val processingTimeMs: Long = 0L,
    val isBoardLocked: Boolean = false,
    val isBoardTransitioning: Boolean = false,
    val isManualRoi: Boolean = false,
    val isCalibrated: Boolean = false,
    val isNeuralModel: Boolean = false
) {
    val boardWidth: Int get() = (boardRight - boardLeft).coerceAtLeast(0)
    val boardHeight: Int get() = (boardBottom - boardTop).coerceAtLeast(0)
}

/**
 * Reactive vision pipeline connecting:
 * [ScreenFrameGrabber] -> [FastBoardOccupancyExtractor] / [YoloChessDetector] / [BoardLocator] -> [LiveGameSyncManager].
 */
class BoardRecognitionPipeline(
    context: Context,
    private val frameGrabber: ScreenFrameGrabber
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val selfPackageName = context.applicationContext.packageName
    private val preferences = AssistantPreferences(context)
    private val boardLocator = BoardLocator()
    private val gridSlicer = GridSlicer()
    private val pieceClassifier = PieceClassifier()
    private val fastOccupancyExtractor = FastBoardOccupancyExtractor()
    private val yoloDetector = YoloChessDetector(context)
    private val yoloScanGate = YoloScanGate()
    private val orientationDetector = OrientationDetector()
    private val syncManager = LiveGameSyncManager(pieceClassifier)
    private val processLock = Any()

    private val _detectedSnapshot = MutableStateFlow<BoardSnapshot?>(null)
    val detectedSnapshot: StateFlow<BoardSnapshot?> = _detectedSnapshot.asStateFlow()

    private val _detectionResult = MutableStateFlow(VisionDetectionResult())
    val detectionResult: StateFlow<VisionDetectionResult> = _detectionResult.asStateFlow()

    @Volatile
    private var activeExternalPackage: String? = null

    @Volatile
    private var lockedRoi: ManualBoardRoi? = null

    @Volatile
    private var lockedYoloBoardRect: Rect? = null

    @Volatile
    private var lastClassifiedSnapshot: BoardSnapshot? = null

    val isGameSynced: Boolean
        get() = syncManager.isSynced

    private var collectionJob: Job? = null
    private var fallbackRecheckJob: Job? = null

    @Volatile
    private var isFallbackRecheckRunning = false

    init {
        scope.launch(Dispatchers.IO) {
            delay(900L)
            yoloDetector.warmUp()
        }
        scope.launch(Dispatchers.Default) {
            delay(400L)
            OpeningReachabilitySolver.warmUp()
        }
        scope.launch {
            ChessAssistantService.foregroundPackage.collectLatest { pkg ->
                val resolvedPkg = pkg?.takeIf {
                    it.isNotBlank() &&
                        it != selfPackageName &&
                        it !in ChessAppMonitor.IGNORED_SYSTEM_PACKAGES
                }
                if (resolvedPkg != null && resolvedPkg != activeExternalPackage) {
                    val switchedApps = activeExternalPackage != null
                    activeExternalPackage = resolvedPkg
                    pieceClassifier.onForegroundPackageChanged(resolvedPkg)
                    syncManager.onForegroundPackageChanged(resolvedPkg)
                    yoloScanGate.reset()
                    if (switchedApps) {
                        lockedRoi = null
                        lockedYoloBoardRect = null
                        lastClassifiedSnapshot = null
                        fastOccupancyExtractor.clearReference()
                        boardLocator.resetSessionLock()
                        frameGrabber.updateBoardRoi(null)
                        syncManager.resetSyncState(isCapturing = frameGrabber.isCapturingActive)
                    }
                }
                val packageScope = activeExternalPackage
                preferences.manualRoiForPackageFlow(packageScope).collectLatest { roi ->
                    lockedRoi = roi
                    if (roi != null) {
                        frameGrabber.updateBoardRoi(roi)
                    } else if (lockedYoloBoardRect == null) {
                        frameGrabber.updateBoardRoi(null)
                    }
                    lastClassifiedSnapshot = null
                }
            }
        }
    }

    fun start() {
        if (collectionJob?.isActive == true) return
        collectionJob = scope.launch {
            frameGrabber.frameSignals.collect { signal ->
                if (!frameGrabber.tryAcquireProcessingSlot(recheckWhenBusy = true)) return@collect
                try {
                    val frame = frameGrabber.readLatestFrame(
                        deltaScore = signal.deltaScore,
                        timestampMs = signal.timestampMs,
                        isHeartbeat = signal.isHeartbeat
                    ) ?: return@collect
                    processFrame(frame)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PerfLog.d(PERF_TAG, "frameError ${t::class.java.simpleName}: ${t.message}")
                    Log.w(PERF_TAG, "processFrame failed; continuing", t)
                } finally {
                    frameGrabber.releaseProcessingSlot()
                }
            }
        }
    }

    fun reset(isCapturing: Boolean = false) {
        cancelFallbackRecheck()
        lastClassifiedSnapshot = null
        yoloScanGate.reset()
        lockedYoloBoardRect = null
        fastOccupancyExtractor.clearReference()
        boardLocator.resetSessionLock()
        syncManager.reset(isCapturing)
        frameGrabber.setSynced(false)
        _detectedSnapshot.value = null
        _detectionResult.value = VisionDetectionResult(isCalibrated = pieceClassifier.isCalibrated)
        if (isCapturing) {
            scope.launch {
                if (!processLatestCapturedFrame(forceImmediateSync = true)) {
                    syncManager.forceResyncFromCurrentFrame()
                }
                frameGrabber.setSynced(syncManager.isSynced)
            }
        }
    }

    fun pauseOnProjectionStopped() {
        cancelFallbackRecheck()
        lastClassifiedSnapshot = null
        fastOccupancyExtractor.clearReference()
        frameGrabber.setSynced(false)
        syncManager.pauseOnProjectionStopped()
        if (!syncManager.isSynced) {
            lockedYoloBoardRect = null
            boardLocator.resetSessionLock()
            _detectedSnapshot.value = null
            _detectionResult.value = VisionDetectionResult(isCalibrated = pieceClassifier.isCalibrated)
        }
    }

    fun syncNow() {
        cancelFallbackRecheck()
        yoloScanGate.reset()
        fastOccupancyExtractor.clearReference()
        scope.launch {
            if (!processLatestCapturedFrame(forceImmediateSync = true)) {
                syncManager.forceResyncFromCurrentFrame()
            }
            frameGrabber.setSynced(syncManager.isSynced)
        }
    }

    fun onManualRoiLocked(roi: ManualBoardRoi) {
        cancelFallbackRecheck()
        yoloScanGate.reset()
        lockedRoi = roi
        lockedYoloBoardRect = null
        lastClassifiedSnapshot = null
        fastOccupancyExtractor.clearReference()
        syncManager.resetSyncState(isCapturing = frameGrabber.isCapturingActive)
        frameGrabber.setSynced(false)
        frameGrabber.updateBoardRoi(roi)
        scope.launch {
            if (!processLatestCapturedFrame(forceImmediateSync = true)) {
                syncManager.forceResyncFromCurrentFrame()
            }
            frameGrabber.setSynced(syncManager.isSynced)
        }
    }

    private suspend fun processLatestCapturedFrame(forceImmediateSync: Boolean): Boolean {
        var acquired = frameGrabber.tryAcquireProcessingSlot()
        if (!acquired && forceImmediateSync) {
            // Wait briefly for an in-flight frame to finish when the user explicitly tapped Sync Now.
            repeat(20) {
                delay(25L)
                if (frameGrabber.tryAcquireProcessingSlot()) {
                    acquired = true
                    return@repeat
                }
            }
        }
        if (!acquired) return false
        return try {
            val frame = frameGrabber.readLatestFrame() ?: return false
            processFrame(frame, forceImmediateSync = forceImmediateSync)
            true
        } finally {
            frameGrabber.releaseProcessingSlot()
        }
    }

    fun clearManualRoiForAutoDetect() {
        cancelFallbackRecheck()
        yoloScanGate.reset()
        lockedRoi = null
        lockedYoloBoardRect = null
        lastClassifiedSnapshot = null
        fastOccupancyExtractor.clearReference()
        boardLocator.resetSessionLock()
        syncManager.resetSyncState(isCapturing = frameGrabber.isCapturingActive)
        frameGrabber.setSynced(false)
        frameGrabber.updateBoardRoi(null)
        val targetPkg = activeExternalPackage
        scope.launch { preferences.clearLockedRoi(targetPkg) }
    }

    fun resetBoardLockAndCalibration(isCapturing: Boolean) {
        cancelFallbackRecheck()
        yoloScanGate.reset()
        lockedRoi = null
        lockedYoloBoardRect = null
        lastClassifiedSnapshot = null
        fastOccupancyExtractor.clearReference()
        boardLocator.resetSessionLock()
        frameGrabber.setSynced(false)
        frameGrabber.updateBoardRoi(null)
        syncManager.reset(isCapturing)
        _detectedSnapshot.value = null
        _detectionResult.value = VisionDetectionResult(isCalibrated = pieceClassifier.isCalibrated)
        val targetPkg = activeExternalPackage
        scope.launch {
            preferences.clearLockedRoi(targetPkg)
        }
    }

    fun shutdown() {
        cancelFallbackRecheck()
        collectionJob?.cancel()
        collectionJob = null
        reset(isCapturing = false)
        yoloDetector.close()
        scope.cancel()
    }

    private fun processFrame(frame: CapturedFrame, forceImmediateSync: Boolean = false) = synchronized(processLock) {
        val currentSession = EngineSessionHolder.sessionState.value
        if (!forceImmediateSync && (
                ChesstifyApp.isSelfInForeground ||
                    currentSession.isCalibratingBoard ||
                    currentSession.isAssistantPaused
                )
        ) {
            frameGrabber.invalidateConsumedBaseline()
            return
        }

        val startMs = SystemClock.elapsedRealtime()
        val overlayMask: Rect? = OverlayBoundsTracker.getFrameRect(frame.width, frame.height)
        val activeBoardRect = resolveActiveBoardRect(frame.width, frame.height)

        var forceRecoverAfterFastMismatch = false
        if (!forceImmediateSync && syncManager.isSynced && activeBoardRect != null) {
            val lockedOrientation = EngineSessionHolder.sessionState.value.orientation
            val fast = fastOccupancyExtractor.extract(
                rgbaBytes = frame.rgbaBytes,
                frameWidth = frame.width,
                frameHeight = frame.height,
                boardRect = activeBoardRect,
                bottomOrientation = lockedOrientation,
                overlayMask = overlayMask
            )
            if (fast != null) {
                val promotionRankChanged = (fast.changedSquaresMask and PROMOTION_RANK_MASK) != 0L
                val promotionMatrix = if (syncManager.hasLegalPromotionNow &&
                    promotionRankChanged &&
                    fast.colorSignature != syncManager.currentTrackedColorSignature
                ) {
                    val crops = gridSlicer.slice(
                        frameRgba = frame.rgbaBytes,
                        frameWidth = frame.width,
                        frameHeight = frame.height,
                        boardRect = activeBoardRect
                    )
                    val classified = pieceClassifier.classifyBoard(crops)
                    orientationDetector.toCanonicalBoard(classified.screenGrid, lockedOrientation)
                } else {
                    emptyList()
                }
                val fastSync = syncManager.onDetectedOccupancy(
                    detectedColorSig = fast.colorSignature,
                    bottomOrientation = lockedOrientation,
                    highlightMask = fast.highlightMask,
                    timestampMs = frame.timestampMs,
                    elapsedRealtimeMs = startMs,
                    detectedMatrix = promotionMatrix,
                    changedSquaresMask = fast.changedSquaresMask
                )
                val elapsed = SystemClock.elapsedRealtime() - startMs
                if (fastSync.didAdvanceBoard) {
                    PerfLog.d(
                        PERF_TAG,
                        "fast ${fastSync.outcome} advanced=true conf=${fast.confidence} ms=$elapsed"
                    )
                }
                when (fastSync.outcome) {
                    FastOccupancyOutcome.MATCHED_OR_STATIC -> {
                        cancelFallbackRecheck()
                        val trackedSigNow = syncManager.currentTrackedColorSignature
                        if (fastSync.didAdvanceBoard ||
                            (fastOccupancyExtractor.hasDirtyReferenceSquares &&
                                fast.colorSignature == trackedSigNow)
                        ) {
                            val updatedOrientation = EngineSessionHolder.sessionState.value.orientation
                            fastOccupancyExtractor.captureReference(
                                rgbaBytes = frame.rgbaBytes,
                                frameWidth = frame.width,
                                frameHeight = frame.height,
                                boardRect = activeBoardRect,
                                canonicalColorSignature = trackedSigNow,
                                bottomOrientation = updatedOrientation,
                                overlayMask = overlayMask,
                                detectedColorSignature = fast.colorSignature
                            )
                        }
                        val canonical = fastSync.canonicalSnapshot
                        lastClassifiedSnapshot = canonical
                        frameGrabber.setSynced(syncManager.isSynced)
                        _detectedSnapshot.value = canonical
                        _detectionResult.value = VisionDetectionResult(
                            snapshot = canonical,
                            boardLeft = activeBoardRect.left,
                            boardTop = activeBoardRect.top,
                            boardRight = activeBoardRect.right,
                            boardBottom = activeBoardRect.bottom,
                            frameWidth = frame.width,
                            frameHeight = frame.height,
                            bottomSide = EngineSessionHolder.sessionState.value.orientation,
                            confidence = fast.confidence,
                            processingTimeMs = elapsed,
                            isBoardLocked = true,
                            isBoardTransitioning = false,
                            isManualRoi = lockedRoi?.isManual == true,
                            isCalibrated = pieceClassifier.isCalibrated,
                            isNeuralModel = false
                        )
                        return
                    }
                    FastOccupancyOutcome.PENDING_MISMATCH -> {
                        scheduleFallbackRecheckIfNeeded()
                        _detectionResult.value = _detectionResult.value.copy(
                            processingTimeMs = elapsed,
                            isBoardLocked = true,
                            isBoardTransitioning = true
                        )
                        frameGrabber.setSynced(syncManager.isSynced)
                        return
                    }
                    FastOccupancyOutcome.NEEDS_YOLO_FALLBACK -> {
                        cancelFallbackRecheckUnlessRunning()
                        _detectionResult.value = _detectionResult.value.copy(
                            isBoardTransitioning = true
                        )
                        forceRecoverAfterFastMismatch = true
                    }
                }
            }
        }

        cancelFallbackRecheckUnlessRunning()

        if (!forceImmediateSync && !syncManager.isSynced &&
            BoardGridScorer.looksLikeChesstifyBackground(frame.rgbaBytes, frame.width, frame.height)
        ) {
            return
        }

        var precomputedLocation: BoardLocationResult? = null
        var locationEvaluated = false
        fun resolveBoardLocationLazily(): BoardLocationResult? {
            if (!locationEvaluated) {
                locationEvaluated = true
                precomputedLocation = boardLocator.locate(
                    rgbaBytes = frame.rgbaBytes,
                    width = frame.width,
                    height = frame.height,
                    overlayMask = overlayMask,
                    lockedRoi = lockedRoi
                )
            }
            return precomputedLocation
        }

        if (yoloDetector.isModelAvailable) {
            val nowMs = SystemClock.elapsedRealtime()

            if (!yoloScanGate.shouldRunYolo(
                    nowMs = nowMs,
                    frame = frame,
                    isSynced = syncManager.isSynced,
                    forceImmediateSync = forceImmediateSync,
                    urgentRecovery = forceRecoverAfterFastMismatch,
                    hasActiveMismatch = syncManager.hasPendingFastMismatch(),
                    hasCheckerboardCandidate = {
                        if (forceImmediateSync || syncManager.isSynced) {
                            true
                        } else {
                            resolveBoardLocationLazily() != null
                        }
                    }
                )
            ) {
                if (syncManager.isSynced) {
                    scheduleFallbackRecheckIfNeeded()
                }
                return
            }

            val yoloStart = SystemClock.elapsedRealtime()
            val trackedSignatureBeforeYolo = syncManager.currentTrackedColorSignature
            val yoloResult = yoloDetector.detect(
                rgbaBytes = frame.rgbaBytes,
                width = frame.width,
                height = frame.height,
                overlayMask = overlayMask,
                lockedRoi = lockedRoi,
                lockedBoardRect = lockedYoloBoardRect
            )
            val yoloFinishedAt = SystemClock.elapsedRealtime()
            PerfLog.d(
                PERF_TAG,
                "yolo ok=${yoloResult != null} ms=${yoloFinishedAt - yoloStart} " +
                    "in=${yoloDetector.modelInputSize}"
            )
            var advancedBoard = false
            if (yoloResult != null) {
                emitClassificationResult(
                    frame = frame,
                    boardRect = yoloResult.boardRect,
                    overlayMask = overlayMask,
                    screenGrid = yoloResult.screenGrid,
                    highlightGrid = yoloResult.highlightGrid,
                    detectedBottomSide = yoloResult.bottomSide,
                    combinedConfidence = yoloResult.confidence,
                    isSessionLocked = true,
                    isManualRoi = yoloResult.isManualRoi,
                    isStartingFormation = yoloResult.isStartingFormation,
                    isNeuralModel = true,
                    startMs = startMs,
                    forceImmediateSync = forceImmediateSync,
                    forceRecoverOnMismatch = forceRecoverAfterFastMismatch
                )
                advancedBoard = syncManager.currentTrackedColorSignature != trackedSignatureBeforeYolo
                if (syncManager.isSynced) {
                    lockedYoloBoardRect = Rect(yoloResult.boardRect)
                }
                yoloScanGate.recordOutcome(
                    finishedAtMs = yoloFinishedAt,
                    yoloSucceeded = true,
                    advancedBoard = advancedBoard,
                    isSyncedNow = syncManager.isSynced
                )
                if (!forceImmediateSync && syncManager.isSynced) {
                    scheduleFallbackRecheckIfNeeded()
                }
                return
            }

            yoloScanGate.recordOutcome(
                finishedAtMs = yoloFinishedAt,
                yoloSucceeded = false,
                advancedBoard = false,
                isSyncedNow = syncManager.isSynced
            )
            if (syncManager.isSynced && !forceImmediateSync && !forceRecoverAfterFastMismatch) {
                val elapsed = SystemClock.elapsedRealtime() - startMs
                _detectionResult.value = _detectionResult.value.copy(
                    frameWidth = frame.width,
                    frameHeight = frame.height,
                    processingTimeMs = elapsed,
                    isBoardLocked = lockedYoloBoardRect != null,
                    isBoardTransitioning = syncManager.hasPendingFastMismatch(),
                    isCalibrated = pieceClassifier.isCalibrated,
                    isNeuralModel = true
                )
                scheduleFallbackRecheckIfNeeded()
                return
            }
            PerfLog.d(PERF_TAG, "yolo miss -> classic fallback synced=${syncManager.isSynced}")
        }

        val location = resolveBoardLocationLazily()

        if (location == null) {
            val elapsed = SystemClock.elapsedRealtime() - startMs
            lastClassifiedSnapshot = null
            syncManager.onDetectedSnapshot(null)
            _detectedSnapshot.value = null
            _detectionResult.value = VisionDetectionResult(
                frameWidth = frame.width,
                frameHeight = frame.height,
                processingTimeMs = elapsed,
                isBoardLocked = false,
                isCalibrated = pieceClassifier.isCalibrated,
                isNeuralModel = false
            )
            return
        }

        val crops = gridSlicer.slice(
            frameRgba = frame.rgbaBytes,
            frameWidth = frame.width,
            frameHeight = frame.height,
            boardRect = location.rect
        )
        val classification = pieceClassifier.classifyBoard(crops)
        val combinedConfidence = (location.confidence * 0.45f + classification.confidence * 0.55f).coerceIn(0f, 1f)
        emitClassificationResult(
            frame = frame,
            boardRect = location.rect,
            overlayMask = overlayMask,
            screenGrid = classification.screenGrid,
            highlightGrid = classification.highlightGrid,
            detectedBottomSide = classification.bottomSide,
            combinedConfidence = combinedConfidence,
            isSessionLocked = location.isSessionLocked,
            isManualRoi = location.isManualRoi,
            isStartingFormation = classification.isStartingFormation,
            isNeuralModel = false,
            startMs = startMs,
            forceImmediateSync = forceImmediateSync,
            forceRecoverOnMismatch = forceRecoverAfterFastMismatch
        )
        if (syncManager.isSynced && location.isSessionLocked) {
            lockedYoloBoardRect = Rect(location.rect)
        }
    }

    private fun resolveActiveBoardRect(frameWidth: Int, frameHeight: Int): Rect? {
        val manualRect = lockedRoi
            ?.takeIf { it.isManual && it.isValid() }
            ?.let { roiToFrameRect(it, frameWidth, frameHeight) }
        if (manualRect != null) return manualRect

        val yoloLocked = lockedYoloBoardRect?.takeIf {
            it.width() >= 32 && it.height() >= 32 &&
                it.left >= 0 && it.top >= 0 &&
                it.right <= frameWidth && it.bottom <= frameHeight
        }
        if (yoloLocked != null) return yoloLocked

        return lockedRoi
            ?.takeIf { it.isValid() }
            ?.let { roiToFrameRect(it, frameWidth, frameHeight) }
    }

    private fun roiToFrameRect(roi: ManualBoardRoi, width: Int, height: Int): Rect? {
        val left = (roi.left * width).roundToInt().coerceIn(0, width - 32)
        val top = (roi.top * height).roundToInt().coerceIn(0, height - 32)
        val right = (roi.right * width).roundToInt().coerceIn(left + 32, width)
        val bottom = (roi.bottom * height).roundToInt().coerceIn(top + 32, height)
        val rect = Rect(left, top, right, bottom)
        return rect.takeIf { it.width() >= 32 && it.height() >= 32 }
    }

    private fun scheduleFallbackRecheckIfNeeded() {
        if (fallbackRecheckJob?.isActive == true) return
        fallbackRecheckJob = scope.launch {
            isFallbackRecheckRunning = true
            try {
                val startedAt = SystemClock.elapsedRealtime()
                var attempt = 0
                var lastAttemptAt = 0L
                while (isActive &&
                    SystemClock.elapsedRealtime() - startedAt < MAX_RECHECK_WINDOW_MS
                ) {
                    delay(RECHECK_POLL_INTERVAL_MS)
                    if (!syncManager.hasPendingFastMismatch()) break
                    val now = SystemClock.elapsedRealtime()
                    val spacing = if (attempt <= 1) MIN_RECHECK_INTERVAL_MS else (MIN_RECHECK_INTERVAL_MS * 2L)
                    if (now - lastAttemptAt < spacing) continue
                    lastAttemptAt = now
                    attempt++
                    try {
                        processLatestCapturedFrame(forceImmediateSync = false)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        PerfLog.d(PERF_TAG, "recheckError ${t::class.java.simpleName}: ${t.message}")
                        Log.w(PERF_TAG, "Fallback recheck failed; continuing", t)
                    }
                    frameGrabber.setSynced(syncManager.isSynced)
                }
            } finally {
                isFallbackRecheckRunning = false
            }
        }
    }

    private fun cancelFallbackRecheck() {
        fallbackRecheckJob?.cancel()
        fallbackRecheckJob = null
    }

    private fun cancelFallbackRecheckUnlessRunning() {
        if (isFallbackRecheckRunning) return
        cancelFallbackRecheck()
    }

    private fun emitClassificationResult(
        frame: CapturedFrame,
        boardRect: Rect,
        overlayMask: Rect?,
        screenGrid: List<List<ChessPiece?>>,
        highlightGrid: List<List<Boolean>>,
        detectedBottomSide: PlayerSide,
        combinedConfidence: Float,
        isSessionLocked: Boolean,
        isManualRoi: Boolean,
        isStartingFormation: Boolean,
        isNeuralModel: Boolean,
        startMs: Long,
        forceImmediateSync: Boolean,
        forceRecoverOnMismatch: Boolean = false
    ) {
        val activeRoi = ManualBoardRoi(
            left = boardRect.left.toFloat() / frame.width,
            top = boardRect.top.toFloat() / frame.height,
            right = boardRect.right.toFloat() / frame.width,
            bottom = boardRect.bottom.toFloat() / frame.height,
            isManual = isManualRoi
        )
        if (isSessionLocked && activeRoi.isValid()) {
            frameGrabber.updateBoardRoi(activeRoi)
        }

        val currentSessionState = EngineSessionHolder.sessionState.value
        val currentSessionIsStart = currentSessionState.snapshot.fen.substringBefore(' ') ==
            LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ')
        val openingCampSide = orientationDetector.detectOpeningCampBottomSide(screenGrid)
        val bottomSide = when {
            EngineSessionHolder.isManualOrientationLocked ->
                EngineSessionHolder.sessionState.value.orientation
            // A fresh starting formation, an unmistakable >=27-piece early-opening camp (such as
            // starting a new game as Black after White already played 1. e4), or a session still
            // parked on startpos means a new game: trust the lower-board camp orientation.
            isStartingFormation || currentSessionIsStart -> detectedBottomSide
            openingCampSide != null -> openingCampSide
            syncManager.isSynced -> EngineSessionHolder.sessionState.value.orientation
            else -> detectedBottomSide
        }
        PerfLog.d(
            "ChesstifyPerf",
            "emitClassification detectedBottomSide=$detectedBottomSide chosenBottomSide=$bottomSide " +
                "openingCamp=${openingCampSide ?: "-"} isStartingForm=$isStartingFormation"
        )
        val canonicalBoard = orientationDetector.toCanonicalBoard(screenGrid, bottomSide)
        val canonicalHighlights = orientationDetector.toCanonicalHighlightMask(
            screenHighlights = highlightGrid,
            bottomSide = bottomSide
        )
        val placementFen = buildPiecePlacementFen(canonicalBoard)

        val snapshot = BoardSnapshot(
            board = canonicalBoard,
            sideToMove = bottomSide,
            castlingRights = "-",
            enPassantSquare = "-",
            fen = "$placementFen ${bottomSide.fenToken} - - 0 1",
            confidence = combinedConfidence,
            highlightMask = canonicalHighlights,
            timestampMs = frame.timestampMs
        )

        lastClassifiedSnapshot = snapshot
        val syncStart = SystemClock.elapsedRealtime()
        syncManager.onDetectedSnapshot(
            snapshot = snapshot,
            forceImmediateSync = forceImmediateSync,
            forceRecoverOnMismatch = forceRecoverOnMismatch
        )
        val syncMs = SystemClock.elapsedRealtime() - syncStart
        if (syncMs >= 40L) {
            PerfLog.d(PERF_TAG, "syncSlow ms=$syncMs synced=${syncManager.isSynced}")
        }
        frameGrabber.setSynced(syncManager.isSynced)
        if (syncManager.isSynced && isSessionLocked) {
            val resolvedOrientation = EngineSessionHolder.sessionState.value.orientation
            val detectedBoardForRef = if (resolvedOrientation == bottomSide) {
                canonicalBoard
            } else {
                orientationDetector.toCanonicalBoard(screenGrid, resolvedOrientation)
            }
            fastOccupancyExtractor.captureReference(
                rgbaBytes = frame.rgbaBytes,
                frameWidth = frame.width,
                frameHeight = frame.height,
                boardRect = boardRect,
                canonicalColorSignature = syncManager.currentTrackedColorSignature,
                bottomOrientation = resolvedOrientation,
                overlayMask = overlayMask,
                detectedColorSignature = SyncSignatureUtils.buildColorSignature(detectedBoardForRef)
            )
        }

        val elapsed = SystemClock.elapsedRealtime() - startMs
        _detectedSnapshot.value = snapshot
        _detectionResult.value = VisionDetectionResult(
            snapshot = snapshot,
            boardLeft = boardRect.left,
            boardTop = boardRect.top,
            boardRight = boardRect.right,
            boardBottom = boardRect.bottom,
            frameWidth = frame.width,
            frameHeight = frame.height,
            bottomSide = bottomSide,
            confidence = combinedConfidence,
            processingTimeMs = elapsed,
            isBoardLocked = isSessionLocked,
            isBoardTransitioning = false,
            isManualRoi = isManualRoi,
            isCalibrated = pieceClassifier.isCalibrated,
            isNeuralModel = isNeuralModel
        )
    }

    private fun buildPiecePlacementFen(board: List<List<ChessPiece?>>): String {
        val sb = StringBuilder(64)
        for (row in 0..7) {
            if (row > 0) sb.append('/')
            var emptyRun = 0
            for (col in 0..7) {
                val piece = board[row][col]
                if (piece == null) {
                    emptyRun++
                } else {
                    if (emptyRun > 0) {
                        sb.append(emptyRun)
                        emptyRun = 0
                    }
                    sb.append(piece.fenChar)
                }
            }
            if (emptyRun > 0) sb.append(emptyRun)
        }
        return sb.toString()
    }

    companion object {
        const val PERF_TAG = "ChesstifyPerf"
        private const val RECHECK_POLL_INTERVAL_MS = 30L
        private const val MIN_RECHECK_INTERVAL_MS = 80L
        private const val MAX_RECHECK_WINDOW_MS = 5_000L
        private const val PROMOTION_RANK_MASK = 0xFFL or (0xFFL shl 56)
    }
}
