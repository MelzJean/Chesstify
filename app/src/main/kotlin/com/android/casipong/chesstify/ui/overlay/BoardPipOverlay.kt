package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.service.ChessAssistantService
import com.android.casipong.chesstify.ui.components.HorizontalEvalBar
import com.android.casipong.chesstify.ui.components.MiniChessBoardCanvas
import com.android.casipong.chesstify.ui.components.formatMoveWithPromotion
import com.android.casipong.chesstify.ui.components.userSideBestMoveArrow
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors
import kotlinx.coroutines.Dispatchers

/**
 * Picture-in-picture replica of the live chess app board, rendered inside its own floating window.
 *
 * Shows the exact synchronized [com.android.casipong.chesstify.core.model.BoardSnapshot] with
 * the user-side best-move arrow drawn on this mirrored board only — never on the real game board.
 * A status dot in the header shows green when synced and orange while still syncing. A thin
 * horizontal evaluation bar sits along the bottom edge. Drag the header to snap the window
 * to another screen corner and drag the bottom bar to resize it.
 */
@Composable
internal fun BoardPipOverlay(
    widthDp: Float,
    isCompact: Boolean,
    onToggleCompact: () -> Unit,
    onClose: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onResize: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sessionState by EngineSessionHolder.sessionState.collectAsStateWithLifecycle(
        context = Dispatchers.Main.immediate
    )
    val evaluation by EngineSessionHolder.evaluation.collectAsStateWithLifecycle(
        context = Dispatchers.Main.immediate
    )
    val syncedEval = sessionState.selectedEvaluation
        .takeIf { it.fen == sessionState.snapshot.fen }
        ?: evaluation.takeIf { it.fen == sessionState.snapshot.fen }

    val currentFen = sessionState.snapshot.fen
    val candidateMove = if (sessionState.showProjectedArrows && !sessionState.isAssistantPaused) {
        userSideBestMoveArrow(syncedEval?.bestMove, sessionState.snapshot, sessionState.userSide)
    } else {
        null
    }
    val stableMove = rememberStablePipValue(
        candidate = candidateMove,
        positionKey = currentFen,
        immediate = syncedEval?.isSearching == false
    )
    val stableMateIn = rememberStablePipValue(
        candidate = syncedEval?.mateIn.takeIf { currentFen == syncedEval?.fen },
        positionKey = currentFen,
        immediate = syncedEval?.isSearching == false
    )
    val bestMove = userSideBestMoveArrow(stableMove, sessionState.snapshot, sessionState.userSide)
    val bestLabel = bestMove?.let(::formatMoveWithPromotion)
    val isSynced = sessionState.syncStatus == SyncStatus.SYNCED
    val isCheckmate = sessionState.gameStatusLabel.startsWith("Checkmate", ignoreCase = true)
    val mateInForUser = stableMateIn?.let { if (sessionState.userSide == PlayerSide.WHITE) it else -it }
    val shellShape = RoundedCornerShape(if (isCompact) 8.dp else 12.dp)

    Column(
        modifier = modifier
            .width(widthDp.dp)
            .clip(shellShape)
            .background(LiquidGlassColors.GlassSurface)
            .border(BorderStroke(1.dp, LiquidGlassColors.GlassBorderCyan), shellShape)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragEnd = onDragEnd,
                        onDragCancel = onDragEnd
                    ) { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    }
                }
                .padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (isCompact) 5.dp else 6.dp)
                    .clip(CircleShape)
                    .background(if (isSynced) Color(0xFF22C55E) else Color(0xFFF59E0B))
                    .semantics {
                        contentDescription = if (isSynced) "Board synced" else "Board syncing"
                    }
            )
            if (mateInForUser != null && !isCheckmate) {
                val mateLabel = if (mateInForUser > 0) {
                    "M$mateInForUser"
                } else {
                    "-M${kotlin.math.abs(mateInForUser)}"
                }
                Text(
                    text = mateLabel,
                    color = if (mateInForUser > 0) Color(0xFF4ADE80) else Color(0xFFFB923C),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (isCompact) 7.sp else 9.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (!isCompact) {
                Text(
                    text = "PiP BOARD",
                    color = LiquidGlassColors.GlassBorderCyan,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (!isCompact) {
                val isLockedMove = bestLabel != null && syncedEval?.isSearching == false
                val depthTag = syncedEval?.depth?.takeIf { bestLabel != null && it > 0 }?.let { " d$it" }.orEmpty()
                val headerMoveText = when {
                    bestLabel == null -> "--"
                    syncedEval?.isSearching == true -> "$bestLabel…$depthTag"
                    else -> "$bestLabel$depthTag"
                }
                Text(
                    text = headerMoveText,
                    color = when {
                        isLockedMove -> Color(0xFF4ADE80)
                        bestLabel != null -> Color(0xFF38BDF8)
                        else -> Color(0x99E2E8F0)
                    },
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            PipIconButton(
                icon = Icons.Rounded.Refresh,
                description = "Re-sync board",
                small = isCompact,
                onClick = { ChessAssistantService.resync(context) }
            )
            PipIconButton(
                icon = if (sessionState.showProjectedArrows) {
                    Icons.Rounded.Visibility
                } else {
                    Icons.Rounded.VisibilityOff
                },
                description = "Toggle recommended move arrow",
                small = isCompact,
                onClick = EngineSessionHolder::toggleProjectedArrows
            )
            PipIconButton(
                icon = if (isCompact) Icons.Rounded.UnfoldMore else Icons.Rounded.UnfoldLess,
                description = if (isCompact) "Enlarge PiP board" else "Shrink PiP board",
                small = isCompact,
                onClick = onToggleCompact
            )
            PipIconButton(
                icon = Icons.Rounded.SwapVert,
                description = "Flip user side",
                small = isCompact,
                onClick = EngineSessionHolder::flipOrientation
            )
            PipIconButton(
                icon = Icons.Rounded.Close,
                description = "Hide PiP board",
                small = isCompact,
                onClick = onClose
            )
        }

        MiniChessBoardCanvas(
            snapshot = sessionState.snapshot,
            orientation = sessionState.orientation,
            lastMoveUci = sessionState.lastMoveUci,
            kingInCheckSquare = sessionState.kingInCheckSquare,
            isCheckmate = isCheckmate,
            bestMove = bestMove,
            userSide = sessionState.userSide,
            showCoordinates = !isCompact,
            cornerRadius = 0.dp,
            borderColor = LiquidGlassColors.GlassBorderCyan,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onResize(dragAmount.x, dragAmount.y)
                    }
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HorizontalEvalBar(
                centipawns = syncedEval?.centipawns,
                mateIn = stableMateIn,
                orientation = sessionState.orientation,
                barHeight = 5.dp,
                showLabel = false,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.UnfoldMore,
                contentDescription = "Drag to resize PiP board",
                tint = Color(0x9938BDF8),
                modifier = Modifier.size(9.dp)
            )
        }
    }
}
