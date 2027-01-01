package com.android.casipong.chesstify.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors

/**
 * Hardware-accelerated vector [Path] renderer for all 12 chess pieces.
 */
object ChessPieceRenderer {

    fun drawPiece(
        drawScope: DrawScope,
        piece: ChessPiece,
        topLeft: Offset,
        squareSize: Float,
        checkGlow: Float = 0f
    ) {
        val isWhite = piece.side == PlayerSide.WHITE
        val baseFill = if (isWhite) LiquidGlassColors.WhitePieceFill else LiquidGlassColors.BlackPieceFill
        val baseStroke = if (isWhite) LiquidGlassColors.WhitePieceStroke else LiquidGlassColors.BlackPieceStroke
        val glow = checkGlow.coerceIn(0f, 1f)
        val dangerFill = Color(0xFFE11D48)
        val dangerStroke = Color(0xFFFF6B81)
        val fillColor = if (glow > 0f) lerp(baseFill, dangerFill, 0.45f + 0.45f * glow) else baseFill
        val strokeColor = if (glow > 0f) lerp(baseStroke, dangerStroke, glow) else baseStroke
        val strokeWidth = (squareSize * 0.042f).coerceAtLeast(1.5f) + if (glow > 0f) squareSize * 0.03f * glow else 0f

        with(drawScope) {
            when (piece.kind) {
                PieceKind.PAWN -> drawPawn(topLeft, squareSize, fillColor, strokeColor, strokeWidth)
                PieceKind.ROOK -> drawRook(topLeft, squareSize, fillColor, strokeColor, strokeColor, strokeWidth)
                PieceKind.KNIGHT -> drawKnight(topLeft, squareSize, fillColor, strokeColor, strokeColor, strokeWidth)
                PieceKind.BISHOP -> drawBishopPiece(topLeft, squareSize, fillColor, strokeColor, strokeColor, strokeWidth)
                PieceKind.QUEEN -> drawQueenPiece(topLeft, squareSize, fillColor, strokeColor, strokeColor, strokeWidth)
                PieceKind.KING -> drawKingPiece(topLeft, squareSize, fillColor, strokeColor, strokeColor, strokeWidth)
            }
        }
    }

    private fun DrawScope.drawPawn(
        o: Offset,
        s: Float,
        fill: Color,
        stroke: Color,
        sw: Float
    ) {
        val body = pathInSquare(o, s) {
            moveTo(0.26f, 0.86f)
            lineTo(0.74f, 0.86f)
            lineTo(0.70f, 0.75f)
            lineTo(0.61f, 0.70f)
            quadraticTo(0.57f, 0.56f, 0.57f, 0.44f)
            lineTo(0.64f, 0.44f)
            lineTo(0.64f, 0.39f)
            lineTo(0.56f, 0.38f)
            lineTo(0.44f, 0.38f)
            lineTo(0.36f, 0.39f)
            lineTo(0.36f, 0.44f)
            lineTo(0.43f, 0.44f)
            quadraticTo(0.43f, 0.56f, 0.39f, 0.70f)
            lineTo(0.30f, 0.75f)
            close()
        }
        drawFilledAndStroked(body, fill, stroke, sw)

        val headCenter = Offset(o.x + 0.50f * s, o.y + 0.27f * s)
        val headRadius = 0.125f * s
        drawCircle(color = fill, radius = headRadius, center = headCenter)
        drawCircle(color = stroke, radius = headRadius, center = headCenter, style = Stroke(width = sw))
    }

    private fun DrawScope.drawRook(
        o: Offset,
        s: Float,
        fill: Color,
        stroke: Color,
        detail: Color,
        sw: Float
    ) {
        val path = pathInSquare(o, s) {
            moveTo(0.22f, 0.86f)
            lineTo(0.78f, 0.86f)
            lineTo(0.75f, 0.76f)
            lineTo(0.67f, 0.71f)
            lineTo(0.65f, 0.36f)
            lineTo(0.73f, 0.30f)
            lineTo(0.73f, 0.16f)
            lineTo(0.62f, 0.16f)
            lineTo(0.62f, 0.23f)
            lineTo(0.55f, 0.23f)
            lineTo(0.55f, 0.16f)
            lineTo(0.45f, 0.16f)
            lineTo(0.45f, 0.23f)
            lineTo(0.38f, 0.23f)
            lineTo(0.38f, 0.16f)
            lineTo(0.27f, 0.16f)
            lineTo(0.27f, 0.30f)
            lineTo(0.35f, 0.36f)
            lineTo(0.33f, 0.71f)
            lineTo(0.25f, 0.76f)
            close()
        }
        drawFilledAndStroked(path, fill, stroke, sw)
        drawHorizontalBand(o, s, 0.36f, 0.35f, 0.65f, detail, sw * 0.85f)
        drawHorizontalBand(o, s, 0.71f, 0.33f, 0.67f, detail, sw * 0.85f)
    }

    private fun DrawScope.drawKnight(
        o: Offset,
        s: Float,
        fill: Color,
        stroke: Color,
        detail: Color,
        sw: Float
    ) {
        val path = pathInSquare(o, s) {
            moveTo(0.22f, 0.86f)
            lineTo(0.78f, 0.86f)
            lineTo(0.74f, 0.75f)
            quadraticTo(0.74f, 0.44f, 0.62f, 0.26f)
            lineTo(0.56f, 0.14f)
            lineTo(0.49f, 0.22f)
            lineTo(0.43f, 0.15f)
            lineTo(0.40f, 0.24f)
            quadraticTo(0.26f, 0.33f, 0.21f, 0.47f)
            lineTo(0.28f, 0.54f)
            lineTo(0.42f, 0.46f)
            quadraticTo(0.48f, 0.56f, 0.36f, 0.73f)
            lineTo(0.25f, 0.77f)
            close()
        }
        drawFilledAndStroked(path, fill, stroke, sw)
        drawCircle(
            color = detail,
            radius = 0.028f * s,
            center = Offset(o.x + 0.37f * s, o.y + 0.34f * s)
        )
    }
}
