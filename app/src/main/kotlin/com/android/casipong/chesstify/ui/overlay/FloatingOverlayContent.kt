package com.android.casipong.chesstify.ui.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.service.ChessAssistantService
import com.android.casipong.chesstify.ui.capture.ScreenCapturePermissionActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

@Immutable
private data class HudCaptureSummary(
    val isCapturing: Boolean,
    val roundedFps: Int
)

/**
 * Root Compose UI attached to `WindowManager` inside `ChessAssistantService`.
 * Renders the collapsible Mission Control HUD card above the target chess app.
 */
@Composable
fun FloatingOverlayRoute(
    onDrag: (Float, Float) -> Unit,
    onResizeWidth: (Float) -> Unit,
    onPersistOverlaySize: (Float) -> Unit,
    onResync: () -> Unit,
    onSyncNow: () -> Unit,
    onCalibrateBoard: () -> Unit,
    onCloseOverlay: () -> Unit
) {
    val sessionState by EngineSessionHolder.sessionState.collectAsStateWithLifecycle(
        context = Dispatchers.Main.immediate
    )
    val captureSummaryFlow = remember {
        ChessAssistantService.captureTelemetry
            .map { HudCaptureSummary(it.isCapturing, it.fps.roundToInt().coerceIn(0, 60)) }
            .distinctUntilChanged()
    }
    val initialTelemetry = ChessAssistantService.captureTelemetry.value
    val captureSummary by captureSummaryFlow.collectAsStateWithLifecycle(
        initialValue = HudCaptureSummary(
            isCapturing = initialTelemetry.isCapturing,
            roundedFps = initialTelemetry.fps.roundToInt().coerceIn(0, 60)
        ),
        context = Dispatchers.Main.immediate
    )
    val context = LocalContext.current
    val onReCast: () -> Unit = { ScreenCapturePermissionActivity.launch(context) }

    if (sessionState.overlayMode == OverlayMode.HIDDEN) return

    val isExpanded = sessionState.overlayMode == OverlayMode.EXPANDED

    ExpandedOverlayCard(
        sessionState = sessionState,
        evaluation = sessionState.selectedEvaluation,
        isCapturing = captureSummary.isCapturing,
        liveFps = captureSummary.roundedFps.takeIf { it > 0 } ?: 5,
        isExpanded = isExpanded,
        onDrag = onDrag,
        onFlipBoard = {
            EngineSessionHolder.flipOrientation()
            if (captureSummary.isCapturing) onSyncNow()
        },
        onCalibrateBoard = onCalibrateBoard,
        onToggleExpandCollapse = {
            val nextMode = if (isExpanded) OverlayMode.COMPACT_PILL else OverlayMode.EXPANDED
            EngineSessionHolder.setOverlayMode(nextMode)
        },
        onCloseOverlay = onCloseOverlay,
        onReCast = onReCast,
        onSyncNow = onSyncNow,
        onToggleArrows = EngineSessionHolder::toggleProjectedArrows,
        onTogglePauseOrReCast = {
            if (!captureSummary.isCapturing) {
                EngineSessionHolder.setAssistantPaused(false)
                onReCast()
            } else {
                val nowPaused = EngineSessionHolder.toggleAssistantPaused()
                if (!nowPaused) {
                    onSyncNow()
                }
            }
        },
        onSelectPromotionPiece = EngineSessionHolder::selectPromotionPiece
    )
}
