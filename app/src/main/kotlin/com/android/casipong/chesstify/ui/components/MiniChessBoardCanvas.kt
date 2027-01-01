package com.android.casipong.chesstify.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors

/**
 * Hardware-accelerated Compose [Canvas] chessboard supporting White/Black orientation
 * flipping, legal move indicators, crisp vector pieces, and a user-side-only best-move arrow.
 */
@Composable
fun MiniChessBoardCanvas(
    snapshot: BoardSnapshot,
    orientation: PlayerSide,
    modifier: Modifier = Modifier,
    selectedSquare: String? = null,
    legalTargetSquares: Set<String> = emptySet(),
    lastMoveUci: String? = null,
    kingInCheckSquare: String? = null,
    isCheckmate: Boolean = false,
    bestMove: String? = null,
    userSide: PlayerSide = snapshot.sideToMove,
    showCoordinates: Boolean = true,
    cornerRadius: Dp = 12.dp,
    borderColor: Color = LiquidGlassColors.GlassBorderCyan,
    onSquareTapped: ((String) -> Unit)? = null
) {
    val textMeasurer = rememberTextMeasurer()
    val currentOrientation by rememberUpdatedState(orientation)
    val currentTapHandler by rememberUpdatedState(onSquareTapped)
    val moveAnim = remember { Animatable(1f) }
    val kingFallAnim = remember { Animatable(0f) }
    val glowPulse = if (kingInCheckSquare != null) {
        val glowTransition = rememberInfiniteTransition(label = "KingCheckGlow")
        val animatedGlow by glowTransition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "KingCheckGlowPulse"
        )
        animatedGlow
    } else {
        0f
    }
    LaunchedEffect(isCheckmate, kingInCheckSquare) {
        if (isCheckmate && kingInCheckSquare != null) {
            kingFallAnim.snapTo(0f)
            kingFallAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 720, easing = FastOutSlowInEasing)
            )
        } else {
            kingFallAnim.snapTo(0f)
        }
    }
    val animFrom = lastMoveUci?.takeIf { it.length >= 4 }?.substring(0, 2)?.lowercase()
    val animTo = lastMoveUci?.takeIf { it.length >= 4 }?.substring(2, 4)?.lowercase()

    LaunchedEffect(lastMoveUci, snapshot.fen) {
        if (animFrom != null && animTo != null) {
            moveAnim.snapTo(0f)
            moveAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
            )
        } else {
            moveAnim.snapTo(1f)
        }
    }

    val boardShape = RoundedCornerShape(cornerRadius)
    val tapModifier = if (onSquareTapped != null) {
        Modifier.pointerInput(Unit) {
            detectTapGestures { offset ->
                val boardSize = minOf(size.width, size.height).toFloat()
                if (boardSize <= 0f) return@detectTapGestures
                val squareSize = boardSize / 8f
                val visualCol = (offset.x / squareSize).toInt().coerceIn(0, 7)
                val visualRow = (offset.y / squareSize).toInt().coerceIn(0, 7)
                val (row, col) = visualToModelCoords(visualRow, visualCol, currentOrientation)
                currentTapHandler?.invoke(BoardSnapshot.squareName(row, col))
            }
        }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .aspectRatio(1f)
            .clip(boardShape)
            .border(BorderStroke(1.dp, borderColor), boardShape)
            .then(tapModifier)
    ) {
        val boardSize = minOf(size.width, size.height)
        val sq = boardSize / 8f
        val lastFrom = lastMoveUci?.takeIf { it.length >= 4 }?.substring(0, 2)?.lowercase()
        val lastTo = lastMoveUci?.takeIf { it.length >= 4 }?.substring(2, 4)?.lowercase()

        for (visualRow in 0..7) {
            for (visualCol in 0..7) {
                val (row, col) = visualToModelCoords(visualRow, visualCol, orientation)
                val squareName = BoardSnapshot.squareName(row, col)
                val topLeft = Offset(visualCol * sq, visualRow * sq)
                val isLight = (row + col) % 2 == 0

                drawRect(
                    color = if (isLight) {
                        LiquidGlassColors.BoardLightSquare
                    } else {
                        LiquidGlassColors.BoardDarkSquare
                    },
                    topLeft = topLeft,
                    size = Size(sq, sq)
                )

                if (squareName == lastFrom || squareName == lastTo) {
                    drawRect(
                        color = LiquidGlassColors.BoardLastMoveSquare,
                        topLeft = topLeft,
                        size = Size(sq, sq)
                    )
                }

                if (squareName == selectedSquare) {
                    drawRect(
                        color = LiquidGlassColors.BoardSelectedSquare,
                        topLeft = topLeft,
                        size = Size(sq, sq)
                    )
                }

                val piece = snapshot.board.getOrNull(row)?.getOrNull(col)
                val isKingInCheck = squareName == kingInCheckSquare && piece?.kind == PieceKind.KING

                if (isKingInCheck) {
                    val center = Offset(topLeft.x + sq / 2f, topLeft.y + sq / 2f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xD9FF2D55).copy(alpha = 0.45f + 0.4f * glowPulse),
                                Color(0x55FF2D55).copy(alpha = 0.25f + 0.25f * glowPulse),
                                Color.Transparent
                            ),
                            center = center,
                            radius = sq * 0.85f
                        ),
                        radius = sq * 0.85f,
                        center = center
                    )
                    drawCircle(
                        color = Color(0xFFFF4D6D).copy(alpha = 0.35f + 0.55f * glowPulse),
                        radius = sq * (0.40f + 0.07f * glowPulse),
                        center = center,
                        style = Stroke(width = (sq * 0.055f).coerceAtLeast(1.5f))
                    )
                }

                if (showCoordinates) {
                    drawSquareCoordinate(
                        textMeasurer = textMeasurer,
                        visualRow = visualRow,
                        visualCol = visualCol,
                        squareName = squareName,
                        topLeft = topLeft,
                        squareSize = sq,
                        isLightSquare = isLight
                    )
                }

                val isAnimatingMove = moveAnim.value < 1f && animFrom != null && animTo != null
                val skipAnimPiece = isAnimatingMove && squareName == animTo
                if (piece != null && !skipAnimPiece) {
                    val fall = if (isCheckmate && isKingInCheck) kingFallAnim.value else 0f
                    if (fall > 0f) {
                        val center = Offset(topLeft.x + sq / 2f, topLeft.y + sq / 2f)
                        translate(
                            left = sq * 0.10f * fall,
                            top = sq * 0.18f * fall
                        ) {
                            rotate(degrees = 76f * fall, pivot = center) {
                                ChessPieceRenderer.drawPiece(
                                    drawScope = this,
                                    piece = piece,
                                    topLeft = topLeft,
                                    squareSize = sq,
                                    checkGlow = 0.55f + 0.45f * glowPulse
                                )
                            }
                        }
                    } else {
                        ChessPieceRenderer.drawPiece(
                            drawScope = this,
                            piece = piece,
                            topLeft = topLeft,
                            squareSize = sq,
                            checkGlow = if (isKingInCheck) glowPulse else 0f
                        )
                    }
                }

                if (squareName in legalTargetSquares) {
                    val center = Offset(topLeft.x + sq / 2f, topLeft.y + sq / 2f)
                    if (piece == null) {
                        drawCircle(
                            color = LiquidGlassColors.BoardLegalDot,
                            radius = sq * 0.15f,
                            center = center
                        )
                    } else {
                        drawCircle(
                            color = LiquidGlassColors.BoardLegalDot,
                            radius = sq * 0.43f,
                            center = center,
                            style = Stroke(width = sq * 0.085f)
                        )
                    }
                }
            }
        }

        val animProgress = moveAnim.value
        if (animProgress < 1f && animFrom != null && animTo != null) {
            val fromRC = BoardSnapshot.parseSquare(animFrom)
            val toRC = BoardSnapshot.parseSquare(animTo)
            val movingPiece = snapshot.pieceAt(animTo)
            if (fromRC != null && toRC != null && movingPiece != null) {
                val (fromRow, fromCol) = fromRC
                val (toRow, toCol) = toRC
                val fromVisualRow = if (orientation == PlayerSide.WHITE) fromRow else 7 - fromRow
                val fromVisualCol = if (orientation == PlayerSide.WHITE) fromCol else 7 - fromCol
                val toVisualRow = if (orientation == PlayerSide.WHITE) toRow else 7 - toRow
                val toVisualCol = if (orientation == PlayerSide.WHITE) toCol else 7 - toCol
                val x = (fromVisualCol + (toVisualCol - fromVisualCol) * animProgress) * sq
                val y = (fromVisualRow + (toVisualRow - fromVisualRow) * animProgress) * sq
                ChessPieceRenderer.drawPiece(
                    drawScope = this,
                    piece = movingPiece,
                    topLeft = Offset(x, y),
                    squareSize = sq
                )
            }
        }

        val userBestMove = userSideBestMoveArrow(bestMove, snapshot, userSide)
        if (userBestMove != null) {
            drawMoveArrow(
                uciMove = userBestMove,
                orientation = orientation,
                squareSize = sq,
                color = LiquidGlassColors.BestMoveArrow,
                shaftScale = 0.16f,
                headScale = 0.36f
            )
            drawPromotionBadge(
                textMeasurer = textMeasurer,
                uciMove = userBestMove,
                orientation = orientation,
                squareSize = sq
            )
        }
    }
}
