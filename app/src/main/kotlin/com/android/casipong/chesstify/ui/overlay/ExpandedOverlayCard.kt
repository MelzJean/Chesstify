package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.engine.SharedChessState
import com.android.casipong.chesstify.ui.components.formatMoveWithPromotion
import com.android.casipong.chesstify.ui.theme.MissionControlColors

/**
 * Draggable Mission Control Floating HUD card pinned above the target chess app.
 * Automatically transitions into the 4-piece Promotion Suggestion HUD when a pawn promotion
 * move is recommended on the user's turn.
 */
@Composable
fun ExpandedOverlayCard(
    sessionState: SharedChessState,
    evaluation: EngineEvaluation,
    isCapturing: Boolean,
    liveFps: Int,
    isExpanded: Boolean,
    onDrag: (Float, Float) -> Unit,
    onFlipBoard: () -> Unit,
    onCalibrateBoard: () -> Unit,
    onToggleExpandCollapse: () -> Unit,
    onCloseOverlay: () -> Unit,
    onReCast: () -> Unit,
    onSyncNow: () -> Unit,
    onToggleArrows: () -> Unit,
    onTogglePauseOrReCast: () -> Unit,
    onSelectPromotionPiece: (Char) -> Unit,
    modifier: Modifier = Modifier
) {
    val syncedEval = sessionState.selectedEvaluation.takeIf { it.fen == sessionState.snapshot.fen }
        ?: evaluation.takeIf { it.fen == sessionState.snapshot.fen }
    val isUserTurn = sessionState.isUserTurn

    val promotionModel = if (isUserTurn && !sessionState.isAssistantPaused) {
        PromotionHudResolver.resolve(
            evaluation = syncedEval,
            sideToMove = sessionState.snapshot.sideToMove,
            selectedOverride = sessionState.selectedPromotionPiece
        )
    } else {
        null
    }

    val hudShape = RoundedCornerShape(10.dp)
    val borderColor = if (promotionModel != null ||
        (isCapturing && !sessionState.isAssistantPaused && sessionState.syncStatus == SyncStatus.SYNCED)
    ) {
        MissionControlColors.Primary
    } else {
        MissionControlColors.OutlineVariant
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(hudShape)
            .background(MissionControlColors.SurfaceContainer.copy(alpha = 0.96f))
            .border(BorderStroke(1.dp, borderColor), hudShape)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    }
                },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = "Drag HUD",
                    tint = MissionControlColors.OnSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )

                Text(
                    text = "Chesstify",
                    color = MissionControlColors.OnSurface,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )

                HudStatusPill(
                    isCapturing = isCapturing,
                    isPaused = sessionState.isAssistantPaused,
                    isPromotion = promotionModel != null,
                    syncStatus = sessionState.syncStatus,
                    liveFps = liveFps,
                    onReCast = onReCast
                )

                if (!isExpanded && isUserTurn && !sessionState.isAssistantPaused) {
                    val quickMove = promotionModel?.activeChoice?.moveLabel
                        ?: syncedEval?.bestMove?.let(::formatMoveWithPromotion)
                    if (!quickMove.isNullOrBlank()) {
                        Text(
                            text = quickMove,
                            color = MissionControlColors.Secondary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isExpanded) {
                    HudSquareIconButton(
                        icon = Icons.Rounded.GridOn,
                        contentDescription = "Calibrate board box",
                        tint = MissionControlColors.Secondary,
                        onClick = onCalibrateBoard
                    )
                    HudSquareIconButton(
                        icon = Icons.Rounded.SwapVert,
                        contentDescription = "Flip board",
                        tint = MissionControlColors.OnSurface,
                        onClick = onFlipBoard
                    )
                }
                HudSquareIconButton(
                    icon = if (isExpanded) Icons.Rounded.UnfoldLess else Icons.Rounded.UnfoldMore,
                    contentDescription = if (isExpanded) "Collapse HUD" else "Expand HUD",
                    tint = MissionControlColors.OnSurface,
                    onClick = onToggleExpandCollapse
                )
                HudSquareIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Close overlay",
                    tint = MissionControlColors.Tertiary,
                    onClick = onCloseOverlay
                )
            }
        }

        if (isExpanded) {
            if (promotionModel != null) {
                PromotionHudSection(
                    model = promotionModel,
                    onSelectChoice = onSelectPromotionPiece
                )
            } else {
                HudTelemetryRow(
                    isUserTurn = isUserTurn && !sessionState.isAssistantPaused,
                    syncedEval = syncedEval
                )
            }

            HudControlRow(
                arrowsVisible = sessionState.showProjectedArrows,
                pipBoardVisible = sessionState.pipBoardVisible,
                isPaused = sessionState.isAssistantPaused,
                isCapturing = isCapturing,
                onToggleArrows = onToggleArrows,
                onShowPipBoard = { EngineSessionHolder.setPipBoardVisible(true) },
                onResync = { if (isCapturing) onSyncNow() else onReCast() },
                onTogglePauseOrReCast = onTogglePauseOrReCast
            )
        }
    }
}

@Composable
private fun HudStatusPill(
    isCapturing: Boolean,
    isPaused: Boolean,
    isPromotion: Boolean,
    syncStatus: SyncStatus,
    liveFps: Int,
    onReCast: () -> Unit
) {
    val (label, bgColor, textColor) = when {
        isPromotion -> Triple(
            "PROMOTION",
            MissionControlColors.SurfaceVariant,
            MissionControlColors.Primary
        )
        !isCapturing -> Triple(
            if (syncStatus == SyncStatus.PAUSED) "PAUSED" else "STOPPED",
            MissionControlColors.SurfaceContainerHigh,
            MissionControlColors.Tertiary
        )
        isPaused -> Triple(
            "PAUSED",
            MissionControlColors.SurfaceContainerHigh,
            MissionControlColors.OnSurfaceVariant
        )
        syncStatus == SyncStatus.SYNCED -> Triple(
            "LIVE • ${liveFps.coerceAtLeast(1)} FPS",
            MissionControlColors.SurfaceVariant,
            MissionControlColors.Primary
        )
        syncStatus == SyncStatus.SEARCHING -> Triple(
            "SCANNING",
            MissionControlColors.SurfaceContainerHigh,
            MissionControlColors.Secondary
        )
        else -> Triple(
            "LIVE",
            MissionControlColors.SurfaceVariant,
            MissionControlColors.Primary
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(999.dp)
            )
            .then(if (!isCapturing) Modifier.clickable(onClick = onReCast) else Modifier)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 10.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}
