package com.android.casipong.chesstify.service

import android.content.Context
import android.graphics.Rect
import android.provider.Settings
import android.view.WindowManager
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.ui.overlay.ScanLockPhase
import com.android.casipong.chesstify.vision.recognition.OverlayBoundsTracker
import com.android.casipong.chesstify.vision.recognition.VisionDetectionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Coordinates the single floating PiP board replica window and the short-lived full-screen
 * calibration / auto-detect utility overlays. No HUD telemetry card is attached over the
 * chess app; the recommended move lives exclusively inside the PiP board window.
 */
class OverlayWindowManager(
    private val context: Context,
    private val onRequestStopService: () -> Unit,
    private val onRequestAutoDetect: () -> Unit,
    private val onManualRoiLocked: (ManualBoardRoi) -> Unit
) {
    private val preferences = AssistantPreferences(context)

    private var attached = false
    private var userDraggedSinceLock = false
    private var lastAutoBoardRect: Rect? = null

    private val auxiliaryWindows: OverlayAuxiliaryWindows = OverlayAuxiliaryWindows(
        context = context,
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager,
        preferences = preferences,
        onManualRoiLocked = { roi ->
            userDraggedSinceLock = false
            lastAutoBoardRect = null
            onManualRoiLocked(roi)
        },
        onAutoDetectRequested = {
            userDraggedSinceLock = false
            lastAutoBoardRect = null
            onRequestAutoDetect()
        },
        onCalibrationVisibilityChanged = ::handleCalibrationVisibilityChanged
    )

    private val pipWindow: BoardPipWindowManager = BoardPipWindowManager(
        context = context,
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager,
        getScreenDimensions = ::currentScreenDimensions,
        onClose = ::closeOverlay
    )

    val isAttached: Boolean
        get() = attached

    val isPipVisible: Boolean
        get() = pipWindow.isAttached

    fun attach(): Boolean {
        if (attached) return true
        if (!Settings.canDrawOverlays(context)) return false
        attached = true
        EngineSessionHolder.setOverlayActive(true)
        return true
    }

    fun onOverlayModeChanged(mode: OverlayMode, widthDp: Float = EngineSessionHolder.sessionState.value.overlayWidthDp) {
        setHidden(mode == OverlayMode.HIDDEN)
    }

    fun updateOverlaySize(widthDp: Float, persist: Boolean = false) {
        val clamped = widthDp.coerceIn(
            AssistantPreferences.MIN_OVERLAY_WIDTH_DP,
            AssistantPreferences.MAX_OVERLAY_WIDTH_DP
        )
        EngineSessionHolder.setOverlayWidthDp(clamped)
        if (persist) {
            CoroutineScope(Dispatchers.IO).launch {
                preferences.saveOverlayWidthDp(clamped)
            }
        }
    }

    fun invalidateOverlay() = Unit

    fun resetBoardPositioning() {
        userDraggedSinceLock = false
        lastAutoBoardRect = null
        pipWindow.resetUserDragged()
    }

    /** Computes the detected board's screen rectangle and keeps the PiP outside it. */
    fun positionForDetectedBoard(vision: VisionDetectionResult): Rect? {
        if (!vision.isBoardLocked || vision.frameWidth <= 0 || vision.frameHeight <= 0 || vision.boardWidth <= 0) {
            return null
        }
        val (screenW, screenH) = auxiliaryWindows.getScreenDimensions()
        val scaleX = screenW.toFloat() / vision.frameWidth
        val scaleY = screenH.toFloat() / vision.frameHeight
        val displayRect = Rect(
            (vision.boardLeft * scaleX).roundToInt().coerceIn(0, screenW),
            (vision.boardTop * scaleY).roundToInt().coerceIn(0, screenH),
            (vision.boardRight * scaleX).roundToInt().coerceIn(0, screenW),
            (vision.boardBottom * scaleY).roundToInt().coerceIn(0, screenH)
        )

        val prev = lastAutoBoardRect
        val boardMoved = prev == null ||
            abs(prev.top - displayRect.top) > 16 ||
            abs(prev.bottom - displayRect.bottom) > 16
        lastAutoBoardRect = displayRect
        if (!userDraggedSinceLock && boardMoved) {
            pipWindow.updateBoardRect(displayRect)
        }
        return displayRect
    }

    fun showOrUpdatePipBoard(boardDisplayRect: Rect?) {
        pipWindow.show(boardDisplayRect ?: lastAutoBoardRect)
    }

    fun hidePipBoard() {
        pipWindow.hide()
    }

    fun showOrUpdateScanLock(phase: ScanLockPhase, targetBoardRect: Rect?, onFinished: () -> Unit) {
        auxiliaryWindows.showOrUpdateScanLockOverlay(phase, targetBoardRect, onFinished)
    }

    fun hideScanLock() {
        auxiliaryWindows.hideScanLockOverlay()
    }

    fun setHidden(hidden: Boolean) {
        if (hidden) {
            pipWindow.hide()
            OverlayBoundsTracker.clear()
        }
    }

    fun showCalibrationBox(): Boolean = auxiliaryWindows.showCalibrationBox()

    fun hideCalibrationBox() = auxiliaryWindows.hideCalibrationBox()

    fun shutdown() {
        auxiliaryWindows.shutdown()
        detach()
    }

    fun detach() {
        pipWindow.detach()
        auxiliaryWindows.detachAll()
        attached = false
        userDraggedSinceLock = false
        lastAutoBoardRect = null
        OverlayBoundsTracker.clear()
        EngineSessionHolder.setOverlayActive(false)
    }

    private fun currentScreenDimensions(): Pair<Int, Int> = auxiliaryWindows.getScreenDimensions()

    private fun handleCalibrationVisibilityChanged(isCalibrating: Boolean) {
        if (isCalibrating) pipWindow.hide()
    }

    private fun closeOverlay() {
        EngineSessionHolder.setOverlayMode(OverlayMode.HIDDEN)
        onRequestStopService()
    }
}
