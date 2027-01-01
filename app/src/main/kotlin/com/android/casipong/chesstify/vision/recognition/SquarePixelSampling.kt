package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Low-level pixel, 4-corner background, Sobel edge, and Zapp Chess inner-64% piece-color
 * classification helpers used by [SquareDescriptorExtractor].
 */
internal object SquarePixelSampling {

    const val WHITE_FILL_LUMA_THRESHOLD = 185
    const val WHITE_FILL_RATIO_THRESHOLD = 0.18f
    const val OUTLINE_MAX_LUMA = 75
    const val ENCLOSED_BG_LUMA_TOLERANCE = 25
    const val DARK_OUTLINE_FG_LUMA = 95
    const val LIGHT_SQUARE_LUMA_THRESHOLD = 145
    const val BRIGHT_BG_OUTLINE_GUARD_LUMA = 135
    const val HIGHLIGHT_CHROMA_DROP_THRESHOLD = 18f
    const val OFF_WHITE_LUMA_THRESHOLD = 205
    const val OFF_WHITE_MAX_CHROMA = 25

    private const val GREEN_DOT_EXCESS = 22
    private const val RED_TINT_EXCESS = 30
    private const val YELLOW_RB_EXCESS = 25
    private const val YELLOW_GB_EXCESS = 22

    fun isOverlayIndicatorTint(r: Int, g: Int, b: Int): Boolean {
        val isGreenDot = (g - max(r, b)) > GREEN_DOT_EXCESS
        val isRedTint = (r - max(g, b)) > RED_TINT_EXCESS
        return isGreenDot || isRedTint
    }

    fun isWarmYellowOliveHighlight(r: Int, g: Int, b: Int): Boolean =
        r > b + YELLOW_RB_EXCESS && g > b + YELLOW_GB_EXCESS

    fun isBackgroundHighlight(bgR: Int, bgG: Int, bgB: Int): Boolean {
        val warmYellow = isWarmYellowOliveHighlight(bgR, bgG, bgB)
        val brightGreen = (bgG - max(bgR, bgB)) > GREEN_DOT_EXCESS
        val redCheckTint = (bgR - max(bgG, bgB)) > RED_TINT_EXCESS
        return warmYellow || brightGreen || redCheckTint
    }

    fun pixelChroma(r: Int, g: Int, b: Int): Int =
        max(r, max(g, b)) - minOf(r, g, b)

    /**
     * Determines piece color (`WHITE` vs `BLACK`) inside the inner 64% piece box by separating
     * interior fill pixels from thin dark outline pixels (`luma < 75`) and green/red status dots
     * (`G - max(R,B) > 22` or `R - max(G,B) > 30`).
     */
    fun classifyPieceColorInInner64(
        binaryFg: BooleanArray,
        lumaPlane: IntArray,
        rPlane: IntArray,
        gPlane: IntArray,
        bPlane: IntArray,
        w: Int,
        h: Int,
        bgLuma: Int
    ): Pair<PlayerSide, Float> {
        val xStart64 = (w * 0.18f).roundToInt().coerceIn(1, w - 2)
        val xEnd64 = (w * 0.82f).roundToInt().coerceIn(xStart64 + 1, w - 1)
        val yStart64 = (h * 0.18f).roundToInt().coerceIn(1, h - 2)
        val yEnd64 = (h * 0.82f).roundToInt().coerceIn(yStart64 + 1, h - 1)

        val includeEnclosedInterior = bgLuma >= LIGHT_SQUARE_LUMA_THRESHOLD
        val totalCapacity = (xEnd64 - xStart64) * (yEnd64 - yStart64)
        val nonOutlineLumas = IntArray(totalCapacity)
        var nonOutlineCount = 0
        var totalPiecePixels = 0
        var brightWhiteCount = 0
        var allLumaSum = 0L
        var fillLumaSum = 0L

        for (y in yStart64 until yEnd64) {
            val rowOff = y * w
            var minFgX = w
            var maxFgX = -1
            if (includeEnclosedInterior) {
                for (x in 0 until w) {
                    if (binaryFg[rowOff + x]) {
                        if (x < minFgX) minFgX = x
                        if (x > maxFgX) maxFgX = x
                    }
                }
            }
            val hasEnclosedSpan = includeEnclosedInterior && (maxFgX - minFgX >= 4)
            for (x in xStart64 until xEnd64) {
                val p = rowOff + x
                val isEnclosed = hasEnclosedSpan && x in (minFgX + 1) until maxFgX
                if (!binaryFg[p] && !isEnclosed) continue
                if (isOverlayIndicatorTint(rPlane[p], gPlane[p], bPlane[p])) continue

                val luma = lumaPlane[p]
                // Enclosed pixels that match the square background are the light square leaking
                // through a dark piece outline — they are not piece fill (this is what made black
                // pieces on light squares read as white).
                if (isEnclosed && abs(luma - bgLuma) <= ENCLOSED_BG_LUMA_TOLERANCE) continue
                totalPiecePixels++
                allLumaSum += luma
                if (luma >= WHITE_FILL_LUMA_THRESHOLD) brightWhiteCount++
                if (luma >= OUTLINE_MAX_LUMA) {
                    nonOutlineLumas[nonOutlineCount++] = luma
                    fillLumaSum += luma
                }
            }
        }

        if (totalPiecePixels == 0) return PlayerSide.BLACK to 0f

        val whiteRatio = brightWhiteCount.toFloat() / totalPiecePixels
        val p80Luma = if (nonOutlineCount >= max(6, (totalPiecePixels * 0.15f).roundToInt())) {
            nonOutlineLumas.sort(0, nonOutlineCount)
            nonOutlineLumas[((nonOutlineCount - 1) * 0.80f).roundToInt().coerceIn(0, nonOutlineCount - 1)]
        } else {
            0
        }

        val isWhite = whiteRatio >= WHITE_FILL_RATIO_THRESHOLD || p80Luma >= WHITE_FILL_LUMA_THRESHOLD
        val effectiveLuma = if (nonOutlineCount > 0) {
            fillLumaSum.toFloat() / nonOutlineCount
        } else {
            allLumaSum.toFloat() / totalPiecePixels
        }
        return (if (isWhite) PlayerSide.WHITE else PlayerSide.BLACK) to effectiveLuma
    }

