package com.android.casipong.chesstify.ui.overlay

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.components.ChessPieceRenderer
import com.android.casipong.chesstify.ui.components.squareCenterOffset
import com.android.casipong.chesstify.ui.theme.MissionControlColors
import com.android.casipong.chesstify.vision.recognition.NormalizedOverlayBounds
import com.android.casipong.chesstify.vision.recognition.NormalizedSegmentMask
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

internal fun DrawScope.drawProjectedEvalBar(
    localBoardLeft: Float,
    localBoardTop: Float,
    boardWidth: Float,
    boardHeight: Float,
    windowOffX: Float,
    windowOffY: Float,
    screenW: Float,
    screenH: Float,
    minLeftMarginPx: Float,
    barGapPx: Float,
    vBarWidthPx: Float,
    hBarHeightPx: Float,
    centipawns: Int?,
    mateIn: Int?,
    orientation: PlayerSide,
    textMeasurer: TextMeasurer
): NormalizedOverlayBounds? {
    val whiteFraction = computeProjectedWhiteFraction(centipawns, mateIn)
    val label = formatProjectedCompactScore(centipawns, mateIn)
    val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())

    if (localBoardLeft + windowOffX >= minLeftMarginPx) {
        val w = vBarWidthPx.coerceAtMost(localBoardLeft - barGapPx).coerceAtLeast(12f)
        val x = (localBoardLeft - barGapPx - w).coerceAtLeast(2f)
        val y = localBoardTop
        val h = boardHeight

        drawRoundRect(
            color = MissionControlColors.SurfaceContainerHighest,
            topLeft = Offset(x, y),
            size = Size(w, h),
            cornerRadius = corner
        )
        val whiteH = h * whiteFraction
        val whiteTop = if (orientation == PlayerSide.WHITE) y + h - whiteH else y
        drawRoundRect(
            color = MissionControlColors.OnSurface,
            topLeft = Offset(x, whiteTop),
            size = Size(w, whiteH),
            cornerRadius = corner
        )
        drawRoundRect(
            color = MissionControlColors.OutlineVariant,
            topLeft = Offset(x, y),
            size = Size(w, h),
            cornerRadius = corner,
            style = Stroke(width = 1.dp.toPx())
        )
        val layout = textMeasurer.measure(
            text = label,
            style = TextStyle(
                color = if (whiteFraction >= 0.5f) {
                    MissionControlColors.InverseOnSurface
                } else {
                    MissionControlColors.OnSurface
                },
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        )
        val textY = if ((orientation == PlayerSide.WHITE) == (whiteFraction >= 0.5f)) {
            y + h - layout.size.height - 4f
        } else {
            y + 4f
        }
        drawText(layout, topLeft = Offset(x + (w - layout.size.width) * 0.5f, textY))
        return NormalizedOverlayBounds(
            left = ((x + windowOffX) / screenW).coerceIn(0f, 1f),
            top = ((y + windowOffY) / screenH).coerceIn(0f, 1f),
            right = ((x + w + windowOffX) / screenW).coerceIn(0f, 1f),
            bottom = ((y + h + windowOffY) / screenH).coerceIn(0f, 1f)
        )
    }

    // Edge-to-edge portrait board: place slim horizontal evaluation bar just below boardBottom.
    val belowY = localBoardTop + boardHeight + barGapPx
    if (belowY + hBarHeightPx + windowOffY > screenH - 8f) return null
    val x = localBoardLeft + 8f
    val w = (boardWidth - 16f).coerceAtLeast(48f)

    drawRoundRect(
        color = MissionControlColors.SurfaceContainerHighest.copy(alpha = 0.94f),
        topLeft = Offset(x, belowY),
        size = Size(w, hBarHeightPx),
        cornerRadius = corner
    )
    val whiteW = w * whiteFraction
    val whiteLeft = if (orientation == PlayerSide.WHITE) x else x + w - whiteW
    drawRoundRect(
        color = MissionControlColors.OnSurface,
        topLeft = Offset(whiteLeft, belowY),
        size = Size(whiteW, hBarHeightPx),
        cornerRadius = corner
    )
    drawRoundRect(
        color = MissionControlColors.OutlineVariant,
        topLeft = Offset(x, belowY),
        size = Size(w, hBarHeightPx),
        cornerRadius = corner,
        style = Stroke(width = 1.dp.toPx())
    )
    val layout = textMeasurer.measure(
        text = label,
        style = TextStyle(
            color = if (whiteFraction >= 0.5f) {
                MissionControlColors.InverseOnSurface
            } else {
                MissionControlColors.OnSurface
            },
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    )
    val textX = if (whiteFraction >= 0.5f) {
        if (orientation == PlayerSide.WHITE) x + 6f else x + w - layout.size.width - 6f
    } else {
        if (orientation == PlayerSide.WHITE) x + w - layout.size.width - 6f else x + 6f
    }
    drawText(
        layout,
        topLeft = Offset(textX, belowY + (hBarHeightPx - layout.size.height) * 0.5f)
    )
    return NormalizedOverlayBounds(
        left = ((x + windowOffX) / screenW).coerceIn(0f, 1f),
        top = ((belowY + windowOffY) / screenH).coerceIn(0f, 1f),
        right = ((x + w + windowOffX) / screenW).coerceIn(0f, 1f),
        bottom = ((belowY + hBarHeightPx + windowOffY) / screenH).coerceIn(0f, 1f)
    )
}

internal fun DrawScope.drawProjectedPromotionPieceBadge(
    uciMove: String,
    moverSide: PlayerSide,
    orientation: PlayerSide,
    squareSize: Float,
    scaleYRatio: Float,
    boardScreenLeft: Float,
    boardScreenTop: Float,
    screenW: Float,
    screenH: Float
): NormalizedOverlayBounds? {
    val promoChar = uciMove.getOrNull(4)?.lowercaseChar() ?: return null
    val to = BoardSnapshot.parseSquare(uciMove.substring(2, 4)) ?: return null
    val center = squareCenterOffset(to.first, to.second, orientation, squareSize)
    val badgeSide = (squareSize * 0.56f).coerceAtLeast(18f)
    val topLeft = Offset(center.x - badgeSide * 0.5f, center.y - badgeSide * 0.5f)
    val radius = CornerRadius(6.dp.toPx(), 6.dp.toPx())

    drawRoundRect(
        color = MissionControlColors.Primary,
        topLeft = topLeft,
        size = Size(badgeSide, badgeSide),
        cornerRadius = radius
    )
    drawRoundRect(
        color = MissionControlColors.OnPrimary,
        topLeft = topLeft,
        size = Size(badgeSide, badgeSide),
        cornerRadius = radius,
        style = Stroke(width = 1.5.dp.toPx())
    )

    val pieceFen = if (moverSide == PlayerSide.WHITE) promoChar.uppercaseChar() else promoChar
    val piece = ChessPiece.fromFenChar(pieceFen)
    if (piece != null) {
        ChessPieceRenderer.drawPiece(
            drawScope = this,
            piece = piece,
            topLeft = Offset(topLeft.x + badgeSide * 0.06f, topLeft.y + badgeSide * 0.06f),
            squareSize = badgeSide * 0.88f
        )
    }

    val absL = ((boardScreenLeft + topLeft.x) / screenW).coerceIn(0f, 1f)
    val absT = ((boardScreenTop + topLeft.y * scaleYRatio) / screenH).coerceIn(0f, 1f)
    val absR = ((boardScreenLeft + topLeft.x + badgeSide) / screenW).coerceIn(0f, 1f)
    val absB = ((boardScreenTop + (topLeft.y + badgeSide) * scaleYRatio) / screenH).coerceIn(0f, 1f)
    return NormalizedOverlayBounds(absL, absT, absR, absB)
}

internal fun buildProjectedSegmentMask(
    uci: String,
    boardScreenLeft: Float,
    boardScreenTop: Float,
    cellW: Float,
    cellH: Float,
    radiusPx: Float,
    orientation: PlayerSide,
    screenW: Float,
    screenH: Float,
    maxDim: Float
): NormalizedSegmentMask? {
    val from = BoardSnapshot.parseSquare(uci.substring(0, 2)) ?: return null
    val to = BoardSnapshot.parseSquare(uci.substring(2, 4)) ?: return null
    val vRow1 = if (orientation == PlayerSide.WHITE) from.first else 7 - from.first
    val vCol1 = if (orientation == PlayerSide.WHITE) from.second else 7 - from.second
    val vRow2 = if (orientation == PlayerSide.WHITE) to.first else 7 - to.first
    val vCol2 = if (orientation == PlayerSide.WHITE) to.second else 7 - to.second

    val x1 = boardScreenLeft + (vCol1 + 0.5f) * cellW
    val y1 = boardScreenTop + (vRow1 + 0.5f) * cellH
    val x2 = boardScreenLeft + (vCol2 + 0.5f) * cellW
    val y2 = boardScreenTop + (vRow2 + 0.5f) * cellH

    return NormalizedSegmentMask(
        x1 = (x1 / screenW).coerceIn(0f, 1f),
        y1 = (y1 / screenH).coerceIn(0f, 1f),
        x2 = (x2 / screenW).coerceIn(0f, 1f),
        y2 = (y2 / screenH).coerceIn(0f, 1f),
        radiusNorm = (radiusPx / maxDim).coerceIn(0.004f, 0.08f)
    )
}

private fun computeProjectedWhiteFraction(centipawns: Int?, mateIn: Int?): Float {
    if (mateIn != null) return if (mateIn > 0) 1f else if (mateIn < 0) 0f else 0.5f
    if (centipawns == null) return 0.5f
    val winChance = 2.0 / (1.0 + exp(-0.00368208 * centipawns.toDouble())) - 1.0
    return (0.5 + 0.5 * winChance).toFloat().coerceIn(0.04f, 0.96f)
}

private fun formatProjectedCompactScore(centipawns: Int?, mateIn: Int?): String {
    if (mateIn != null) return if (mateIn > 0) "M$mateIn" else "-M${abs(mateIn)}"
    if (centipawns == null) return "0.0"
    val pawns = centipawns / 100.0
    return if (abs(pawns) >= 10.0) {
        String.format(Locale.US, "%+.0f", pawns)
    } else {
        String.format(Locale.US, "%+.1f", pawns)
    }
}
