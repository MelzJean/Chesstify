package com.android.casipong.chesstify.ui.overlay

import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.ui.components.drawMoveArrow
import com.android.casipong.chesstify.ui.components.userSideBestMoveArrow
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors
import com.android.casipong.chesstify.vision.recognition.NormalizedOverlayBounds
import com.android.casipong.chesstify.vision.recognition.NormalizedSegmentMask
import com.android.casipong.chesstify.vision.recognition.OverlayBoundsTracker
import kotlinx.coroutines.Dispatchers
import kotlin.math.max

/**
 * Click-through (`FLAG_NOT_TOUCHABLE`) overlay projecting the Stockfish best-move vector
 * (`#00A6E0`) strictly on the user's turn and from the user's own piece, a live promotion
 * target piece badge (`#4EDEA3`), and an adjacent evaluation bar directly onto the active
 * chess app's board. Opponent/ponder arrows are never projected.
 */
@Composable
internal fun ProjectedBoardOverlay(
    boardDisplayRect: Rect?,
    screenWidthPx: Int,
    screenHeightPx: Int
) {
    val sessionState by EngineSessionHolder.sessionState.collectAsStateWithLifecycle(
        context = Dispatchers.Main.immediate
    )
    val hostView = LocalView.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    var windowOffsetX by remember { mutableIntStateOf(0) }
    var windowOffsetY by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose { OverlayBoundsTracker.clearProjectedGraphics() }
    }

    val syncedEval = sessionState.selectedEvaluation.takeIf {
        it.fen == sessionState.snapshot.fen
    }
    val shouldProject = boardDisplayRect != null &&
        boardDisplayRect.width() >= 64 &&
        boardDisplayRect.height() >= 64 &&
        screenWidthPx > 0 &&
        screenHeightPx > 0 &&
        sessionState.overlayMode != OverlayMode.HIDDEN &&
        sessionState.syncStatus == SyncStatus.SYNCED &&
        sessionState.showProjectedArrows &&
        !sessionState.isAssistantPaused

    if (!shouldProject) {
        OverlayBoundsTracker.clearProjectedGraphics()
        return
    }

    val board = boardDisplayRect!!
    val promoModel = if (sessionState.isUserTurn) {
        PromotionHudResolver.resolve(
            evaluation = syncedEval,
            sideToMove = sessionState.snapshot.sideToMove,
            selectedOverride = sessionState.selectedPromotionPiece
        )
    } else {
        null
    }

    // User-side only: draw the best-move arrow exclusively on the user's turn and only when the
    // origin square holds one of the user's own pieces. Opponent/ponder arrows are never drawn.
    val rawBestMove = userSideBestMoveArrow(
        uciMove = promoModel?.activeChoice?.uciMove ?: syncedEval?.bestMove,
        snapshot = sessionState.snapshot,
        userSide = sessionState.userSide
    )

    val minLeftMarginForVerticalBarPx = with(density) { 28.dp.toPx() }
    val evalBarGapPx = with(density) { 6.dp.toPx() }
    val verticalBarWidthPx = with(density) { 22.dp.toPx() }
    val horizontalBarHeightPx = with(density) { 16.dp.toPx() }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                val loc = IntArray(2)
                hostView.getLocationOnScreen(loc)
                windowOffsetX = loc[0]
                windowOffsetY = loc[1]
            }
    ) {
        val localLeft = board.left.toFloat() - windowOffsetX
        val localTop = board.top.toFloat() - windowOffsetY
        val boardW = board.width().toFloat().coerceAtLeast(1f)
        val boardH = board.height().toFloat().coerceAtLeast(1f)
        val scaleYRatio = boardH / boardW
        val cellW = boardW / 8f
        val cellH = boardH / 8f
        val cellMax = max(cellW, cellH)
        val maxScreenDim = max(screenWidthPx, screenHeightPx).toFloat().coerceAtLeast(1f)
        val hudScreenRect = OverlayBoundsTracker.getFrameRect(screenWidthPx, screenHeightPx)

        var evalBarScreenRect: NormalizedOverlayBounds? = null
        var bestMask: NormalizedSegmentMask? = null
        var promoBounds: NormalizedOverlayBounds? = null

        val renderContent: DrawScope.() -> Unit = {
            evalBarScreenRect = drawProjectedEvalBar(
                localBoardLeft = localLeft,
                localBoardTop = localTop,
                boardWidth = boardW,
                boardHeight = boardH,
                windowOffX = windowOffsetX.toFloat(),
                windowOffY = windowOffsetY.toFloat(),
                screenW = screenWidthPx.toFloat(),
                screenH = screenHeightPx.toFloat(),
                minLeftMarginPx = minLeftMarginForVerticalBarPx,
                barGapPx = evalBarGapPx,
                vBarWidthPx = verticalBarWidthPx,
                hBarHeightPx = horizontalBarHeightPx,
                centipawns = syncedEval?.centipawns,
                mateIn = syncedEval?.mateIn,
                orientation = sessionState.orientation,
                textMeasurer = textMeasurer
            )

            if (!rawBestMove.isNullOrBlank() && rawBestMove.length >= 4) {
                bestMask = buildProjectedSegmentMask(
                    uci = rawBestMove,
                    boardScreenLeft = board.left.toFloat(),
                    boardScreenTop = board.top.toFloat(),
                    cellW = cellW,
                    cellH = cellH,
                    radiusPx = cellMax * 0.25f,
                    orientation = sessionState.orientation,
                    screenW = screenWidthPx.toFloat(),
                    screenH = screenHeightPx.toFloat(),
                    maxDim = maxScreenDim
                )
                withTransform({
                    translate(localLeft, localTop)
                    scale(scaleX = 1f, scaleY = scaleYRatio, pivot = Offset.Zero)
                }) {
                    val arrowColor = if (syncedEval?.isSearching == true) {
                        LiquidGlassColors.BestMoveArrow.copy(alpha = 0.56f)
                    } else {
                        LiquidGlassColors.BestMoveArrow
                    }
                    drawMoveArrow(
                        uciMove = rawBestMove,
                        orientation = sessionState.orientation,
                        squareSize = cellW,
                        color = arrowColor,
                        shaftScale = 0.15f,
                        headScale = 0.35f
                    )
                    if (rawBestMove.length >= 5 && rawBestMove[4] in charArrayOf('q', 'r', 'b', 'n')) {
                        promoBounds = drawProjectedPromotionPieceBadge(
                            uciMove = rawBestMove,
                            moverSide = sessionState.snapshot.sideToMove,
                            orientation = sessionState.orientation,
                            squareSize = cellW,
                            scaleYRatio = scaleYRatio,
                            boardScreenLeft = board.left.toFloat(),
                            boardScreenTop = board.top.toFloat(),
                            screenW = screenWidthPx.toFloat(),
                            screenH = screenHeightPx.toFloat()
                        )
                    }
                }
            }
        }

        // Clip out the HUD card's screen rectangle so projected vectors never render on top of
        // the HUD if the user drags the HUD card onto the chessboard.
        if (hudScreenRect != null) {
            clipRect(
                left = (hudScreenRect.left - windowOffsetX).toFloat(),
                top = (hudScreenRect.top - windowOffsetY).toFloat(),
                right = (hudScreenRect.right - windowOffsetX).toFloat(),
                bottom = (hudScreenRect.bottom - windowOffsetY).toFloat(),
                clipOp = ClipOp.Difference,
                block = renderContent
            )
        } else {
            renderContent()
        }

        OverlayBoundsTracker.updateProjectedGraphics(
            bestSegment = bestMask,
            promoBounds = promoBounds,
            evalBarBounds = evalBarScreenRect
        )
    }
}
