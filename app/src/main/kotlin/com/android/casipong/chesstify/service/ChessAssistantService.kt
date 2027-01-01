package com.android.casipong.chesstify.service

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.android.casipong.chesstify.ChesstifyApp
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.vision.capture.CaptureTelemetry
import com.android.casipong.chesstify.vision.capture.MediaProjectionHolder
import com.android.casipong.chesstify.vision.capture.ScreenFrameGrabber
import com.android.casipong.chesstify.vision.recognition.BoardRecognitionPipeline
import com.android.casipong.chesstify.vision.recognition.VisionDetectionResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service hosting the persistent notification, floating [OverlayWindowManager],
 * [ScreenFrameGrabber], [BoardRecognitionPipeline], and [ChessAppMonitor].
 */
class ChessAssistantService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preferences: AssistantPreferences
    private lateinit var overlayWindowManager: OverlayWindowManager
    private lateinit var screenFrameGrabber: ScreenFrameGrabber
    private lateinit var recognitionPipeline: BoardRecognitionPipeline
    private lateinit var chessAppMonitor: ChessAppMonitor

    private var lastVisibleMode: OverlayMode = OverlayMode.EXPANDED
    private var autoPopupArmed = false

    @Volatile
    private var scanLockShownForSession = false

    @Volatile
    private var lastScanPackage: String? = null

    @Volatile
    private var lastRevocationReason: String? = null

    @Volatile
    private var foregroundStarted: Boolean = false

    @Volatile
    private var currentForegroundTypes: Int = 0

    @Volatile
    private var projectionStartingOrActive: Boolean = false

    private val isProjectionProtected: Boolean
        get() = projectionStartingOrActive ||
            (::screenFrameGrabber.isInitialized && screenFrameGrabber.isCapturingActive)

    override fun onCreate() {
        super.onCreate()
        ServiceNotificationHelper.ensureChannel(this)
        EngineSessionHolder.warmUpEngineOnly()
        preferences = AssistantPreferences(this)

        overlayWindowManager = OverlayWindowManager(
            context = this,
            onRequestStopService = { stopServiceCleanly() },
            onRequestAutoDetect = {
                scanLockShownForSession = false
                overlayWindowManager.resetBoardPositioning()
                recognitionPipeline.clearManualRoiForAutoDetect()
            },
            onManualRoiLocked = { roi -> recognitionPipeline.onManualRoiLocked(roi) }
        )
        screenFrameGrabber = ScreenFrameGrabber(
            context = this,
            onProjectionStopped = { stopTelemetry ->
                demoteAfterProjectionStopped(revokedBySystem = true, stopTelemetry = stopTelemetry)
            }
        )
        recognitionPipeline = BoardRecognitionPipeline(this, screenFrameGrabber).also { it.start() }
        chessAppMonitor = ChessAppMonitor(this) { isChessApp, pkg ->
            serviceScope.launch {
                _foregroundPackage.value = pkg
                handleChessAppForegroundChange(isChessApp)
            }
        }

        observeServiceStreams()
    }

    private fun observeServiceStreams() {
        serviceScope.launch {
            EngineSessionHolder.sessionState
                .map { it.overlayMode to it.overlayWidthDp }
                .distinctUntilChanged()
                .collectLatest { (overlayMode, overlayWidthDp) ->
                    if (overlayMode != OverlayMode.HIDDEN) {
                        lastVisibleMode = overlayMode
                    }
                    if (overlayWindowManager.isAttached) {
                        overlayWindowManager.onOverlayModeChanged(overlayMode, overlayWidthDp)
                    }
                }
        }
        serviceScope.launch {
            screenFrameGrabber.telemetry.collectLatest { incoming ->
                val reason = lastRevocationReason
                _captureTelemetry.value = if (!incoming.isCapturing && reason != null && incoming.stopReason == null) {
                    incoming.copy(stopReason = reason)
                } else {
                    incoming
                }
            }
        }
        serviceScope.launch {
            recognitionPipeline.detectedSnapshot.collectLatest { _detectedSnapshot.value = it }
        }
        serviceScope.launch {
            recognitionPipeline.detectionResult.collectLatest { _visionDetection.value = it }
        }
        serviceScope.launch {
            chessAppMonitor.foregroundPackage.collectLatest { _foregroundPackage.value = it }
        }
        serviceScope.launch {
            preferences.includeBrowserPopupFlow.collectLatest { chessAppMonitor.setIncludeBrowsers(it) }
        }
        serviceScope.launch {
            preferences.overlayWidthDpFlow.collectLatest { EngineSessionHolder.setOverlayWidthDp(it) }
        }
        serviceScope.launch {
            preferences.moveTimeMsFlow.collectLatest { EngineSessionHolder.updateMoveTimeOnly(it) }
        }
        serviceScope.launch {
            preferences.playStyleFlow.collectLatest { EngineSessionHolder.setPlayStyle(it) }
        }
        serviceScope.launch {
            preferences.autoPopupEnabledFlow.collectLatest { enabled ->
                autoPopupArmed = enabled
                updateAppMonitorState()
            }
        }
        serviceScope.launch {
            combine(
                _captureTelemetry,
                recognitionPipeline.detectionResult,
                EngineSessionHolder.sessionState,
                _foregroundPackage
            ) { telemetry, vision, session, pkg ->
                QuadState(telemetry, vision, session, pkg)
            }.collectLatest { (telemetry, vision, session, pkg) ->
                updateScanLockOverlayState(telemetry, vision, session, pkg)
            }
        }
    }

    private data class QuadState(
        val telemetry: CaptureTelemetry,
        val vision: VisionDetectionResult,
        val session: com.android.casipong.chesstify.engine.SharedChessState,
        val pkg: String?
    )

    private fun updateScanLockOverlayState(
        telemetry: CaptureTelemetry,
        vision: VisionDetectionResult,
        session: com.android.casipong.chesstify.engine.SharedChessState,
        pkg: String?
    ) {
        val externalPkg = pkg?.takeIf {
            it.isNotBlank() && it != packageName && it !in ChessAppMonitor.IGNORED_SYSTEM_PACKAGES
        }
        if (externalPkg != null && externalPkg != lastScanPackage) {
            lastScanPackage = externalPkg
            scanLockShownForSession = false
            overlayWindowManager.resetBoardPositioning()
        }

        if (!telemetry.isCapturing) {
            scanLockShownForSession = false
            overlayWindowManager.resetBoardPositioning()
            overlayWindowManager.hideScanLock()
            overlayWindowManager.hidePipBoard()
            return
        }

        if (ChesstifyApp.isSelfInForeground ||
            session.isCalibratingBoard ||
            session.overlayMode == OverlayMode.HIDDEN ||
            !overlayWindowManager.isAttached
        ) {
            overlayWindowManager.hideScanLock()
            overlayWindowManager.hidePipBoard()
            return
        }

        overlayWindowManager.hideScanLock()

        // PiP visibility is driven only by session lifecycle state, never by per-frame vision
        // flags such as isBoardTransitioning or SEARCHING; otherwise the window is torn down
        // and re-created on every board animation and flickers. Detected board rects only
        // reposition the existing window.
        if (session.pipBoardVisible && !session.isAssistantPaused) {
            val displayRect = overlayWindowManager.positionForDetectedBoard(vision)
            if (displayRect != null) scanLockShownForSession = true
            overlayWindowManager.showOrUpdatePipBoard(displayRect)
        } else {
            overlayWindowManager.hidePipBoard()
        }
    }

    private fun updateAppMonitorState() {
        val shouldMonitor = ChessAppMonitor.hasUsageStatsPermission(this) &&
            (autoPopupArmed || overlayWindowManager.isAttached || screenFrameGrabber.isCapturingActive)
        if (shouldMonitor) {
            chessAppMonitor.start()
        } else {
            chessAppMonitor.stop()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServiceCleanly()
                return START_NOT_STICKY
            }
            ACTION_STOP_CAPTURE -> {
                handleStopCapture()
                return if (overlayWindowManager.isAttached || autoPopupArmed) START_STICKY else START_NOT_STICKY
            }
            ACTION_START_CAPTURE -> {
                handleStartCapture(intent)
                return START_STICKY
            }
            ACTION_PREPARE_CAPTURE -> {
                if (!promoteForeground(isProjectionProtected)) return START_NOT_STICKY
                return START_STICKY
            }
            ACTION_CANCEL_PREPARE_CAPTURE -> {
                if (!isProjectionProtected && !overlayWindowManager.isAttached && !autoPopupArmed) {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
            ACTION_SYNC_NOW -> {
                recognitionPipeline.syncNow()
                return START_STICKY
            }
            ACTION_AUTO_DETECT_BOARD -> {
                scanLockShownForSession = false
                overlayWindowManager.resetBoardPositioning()
                recognitionPipeline.clearManualRoiForAutoDetect()
                return START_STICKY
            }
            ACTION_RESYNC -> {
                scanLockShownForSession = false
                overlayWindowManager.resetBoardPositioning()
                recognitionPipeline.reset(screenFrameGrabber.isCapturingActive)
                return START_STICKY
            }
            ACTION_RESET_BOARD_LOCK -> {
                scanLockShownForSession = false
                overlayWindowManager.resetBoardPositioning()
                recognitionPipeline.resetBoardLockAndCalibration(screenFrameGrabber.isCapturingActive)
                return START_STICKY
            }
            ACTION_ARM_AUTO_POPUP -> {
                if (!promoteForeground(isProjectionProtected)) return START_NOT_STICKY
                if (ChessAppMonitor.hasUsageStatsPermission(this)) chessAppMonitor.start()
                return START_STICKY
            }
            ACTION_SHOW_CALIBRATION -> {
                if (!promoteForeground(isProjectionProtected)) return START_NOT_STICKY
                if (Settings.canDrawOverlays(this)) {
                    ensureOverlayAttached(visible = true)
                    overlayWindowManager.showCalibrationBox()
                }
                return START_STICKY
            }
            ACTION_SET_EXPANDED -> {
                EngineSessionHolder.setOverlayMode(OverlayMode.EXPANDED)
                return START_STICKY
            }
            ACTION_SET_PILL -> {
                EngineSessionHolder.setOverlayMode(OverlayMode.COMPACT_PILL)
                return START_STICKY
            }
        }

        val includeProjection = isProjectionProtected
        if (!promoteForeground(includeProjection)) return START_NOT_STICKY
        if (!Settings.canDrawOverlays(this)) {
            if (!includeProjection && !autoPopupArmed) stopServiceCleanly()
            return START_NOT_STICKY
        }
        ensureOverlayAttached(visible = true)
        return START_STICKY
    }

    override fun onDestroy() {
        chessAppMonitor.shutdown()
        recognitionPipeline.shutdown()
        screenFrameGrabber.shutdown()
        clearVisionAndCaptureState(isCapturing = false)
        EngineSessionHolder.setSyncStatus(SyncStatus.IDLE)
        overlayWindowManager.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Intentional no-op: keep active MediaProjection and overlay running across app switches.
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleChessAppForegroundChange(isChessApp: Boolean) {
        if (!autoPopupArmed || !Settings.canDrawOverlays(this)) return
        if (isChessApp) {
            if (EngineSessionHolder.sessionState.value.overlayMode == OverlayMode.HIDDEN) {
                EngineSessionHolder.setOverlayMode(lastVisibleMode)
            }
            ensureOverlayAttached(visible = true)
        }
        // Leaving a chess app must never stop casting or hide the PiP: capture and the PiP stay
        // alive until the user stops them manually (or the system revokes MediaProjection).
    }

    private fun handleStartCapture(intent: Intent) {
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        intent.removeExtra(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            completeCaptureAttachAck(false)
            if (!overlayWindowManager.isAttached && !autoPopupArmed && !screenFrameGrabber.isCapturingActive) {
                stopServiceCleanly()
            }
            return
        }

        projectionStartingOrActive = true
        if (!promoteForeground(isCapturing = true, forceForegroundCall = true)) {
            projectionStartingOrActive = false
            completeCaptureAttachAck(false)
            return
        }

        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = runCatching { projectionManager.getMediaProjection(resultCode, resultData) }.getOrNull()
        if (projection == null) {
            projectionStartingOrActive = false
            completeCaptureAttachAck(false)
            demoteAfterProjectionStopped(revokedBySystem = false)
            return
        }

        MediaProjectionHolder.set(projection)
        if (!screenFrameGrabber.start(projection)) {
            projectionStartingOrActive = false
            MediaProjectionHolder.clearAndStop()
            completeCaptureAttachAck(false)
            demoteAfterProjectionStopped(revokedBySystem = false)
            return
        }

        lastRevocationReason = null
        ServiceNotificationHelper.notifyStatus(this, isCapturing = true)
        if (!recognitionPipeline.isGameSynced) {
            EngineSessionHolder.setSyncStatus(SyncStatus.SEARCHING)
        }
        updateAppMonitorState()
        if (Settings.canDrawOverlays(this)) ensureOverlayAttached(visible = true)
        completeCaptureAttachAck(true)
    }

    private fun handleStopCapture() {
        projectionStartingOrActive = false
        lastRevocationReason = null
        screenFrameGrabber.stop()
        demoteAfterProjectionStopped(revokedBySystem = false)
    }

    private fun demoteAfterProjectionStopped(
        revokedBySystem: Boolean,
        stopTelemetry: CaptureTelemetry? = null
    ) {
        projectionStartingOrActive = false
        if (revokedBySystem) {
            val moveNum = EngineSessionHolder.sessionState.value.snapshot.fullMoveNumber.coerceAtLeast(1)
            val reason = "Stopped by system at move $moveNum"
            lastRevocationReason = reason
            recognitionPipeline.pauseOnProjectionStopped()
            val paused = recognitionPipeline.isGameSynced
            val baseTelemetry = stopTelemetry ?: _captureTelemetry.value
            _captureTelemetry.value = baseTelemetry.copy(
                isCapturing = false,
                statusLabel = if (paused) "PAUSED" else "STOPPED",
                stopReason = reason
            )
        } else {
            lastRevocationReason = null
            clearVisionAndCaptureState(isCapturing = false)
            EngineSessionHolder.setSyncStatus(SyncStatus.IDLE)
        }

        if (revokedBySystem || overlayWindowManager.isAttached || autoPopupArmed) {
            if (promoteForeground(isCapturing = false, castingStopped = revokedBySystem)) {
                ServiceNotificationHelper.notifyStatus(
                    context = this,
                    isCapturing = false,
                    castingStopped = revokedBySystem
                )
            }
        } else {
            stopServiceCleanly()
        }
    }

    private fun ensureOverlayAttached(visible: Boolean) {
        if (visible && EngineSessionHolder.sessionState.value.overlayMode == OverlayMode.HIDDEN) {
            EngineSessionHolder.setOverlayMode(lastVisibleMode)
        }
        if (!overlayWindowManager.isAttached) {
            if (!overlayWindowManager.attach() && !screenFrameGrabber.isCapturingActive && !autoPopupArmed) {
                stopServiceCleanly()
            }
        } else {
            overlayWindowManager.setHidden(!visible)
        }
        updateAppMonitorState()
    }

    private fun promoteForeground(
        isCapturing: Boolean,
        castingStopped: Boolean = false,
        forceForegroundCall: Boolean = false
    ): Boolean {
        val notification = ServiceNotificationHelper.buildNotification(
            context = this,
            isCapturing = isCapturing,
            castingStopped = castingStopped
        )
        val serviceType = ServiceNotificationHelper.foregroundServiceTypes(isCapturing)
        if (!forceForegroundCall && foregroundStarted && currentForegroundTypes == serviceType) {
            // Already running in foreground with the exact required types; update notification
            // directly instead of re-invoking startForeground(..., MEDIA_PROJECTION) from background.
            ServiceNotificationHelper.notifyWithNotification(this, notification)
            return true
        }
        return try {
            ServiceCompat.startForeground(this, ServiceNotificationHelper.NOTIFICATION_ID, notification, serviceType)
            foregroundStarted = true
            currentForegroundTypes = serviceType
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to update foreground service (isCapturing=$isCapturing)", t)
            if (foregroundStarted) {
                ServiceNotificationHelper.notifyWithNotification(this, notification)
                return true
            }
            if (!screenFrameGrabber.isCapturingActive) {
                stopSelf()
            }
            false
        }
    }

    private fun stopServiceCleanly() {
        projectionStartingOrActive = false
        completeCaptureAttachAck(false)
        lastRevocationReason = null
        foregroundStarted = false
        currentForegroundTypes = 0
        chessAppMonitor.stop()
        screenFrameGrabber.stop()
        clearVisionAndCaptureState(isCapturing = false)
        overlayWindowManager.detach()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun clearVisionAndCaptureState(isCapturing: Boolean) {
        recognitionPipeline.reset(isCapturing = isCapturing)
        _detectedSnapshot.value = null
        _visionDetection.value = VisionDetectionResult()
        _captureTelemetry.value = CaptureTelemetry()
    }

    companion object {
        private const val TAG = "ChessAssistantService"
        const val ACTION_START = "com.android.casipong.chesstify.action.START_OVERLAY"
        const val ACTION_STOP = "com.android.casipong.chesstify.action.STOP_OVERLAY"
        const val ACTION_PREPARE_CAPTURE = "com.android.casipong.chesstify.action.PREPARE_CAPTURE"
        const val ACTION_CANCEL_PREPARE_CAPTURE = "com.android.casipong.chesstify.action.CANCEL_PREPARE_CAPTURE"
        const val ACTION_START_CAPTURE = "com.android.casipong.chesstify.action.START_CAPTURE"
        const val ACTION_STOP_CAPTURE = "com.android.casipong.chesstify.action.STOP_CAPTURE"
        const val ACTION_RESYNC = "com.android.casipong.chesstify.action.RESYNC_GAME"
        const val ACTION_SYNC_NOW = "com.android.casipong.chesstify.action.SYNC_NOW"
        const val ACTION_AUTO_DETECT_BOARD = "com.android.casipong.chesstify.action.AUTO_DETECT_BOARD"
        const val ACTION_RESET_BOARD_LOCK = "com.android.casipong.chesstify.action.RESET_BOARD_LOCK"
        const val ACTION_SHOW_CALIBRATION = "com.android.casipong.chesstify.action.SHOW_CALIBRATION"
        const val ACTION_ARM_AUTO_POPUP = "com.android.casipong.chesstify.action.ARM_AUTO_POPUP"
        const val ACTION_SET_EXPANDED = "com.android.casipong.chesstify.action.SET_EXPANDED"
        const val ACTION_SET_PILL = "com.android.casipong.chesstify.action.SET_PILL"

        private const val EXTRA_RESULT_CODE = "extra_projection_result_code"
        private const val EXTRA_RESULT_DATA = "extra_projection_result_data"

        private val _captureTelemetry = MutableStateFlow(CaptureTelemetry())
        val captureTelemetry: StateFlow<CaptureTelemetry> = _captureTelemetry.asStateFlow()

        private val _detectedSnapshot = MutableStateFlow<BoardSnapshot?>(null)
        val detectedSnapshot: StateFlow<BoardSnapshot?> = _detectedSnapshot.asStateFlow()

        private val _visionDetection = MutableStateFlow(VisionDetectionResult())
        val visionDetection: StateFlow<VisionDetectionResult> = _visionDetection.asStateFlow()

        private val _foregroundPackage = MutableStateFlow<String?>(null)
        val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

        private val pendingCaptureAttachAck = AtomicReference<CompletableDeferred<Boolean>?>(null)

        fun start(context: Context) = sendCommand(context, ACTION_START, foreground = true)
        fun stop(context: Context) = sendCommand(context, ACTION_STOP, foreground = false)
        fun prepareForCapture(context: Context) = sendCommand(context, ACTION_PREPARE_CAPTURE, foreground = true)
        fun cancelPreparedCapture(context: Context) = sendCommand(context, ACTION_CANCEL_PREPARE_CAPTURE, foreground = false)
        fun stopCapture(context: Context) = sendCommand(context, ACTION_STOP_CAPTURE, foreground = false)
        fun resetBoardLock(context: Context) = sendCommand(context, ACTION_RESET_BOARD_LOCK, foreground = false)
        fun autoDetectBoard(context: Context) = sendCommand(context, ACTION_AUTO_DETECT_BOARD, foreground = false)
        fun syncNow(context: Context) = sendCommand(context, ACTION_SYNC_NOW, foreground = false)
        fun resync(context: Context) = sendCommand(context, ACTION_RESYNC, foreground = false)
        fun showBoardCalibrationBox(context: Context) = sendCommand(context, ACTION_SHOW_CALIBRATION, foreground = true)
        fun armAutoPopup(context: Context) = sendCommand(context, ACTION_ARM_AUTO_POPUP, foreground = true)

        fun startCapture(context: Context, resultCode: Int, resultData: Intent) {
            val ack = CompletableDeferred<Boolean>()
            pendingCaptureAttachAck.getAndSet(ack)?.complete(false)
            val intent = Intent(context, ChessAssistantService::class.java).apply {
                action = ACTION_START_CAPTURE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        suspend fun awaitCaptureStartHandled(timeoutMs: Long = 1_500L): Boolean {
            val ack = pendingCaptureAttachAck.get() ?: return false
            return withTimeoutOrNull(timeoutMs) { ack.await() } ?: false
        }

        private fun completeCaptureAttachAck(success: Boolean) {
            pendingCaptureAttachAck.getAndSet(null)?.complete(success)
        }

        private fun sendCommand(context: Context, action: String, foreground: Boolean) {
            val intent = Intent(context, ChessAssistantService::class.java).apply { this.action = action }
            if (foreground) ContextCompat.startForegroundService(context, intent) else context.startService(intent)
        }
    }
}
