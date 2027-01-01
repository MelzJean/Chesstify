package com.android.casipong.chesstify.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke

internal class NormalizedPathBuilder(
    private val origin: Offset,
    private val size: Float
) {
    val path = Path()

    fun moveTo(nx: Float, ny: Float) {
        path.moveTo(origin.x + nx * size, origin.y + ny * size)
    }

    fun lineTo(nx: Float, ny: Float) {
        path.lineTo(origin.x + nx * size, origin.y + ny * size)
    }

    fun quadraticTo(cx: Float, cy: Float, x: Float, y: Float) {
        path.quadraticTo(
            origin.x + cx * size,
            origin.y + cy * size,
            origin.x + x * size,
            origin.y + y * size
        )
    }

    fun close() {
        path.close()
    }
}

internal inline fun pathInSquare(
    origin: Offset,
    size: Float,
    block: NormalizedPathBuilder.() -> Unit
): Path = NormalizedPathBuilder(origin, size).apply(block).path

internal fun DrawScope.drawFilledAndStroked(
    path: Path,
    fill: Color,
    stroke: Color,
    strokeWidth: Float
) {
    drawPath(path = path, color = fill, style = Fill)
    drawPath(
        path = path,
        color = stroke,
        style = Stroke(width = strokeWidth, join = StrokeJoin.Round, cap = StrokeCap.Round)
    )
}

internal fun DrawScope.drawHorizontalBand(
    o: Offset,
    s: Float,
    yNorm: Float,
    xStartNorm: Float,
    xEndNorm: Float,
    color: Color,
    strokeWidth: Float
) {
    drawLine(
        color = color,
        start = Offset(o.x + xStartNorm * s, o.y + yNorm * s),
        end = Offset(o.x + xEndNorm * s, o.y + yNorm * s),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
}

internal fun DrawScope.drawBishopPiece(
    o: Offset,
    s: Float,
    fill: Color,
    stroke: Color,
    detail: Color,
    sw: Float
) {
    val path = pathInSquare(o, s) {
        moveTo(0.23f, 0.86f)
        lineTo(0.77f, 0.86f)
        lineTo(0.73f, 0.76f)
        lineTo(0.62f, 0.70f)
        quadraticTo(0.68f, 0.46f, 0.55f, 0.26f)
        lineTo(0.50f, 0.20f)
        lineTo(0.45f, 0.26f)
        quadraticTo(0.32f, 0.46f, 0.38f, 0.70f)
        lineTo(0.27f, 0.76f)
        close()
    }
    drawFilledAndStroked(path, fill, stroke, sw)

    val finialCenter = Offset(o.x + 0.50f * s, o.y + 0.15f * s)
    drawCircle(color = fill, radius = 0.055f * s, center = finialCenter)
    drawCircle(color = stroke, radius = 0.055f * s, center = finialCenter, style = Stroke(sw))

    drawLine(
        color = detail,
        start = Offset(o.x + 0.44f * s, o.y + 0.41f * s),
        end = Offset(o.x + 0.56f * s, o.y + 0.53f * s),
        strokeWidth = sw * 0.9f,
        cap = StrokeCap.Round
    )
    drawHorizontalBand(o, s, 0.70f, 0.38f, 0.62f, detail, sw * 0.85f)
}

internal fun DrawScope.drawQueenPiece(
    o: Offset,
    s: Float,
    fill: Color,
    stroke: Color,
    detail: Color,
    sw: Float
) {
    val path = pathInSquare(o, s) {
        moveTo(0.23f, 0.86f)
        lineTo(0.77f, 0.86f)
        lineTo(0.73f, 0.75f)
        lineTo(0.67f, 0.68f)
        lineTo(0.81f, 0.29f)
        lineTo(0.63f, 0.47f)
        lineTo(0.65f, 0.22f)
        lineTo(0.53f, 0.45f)
        lineTo(0.50f, 0.19f)
        lineTo(0.47f, 0.45f)
        lineTo(0.35f, 0.22f)
        lineTo(0.37f, 0.47f)
        lineTo(0.19f, 0.29f)
        lineTo(0.33f, 0.68f)
        lineTo(0.27f, 0.75f)
        close()
    }
    drawFilledAndStroked(path, fill, stroke, sw)

    val tips = listOf(0.19f to 0.27f, 0.35f to 0.20f, 0.50f to 0.17f, 0.65f to 0.20f, 0.81f to 0.27f)
    for ((tx, ty) in tips) {
        val center = Offset(o.x + tx * s, o.y + ty * s)
        drawCircle(color = fill, radius = 0.036f * s, center = center)
        drawCircle(color = stroke, radius = 0.036f * s, center = center, style = Stroke(sw * 0.8f))
    }
    drawHorizontalBand(o, s, 0.68f, 0.33f, 0.67f, detail, sw * 0.85f)
}

internal fun DrawScope.drawKingPiece(
    o: Offset,
    s: Float,
    fill: Color,
    stroke: Color,
    detail: Color,
    sw: Float
) {
    drawLine(
        color = stroke,
        start = Offset(o.x + 0.50f * s, o.y + 0.11f * s),
        end = Offset(o.x + 0.50f * s, o.y + 0.29f * s),
        strokeWidth = sw * 1.4f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = stroke,
        start = Offset(o.x + 0.42f * s, o.y + 0.18f * s),
        end = Offset(o.x + 0.58f * s, o.y + 0.18f * s),
        strokeWidth = sw * 1.4f,
        cap = StrokeCap.Round
    )

    val path = pathInSquare(o, s) {
        moveTo(0.23f, 0.86f)
        lineTo(0.77f, 0.86f)
        lineTo(0.73f, 0.75f)
        lineTo(0.67f, 0.69f)
        quadraticTo(0.83f, 0.44f, 0.71f, 0.32f)
        quadraticTo(0.60f, 0.26f, 0.50f, 0.36f)
        quadraticTo(0.40f, 0.26f, 0.29f, 0.32f)
        quadraticTo(0.17f, 0.44f, 0.33f, 0.69f)
        lineTo(0.27f, 0.75f)
        close()
    }
    drawFilledAndStroked(path, fill, stroke, sw)
    drawLine(
        color = detail,
        start = Offset(o.x + 0.50f * s, o.y + 0.36f * s),
        end = Offset(o.x + 0.50f * s, o.y + 0.69f * s),
        strokeWidth = sw * 0.85f
    )
    drawHorizontalBand(o, s, 0.69f, 0.33f, 0.67f, detail, sw * 0.85f)
}
