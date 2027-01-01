package com.android.casipong.chesstify.service

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.ui.overlay.BoardCalibrationBoxContent
import com.android.casipong.chesstify.ui.overlay.BoardScanLockOverlay
import com.android.casipong.chesstify.ui.overlay.ScanLockPhase
import com.android.casipong.chesstify.ui.theme.ChesstifyTheme
import com.android.casipong.chesstify.vision.recognition.OverlayBoundsTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Manages full-display auxiliary overlay windows in [WindowManager]:
 * 1) Interactive manual 8x8 calibration grid (`BoardCalibrationBoxContent`)
 * 2) Non-interactive animated auto-detection lock-on reticle (`BoardScanLockOverlay`)
 *
 * The PiP board replica is managed separately by [BoardPipWindowManager].
 */
internal class OverlayAuxiliaryWindows(
    private val context: Context,
    private val windowManager: WindowManager,
    private val preferences: AssistantPreferences,
    private val onManualRoiLocked: (ManualBoardRoi) -> Unit,
    private val onAutoDetectRequested: () -> Unit,
    private val onCalibrationVisibilityChanged: (isCalibrating: Boolean) -> Unit
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedSavedRoi: ManualBoardRoi? = null

    private var calibView: ComposeView? = null
    private var calibOwner: OverlayLifecycleOwner? = null

    private var scanView: ComposeView? = null
    private var scanOwner: OverlayLifecycleOwner? = null
    private val scanPhaseState = mutableStateOf(ScanLockPhase.SCANNING)
    private val scanRectState = mutableStateOf<Rect?>(null)
    private var onScanFinishedCallback: () -> Unit = {}

    val isCalibrating: Boolean
        get() = calibView != null

    init {
        ioScope.launch {
            ChessAssistantService.foregroundPackage.collectLatest { pkg ->
                preferences.manualRoiForPackageFlow(pkg).collectLatest { roi ->
                    cachedSavedRoi = roi
                }
            }
        }
    }

    fun showCalibrationBox(): Boolean {
        if (calibView != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        hideScanLockOverlay()

        val savedRoi = cachedSavedRoi
        val (displayW, displayH) = getScreenDimensions()
        val params = createFullScreenParams(touchable = true)
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(owner))
            owner.attachToView(this)
            setContent {
                ChesstifyTheme {
                    BoardCalibrationBoxContent(
                        initialRoi = savedRoi,
                        displayWidthPx = displayW,
                        displayHeightPx = displayH,
                        onConfirmLock = ::confirmCalibrationLock,
                        onAutoDetect = {
                            cachedSavedRoi = null
                            hideCalibrationBox()
                            onAutoDetectRequested()
                        },
                        onCancel = ::hideCalibrationBox
                    )
                }
            }
        }

        owner.onAttach()
        windowManager.addView(view, params)
        calibView = view
        calibOwner = owner
        EngineSessionHolder.setCalibratingBoard(true)
        onCalibrationVisibilityChanged(true)
        return true
    }

    fun hideCalibrationBox() {
        val view = calibView ?: return
        runCatching { windowManager.removeViewImmediate(view) }
        calibOwner?.onDetach()
        calibView = null
        calibOwner = null
        EngineSessionHolder.setCalibratingBoard(false)
        onCalibrationVisibilityChanged(false)
    }

    fun showOrUpdateScanLockOverlay(
        phase: ScanLockPhase,
        targetBoardRect: Rect?,
        onFinished: () -> Unit
    ) {
        if (calibView != null || !Settings.canDrawOverlays(context)) return
        scanPhaseState.value = phase
        scanRectState.value = targetBoardRect?.let(::Rect)
        onScanFinishedCallback = onFinished

        if (scanView != null) return
        val params = createFullScreenParams(touchable = false)
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(owner))
            owner.attachToView(this)
            setContent {
                ChesstifyTheme {
                    BoardScanLockOverlay(
                        phase = scanPhaseState.value,
                        targetBoardRect = scanRectState.value,
                        onLockAnimationFinished = { onScanFinishedCallback() }
                    )
                }
            }
        }
        owner.onAttach()
        windowManager.addView(view, params)
        scanView = view
        scanOwner = owner
    }

    fun hideScanLockOverlay() {
        val view = scanView ?: return
        runCatching { windowManager.removeViewImmediate(view) }
        scanOwner?.onDetach()
        scanView = null
        scanOwner = null
    }

    fun detachAll() {
        hideCalibrationBox()
        hideScanLockOverlay()
        OverlayBoundsTracker.clearProjectedGraphics()
    }

    fun shutdown() {
        detachAll()
        ioScope.cancel()
    }

    private fun confirmCalibrationLock(roi: ManualBoardRoi) {
        if (roi.isValid()) {
            cachedSavedRoi = roi
            val activePkg = ChessAssistantService.foregroundPackage.value
            ioScope.launch {
                preferences.saveLockedRoi(roi, activePkg)
            }
            hideCalibrationBox()
            onManualRoiLocked(roi)
        } else {
            hideCalibrationBox()
        }
    }

    private fun createFullScreenParams(touchable: Boolean): WindowManager.LayoutParams {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val flags = if (touchable) {
            baseFlags
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    @Suppress("DEPRECATION")
    fun getScreenDimensions(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }
}