    fun fillWhiteEnclosedInterior(
        binaryFg: BooleanArray,
        lumaPlane: IntArray,
        rPlane: IntArray,
        gPlane: IntArray,
        bPlane: IntArray,
        w: Int,
        bounds: IntArray
    ) {
        val left = bounds[0]
        val top = bounds[1]
        val right = bounds[2]
        val bottom = bounds[3]
        for (y in top until bottom) {
            val rowOff = y * w
            var minX = right
            var maxX = left - 1
            for (x in left until right) {
                if (binaryFg[rowOff + x]) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
            if (maxX - minX < 4) continue
            for (x in (minX + 1) until maxX) {
                val p = rowOff + x
                if (lumaPlane[p] >= WHITE_FILL_LUMA_THRESHOLD &&
                    !isOverlayIndicatorTint(rPlane[p], gPlane[p], bPlane[p])
                ) {
                    binaryFg[p] = true
                }
            }
        }
    }

    fun estimateOuterCornerBackground(
        rPlane: IntArray,
        gPlane: IntArray,
        bPlane: IntArray,
        w: Int,
        h: Int
    ): Triple<Int, Int, Int> {
        val cornerW = (w * 0.14f).roundToInt().coerceIn(2, (w / 4).coerceAtLeast(2))
        val cornerH = (h * 0.14f).roundToInt().coerceIn(2, (h / 4).coerceAtLeast(2))
        val capacity = cornerW * cornerH * 4 + 8
        val rs = IntArray(capacity)
        val gs = IntArray(capacity)
        val bs = IntArray(capacity)
        var n = 0

        fun samplePatch(x0: Int, x1: Int, y0: Int, y1: Int) {
            for (y in y0 until y1) {
                val rowOff = y * w
                for (x in x0 until x1) {
                    if (n >= capacity) return
                    val p = rowOff + x
                    rs[n] = rPlane[p]
                    gs[n] = gPlane[p]
                    bs[n] = bPlane[p]
                    n++
                }
            }
        }

        samplePatch(0, cornerW, 0, cornerH)
        samplePatch((w - cornerW).coerceAtLeast(0), w, 0, cornerH)
        samplePatch(0, cornerW, (h - cornerH).coerceAtLeast(0), h)
        samplePatch((w - cornerW).coerceAtLeast(0), w, (h - cornerH).coerceAtLeast(0), h)

        if (n == 0) return Triple(128, 128, 128)
        rs.sort(0, n)
        gs.sort(0, n)
        bs.sort(0, n)
        val mid = n / 2
        return Triple(rs[mid], gs[mid], bs[mid])
    }

    fun computeLocalGradient(
        luma: IntArray,
        r: IntArray,
        g: IntArray,
        b: IntArray,
        x: Int,
        y: Int,
        w: Int
    ): Float {
        val top = (y - 1) * w
        val mid = y * w
        val bot = (y + 1) * w

        val sobelX = (
            -luma[top + x - 1] + luma[top + x + 1] -
                2 * luma[mid + x - 1] + 2 * luma[mid + x + 1] -
                luma[bot + x - 1] + luma[bot + x + 1]
            ) * 0.25f
        val sobelY = (
            -luma[top + x - 1] - 2 * luma[top + x] - luma[top + x + 1] +
                luma[bot + x - 1] + 2 * luma[bot + x] + luma[bot + x + 1]
            ) * 0.25f
        val lumaMag = sqrt(sobelX * sobelX + sobelY * sobelY)

        val rgbHx = max(
            abs(r[mid + x + 1] - r[mid + x - 1]),
            max(abs(g[mid + x + 1] - g[mid + x - 1]), abs(b[mid + x + 1] - b[mid + x - 1]))
        )
        val rgbVy = max(
            abs(r[bot + x] - r[top + x]),
            max(abs(g[bot + x] - g[top + x]), abs(b[bot + x] - b[top + x]))
        )
        val rgbMag = max(rgbHx, rgbVy) * 0.85f
        return max(lumaMag, rgbMag)
    }
}
