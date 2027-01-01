package com.android.casipong.chesstify.ui.main

import androidx.compose.runtime.Immutable
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.engine.SharedChessState
import com.android.casipong.chesstify.vision.capture.CaptureTelemetry
import com.android.casipong.chesstify.vision.recognition.VisionDetectionResult

@Immutable
data class PendingPromotion(
    val fromSquare: String,
    val toSquare: String,
    val side: PlayerSide
)

@Immutable
data class MainUiState(
    val snapshot: BoardSnapshot = LegalPositionValidator.createStartingSnapshot(),
    val evaluation: EngineEvaluation = EngineEvaluation(),
    val isEngineReady: Boolean = false,
    val engineError: String? = null,
    val orientation: PlayerSide = PlayerSide.WHITE,
    val userSide: PlayerSide = PlayerSide.WHITE,
    val isUserTurn: Boolean = true,
    val selectedSquare: String? = null,
    val legalTargetSquares: Set<String> = emptySet(),
    val lastMoveUci: String? = null,
    val moveTimeMs: Int = DEFAULT_MOVETIME_MS,
    val playStyle: PlayStyle = PlayStyle.DEFAULT,
    val fenInput: String = LegalPositionValidator.STANDARD_START_FEN,
    val fenError: String? = null,
    val gameStatusLabel: String = "White to move",
    val kingInCheckSquare: String? = null,
    val pendingPromotion: PendingPromotion? = null,
    val overlayMode: OverlayMode = OverlayMode.EXPANDED,
    val isOverlayActive: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val captureTelemetry: CaptureTelemetry = CaptureTelemetry(),
    val syncStatus: SyncStatus = SyncStatus.IDLE,
    val visionDebugEnabled: Boolean = false,
    val visionDetection: VisionDetectionResult = VisionDetectionResult(),
    val hasUsageStatsPermission: Boolean = false,
    val autoPopupEnabled: Boolean = false,
    val includeBrowserPopup: Boolean = false,
    val foregroundPackage: String? = null
) {
    companion object {
        const val MIN_MOVETIME_MS = SharedChessState.MIN_MOVETIME_MS
        const val MAX_MOVETIME_MS = SharedChessState.MAX_MOVETIME_MS
        const val DEFAULT_MOVETIME_MS = SharedChessState.DEFAULT_MOVETIME_MS
    }
}

internal data class LocalUiState(
    val selectedSquare: String? = null,
    val legalTargetSquares: Set<String> = emptySet(),
    val fenInput: String = LegalPositionValidator.STANDARD_START_FEN,
    val fenError: String? = null,
    val pendingPromotion: PendingPromotion? = null,
    val hasOverlayPermission: Boolean = false,
    val visionDebugEnabled: Boolean = false,
    val hasUsageStatsPermission: Boolean = false,
    val autoPopupEnabled: Boolean = false,
    val includeBrowserPopup: Boolean = false
)
