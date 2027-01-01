package com.android.casipong.chesstify.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Resolves a best-move arrow strictly for the user's side.
 *
 * Returns the normalized UCI move only when it is the user's turn and the move originates
 * from one of the user's own pieces; opponent and ponder moves always return `null`.
 */
fun userSideBestMoveArrow(
    uciMove: String?,
    snapshot: BoardSnapshot,
    userSide: PlayerSide
): String? {
    val clean = uciMove?.trim()?.lowercase()?.takeIf { it.length >= 4 } ?: return null
    if (snapshot.sideToMove != userSide) return null
    if (snapshot.pieceAt(clean.substring(0, 2))?.side != userSide) return null
    return clean
}

internal fun visualToModelCoords(
    visualRow: Int,
    visualCol: Int,
    orientation: PlayerSide
): Pair<Int, Int> = if (orientation == PlayerSide.WHITE) {
    visualRow to visualCol
} else {
    (7 - visualRow) to (7 - visualCol)
}

internal fun squareCenterOffset(
    modelRow: Int,
    modelCol: Int,
    orientation: PlayerSide,
    squareSize: Float
): Offset {
    val visualRow = if (orientation == PlayerSide.WHITE) modelRow else 7 - modelRow
    val visualCol = if (orientation == PlayerSide.WHITE) modelCol else 7 - modelCol
    return Offset(
        x = (visualCol + 0.5f) * squareSize,
        y = (visualRow + 0.5f) * squareSize
    )
}

internal fun DrawScope.drawSquareCoordinate(
    textMeasurer: TextMeasurer,
    visualRow: Int,
    visualCol: Int,
    squareName: String,
    topLeft: Offset,
    squareSize: Float,
    isLightSquare: Boolean
) {
    if (squareSize < 28f) return
    val textColor = if (isLightSquare) {
        LiquidGlassColors.BoardDarkSquare.copy(alpha = 0.85f)
    } else {
        LiquidGlassColors.BoardLightSquare.copy(alpha = 0.9f)
    }
    val style = TextStyle(
        color = textColor,
        fontSize = (squareSize * 0.18f).coerceIn(8f, 12f).sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace
    )

    if (visualCol == 0) {
        val rankLayout = textMeasurer.measure(squareName[1].toString(), style)
        drawText(
            textLayoutResult = rankLayout,
            topLeft = Offset(topLeft.x + squareSize * 0.07f, topLeft.y + squareSize * 0.05f)
        )
    }
    if (visualRow == 7) {
        val fileLayout = textMeasurer.measure(squareName[0].toString(), style)
        drawText(
            textLayoutResult = fileLayout,
            topLeft = Offset(
                topLeft.x + squareSize - fileLayout.size.width - squareSize * 0.07f,
                topLeft.y + squareSize - fileLayout.size.height - squareSize * 0.04f
            )
        )
    }
}

internal fun DrawScope.drawMoveArrow(
    uciMove: String,
    orientation: PlayerSide,
    squareSize: Float,
    color: Color,
    shaftScale: Float,
    headScale: Float
) {
    if (uciMove.length < 4) return
    val from = BoardSnapshot.parseSquare(uciMove.substring(0, 2)) ?: return
    val to = BoardSnapshot.parseSquare(uciMove.substring(2, 4)) ?: return
    if (from == to) return

    val startCenter = squareCenterOffset(from.first, from.second, orientation, squareSize)
    val endCenter = squareCenterOffset(to.first, to.second, orientation, squareSize)

    val dx = endCenter.x - startCenter.x
    val dy = endCenter.y - startCenter.y
    if (hypot(dx, dy) < 1f) return

    val angle = atan2(dy, dx)
    val headLength = squareSize * headScale
    val headHalfWidth = squareSize * (headScale * 0.56f)
    val shaftWidth = squareSize * shaftScale

    val startOffset = squareSize * 0.18f
    val adjustedStart = Offset(
        startCenter.x + cos(angle) * startOffset,
        startCenter.y + sin(angle) * startOffset
    )
    val shaftEnd = Offset(
        endCenter.x - cos(angle) * (headLength * 0.72f),
        endCenter.y - sin(angle) * (headLength * 0.72f)
    )

    drawLine(
        color = color,
        start = adjustedStart,
        end = shaftEnd,
        strokeWidth = shaftWidth,
        cap = StrokeCap.Round
    )

    val baseCenter = Offset(
        endCenter.x - cos(angle) * headLength,
        endCenter.y - sin(angle) * headLength
    )
    val perpAngle = angle + (Math.PI / 2.0).toFloat()
    val leftWing = Offset(
        baseCenter.x + cos(perpAngle) * headHalfWidth,
        baseCenter.y + sin(perpAngle) * headHalfWidth
    )
    val rightWing = Offset(
        baseCenter.x - cos(perpAngle) * headHalfWidth,
        baseCenter.y - sin(perpAngle) * headHalfWidth
    )

    val arrowHead = Path().apply {
        moveTo(endCenter.x, endCenter.y)
        lineTo(leftWing.x, leftWing.y)
        lineTo(rightWing.x, rightWing.y)
        close()
    }
    drawPath(path = arrowHead, color = color)
}

internal fun promotionPieceName(promoChar: Char): String = when (promoChar.lowercaseChar()) {
    'q' -> "Queen"
    'r' -> "Rook"
    'b' -> "Bishop"
    'n' -> "Knight"
    else -> promoChar.uppercaseChar().toString()
}

internal fun formatMoveWithPromotion(uciMove: String): String {
    val clean = uciMove.trim().lowercase()
    if (clean.length < 5) return clean
    val promo = clean[4]
    return if (promo in charArrayOf('q', 'r', 'b', 'n')) {
        "${clean.substring(0, 4)}→${promo.uppercaseChar()}"
    } else {
        clean
    }
}

internal fun DrawScope.drawPromotionBadge(
    textMeasurer: TextMeasurer,
    uciMove: String,
    orientation: PlayerSide,
    squareSize: Float
) {
    val clean = uciMove.trim().lowercase()
    if (clean.length < 5) return
    val promoChar = clean[4]
    if (promoChar !in charArrayOf('q', 'r', 'b', 'n')) return
    val to = BoardSnapshot.parseSquare(clean.substring(2, 4)) ?: return
    val center = squareCenterOffset(to.first, to.second, orientation, squareSize)
    val badgeRadius = (squareSize * 0.34f).coerceAtLeast(8f)

    drawCircle(
        color = Color(0xEE0F172A),
        radius = badgeRadius,
        center = center
    )
    drawCircle(
        color = LiquidGlassColors.AmberPonder,
        radius = badgeRadius,
        center = center,
        style = Stroke(width = (squareSize * 0.065f).coerceAtLeast(1.5f))
    )

    val label = promoChar.uppercaseChar().toString()
    val style = TextStyle(
        color = LiquidGlassColors.AmberPonder,
        fontSize = (squareSize * 0.40f).coerceIn(8f, 22f).sp,
        fontWeight = FontWeight.ExtraBold,
        fontFamily = FontFamily.Monospace
    )
    val layout = textMeasurer.measure(label, style)
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(
            center.x - layout.size.width / 2f,
            center.y - layout.size.height / 2f
        )
    )
}
