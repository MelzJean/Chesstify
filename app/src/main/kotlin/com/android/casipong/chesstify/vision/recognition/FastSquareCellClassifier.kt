package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class FastCellClassification(
    val side: PlayerSide?,
    val highlighted: Boolean,
    val confident: Boolean
)

/**
 * Full `1px`-resolution single-square (`EMPTY / WHITE / BLACK` + move highlight) classifier
 * used by [FastBoardOccupancyExtractor] on squares whose pixel patch changed since the last
 * verified board state.
 */
internal class FastSquareCellClassifier {

    private val cornerRs = IntArray(96)
    private val cornerGs = IntArray(96)
    private val cornerBs = IntArray(96)

    private val rowFg = BooleanArray(MAX_INNER_DIM)
    private val rowR = IntArray(MAX_INNER_DIM)
    private val rowG = IntArray(MAX_INNER_DIM)
    private val rowB = IntArray(MAX_INNER_DIM)
    private val rowLuma = IntArray(MAX_INNER_DIM)
    private val nonOutlineLumas = IntArray(MAX_INNER_DIM * MAX_INNER_DIM)

    fun sampleCornerBackground(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ): Triple<Int, Int, Int> {
        val innerW = right - left
        val innerH = bottom - top
        val cornerW = (innerW * CORNER_RATIO).roundToInt().coerceIn(2, (innerW / 4).coerceAtLeast(2))
        val cornerH = (innerH * CORNER_RATIO).roundToInt().coerceIn(2, (innerH / 4).coerceAtLeast(2))
        val stepX = max(1, cornerW / 3)
        val stepY = max(1, cornerH / 3)
        var n = 0

        fun sampleCorner(xStart: Int, xEnd: Int, yStart: Int, yEnd: Int) {
            var y = yStart
            while (y < yEnd && n < cornerRs.size) {
                val rowOff = y * frameWidth
                var x = xStart
                while (x < xEnd && n < cornerRs.size) {
                    val px = (rowOff + x) * 4
                    cornerRs[n] = rgbaBytes[px].toInt() and 0xFF
                    cornerGs[n] = rgbaBytes[px + 1].toInt() and 0xFF
                    cornerBs[n] = rgbaBytes[px + 2].toInt() and 0xFF
                    n++
                    x += stepX
                }
                y += stepY
            }
        }

        sampleCorner(left, left + cornerW, top, top + cornerH)
        sampleCorner((right - cornerW).coerceAtLeast(left), right, top, top + cornerH)
        sampleCorner(left, left + cornerW, (bottom - cornerH).coerceAtLeast(top), bottom)
        sampleCorner((right - cornerW).coerceAtLeast(left), right, (bottom - cornerH).coerceAtLeast(top), bottom)

        if (n == 0) return Triple(128, 128, 128)
        cornerRs.sort(0, n)
        cornerGs.sort(0, n)
        cornerBs.sort(0, n)
        val mid = n / 2
        return Triple(cornerRs[mid], cornerGs[mid], cornerBs[mid])
    }

    fun classifyCellFullRes(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        bgR: Int,
        bgG: Int,
        bgB: Int,
        isHighlighted: Boolean,
        projectedMask: FrameProjectedMask? = null,
        baseR: Int = bgR,
        baseG: Int = bgG,
        baseB: Int = bgB
    ): FastCellClassification {
        val innerW = right - left
        val innerH = bottom - top
        if (innerW < 8 || innerH < 8) {
            return FastCellClassification(side = null, highlighted = isHighlighted, confident = false)
        }

        val bgLuma = (77 * bgR + 150 * bgG + 29 * bgB) shr 8
        val bgChroma = SquarePixelSampling.pixelChroma(bgR, bgG, bgB)
        val bgGreenExcess = bgG - max(bgR, bgB)
        val baseRedExcess = baseR - max(baseG, baseB)
        val rgbThresholdSq = if (isHighlighted) HIGHLIGHT_RGB_DISTANCE_SQ else NORMAL_RGB_DISTANCE_SQ
        val allowDarkOutlineFg = bgLuma >= SquarePixelSampling.BRIGHT_BG_OUTLINE_GUARD_LUMA
        val allowLightHaloFg = bgLuma <= DARK_SQUARE_HALO_MAX_BG_LUMA

        val x0 = (left + innerW * BOX68_MIN_RATIO).roundToInt().coerceIn(left, right - 2)
        val x1 = (left + innerW * BOX68_MAX_RATIO).roundToInt().coerceIn(x0 + 2, min(right, x0 + MAX_INNER_DIM))
        val y0 = (top + innerH * BOX68_MIN_RATIO).roundToInt().coerceIn(top, bottom - 2)
        val y1 = (top + innerH * BOX68_MAX_RATIO).roundToInt().coerceIn(y0 + 2, min(bottom, y0 + MAX_INNER_DIM))

        var sampledTotal = 0
        var sharpEdgeCount = 0
        var occupiedPixels = 0
        var brightWhiteCount = 0
        var nonOutlineCount = 0
        var redGlowPixels = 0
        var maxDistSq = 0f
        var minPieceLuma = 255
        var maxPieceLuma = 0

        for (y in y0 until y1) {
            val rowOffset = y * frameWidth
            val nextRowOffset = if (y + 1 < bottom) (y + 1) * frameWidth else rowOffset
            var nx = 0
            var minFgCol = Int.MAX_VALUE
            var maxFgCol = -1
            var prevLuma = -1

            for (x in x0 until x1) {
                val px = (rowOffset + x) * 4
                val r = rgbaBytes[px].toInt() and 0xFF
                val g = rgbaBytes[px + 1].toInt() and 0xFF
                val b = rgbaBytes[px + 2].toInt() and 0xFF
                val luma = (77 * r + 150 * g + 29 * b) shr 8

                val isRedGlow = isRedCheckGlowTint(r, g, b, baseRedExcess)
                if (isRedGlow) redGlowPixels++
                val isOverlayTint = isRedGlow ||
                    isGreenIndicatorDot(r, g, b, bgGreenExcess) ||
                    (projectedMask != null && projectedMask.contains(x, y))
                val dr = r - bgR
                val dg = g - bgG
                val db = b - bgB
                val distSq = (dr * dr + dg * dg + db * db).toFloat()
                if (!isOverlayTint && distSq > maxDistSq) maxDistSq = distSq

                val pxChroma = SquarePixelSampling.pixelChroma(r, g, b)
                val chromaDrop = (bgChroma - pxChroma).toFloat()
                val passesChromaDrop = isHighlighted &&
                    chromaDrop >= HIGHLIGHT_CHROMA_DROP_MIN &&
                    ((luma >= SquarePixelSampling.OFF_WHITE_LUMA_THRESHOLD &&
                        pxChroma < SquarePixelSampling.OFF_WHITE_MAX_CHROMA) ||
                        (luma >= SquarePixelSampling.WHITE_FILL_LUMA_THRESHOLD && pxChroma < 34))
                val passesDarkOutline = allowDarkOutlineFg && luma <= SquarePixelSampling.DARK_OUTLINE_FG_LUMA
                val passesLightHalo = allowLightHaloFg && luma >= bgLuma + LIGHT_HALO_LUMA_DELTA
                val isFg = !isOverlayTint &&
                    (distSq >= rgbThresholdSq || passesChromaDrop || passesDarkOutline || passesLightHalo)

                rowFg[nx] = isFg
                rowR[nx] = r
                rowG[nx] = g
                rowB[nx] = b
                rowLuma[nx] = luma

                sampledTotal++
                if (isFg) {
                    if (nx < minFgCol) minFgCol = nx
                    if (nx > maxFgCol) maxFgCol = nx
                }

                if (!isOverlayTint || isRedGlow) {
                    val nextYpx = (nextRowOffset + x) * 4
                    val nextYLuma = (
                        77 * (rgbaBytes[nextYpx].toInt() and 0xFF) +
                            150 * (rgbaBytes[nextYpx + 1].toInt() and 0xFF) +
                            29 * (rgbaBytes[nextYpx + 2].toInt() and 0xFF)
                        ) shr 8
                    val dxEdge = if (prevLuma >= 0) abs(luma - prevLuma) else 0
                    val dyEdge = abs(luma - nextYLuma)
                    if (dxEdge >= SHARP_EDGE_DELTA || dyEdge >= SHARP_EDGE_DELTA) {
                        sharpEdgeCount++
                    }
                }
                prevLuma = luma
                nx++
            }

            val hasEnclosedSpan = (maxFgCol - minFgCol) >= MIN_ENCLOSED_SPAN_PX
            for (c in 0 until nx) {
                val isEnclosed = hasEnclosedSpan && c in (minFgCol + 1) until maxFgCol
                if (!rowFg[c] && !isEnclosed) continue
                if (projectedMask != null && projectedMask.contains(x0 + c, y)) continue
                val cr = rowR[c]
                val cg = rowG[c]
                val cb = rowB[c]
                if (isGreenIndicatorDot(cr, cg, cb, bgGreenExcess) ||
                    isRedCheckGlowTint(cr, cg, cb, baseRedExcess)
                ) {
                    continue
                }

                val luma = rowLuma[c]
                // Enclosed pixels matching the square background are the background leaking
                // through a dark piece outline, not piece fill.
                if (isEnclosed && abs(luma - bgLuma) <= SquarePixelSampling.ENCLOSED_BG_LUMA_TOLERANCE) continue
                occupiedPixels++
                if (luma < minPieceLuma) minPieceLuma = luma
                if (luma > maxPieceLuma) maxPieceLuma = luma
                if (luma >= SquarePixelSampling.WHITE_FILL_LUMA_THRESHOLD) brightWhiteCount++
                if (luma >= SquarePixelSampling.OUTLINE_MAX_LUMA && nonOutlineCount < nonOutlineLumas.size) {
                    nonOutlineLumas[nonOutlineCount++] = luma
                }
            }
        }

        val effectiveHighlight = isHighlighted || redGlowPixels >= MIN_RED_GLOW_PIXELS
        if (sampledTotal == 0) {
            return FastCellClassification(side = null, highlighted = effectiveHighlight, confident = false)
        }

        val occupiedRatio = occupiedPixels.toFloat() / sampledTotal
        val edgeRatio = sharpEdgeCount.toFloat() / sampledTotal
        val hasRealPieceContrast = maxDistSq >= MIN_PIECE_PEAK_DIST_SQ ||
            (maxPieceLuma - minPieceLuma) >= MIN_PIECE_LUMA_SPAN

        if (occupiedPixels < MIN_OCCUPIED_PIXELS ||
            occupiedRatio < MIN_OCCUPIED_RATIO ||
            edgeRatio < MIN_SHARP_EDGE_RATIO ||
            !hasRealPieceContrast
        ) {
            return FastCellClassification(
                side = null,
                highlighted = effectiveHighlight,
                confident = occupiedRatio < 0.05f
            )
        }

        val whiteRatio = brightWhiteCount.toFloat() / occupiedPixels
        val p80Luma = if (nonOutlineCount >= max(6, (occupiedPixels * 0.15f).roundToInt())) {
            nonOutlineLumas.sort(0, nonOutlineCount)
            nonOutlineLumas[((nonOutlineCount - 1) * 0.80f).roundToInt().coerceIn(0, nonOutlineCount - 1)]
        } else {
            0
        }
        val isWhite = whiteRatio >= SquarePixelSampling.WHITE_FILL_RATIO_THRESHOLD ||
            p80Luma >= SquarePixelSampling.WHITE_FILL_LUMA_THRESHOLD
        return FastCellClassification(
            side = if (isWhite) PlayerSide.WHITE else PlayerSide.BLACK,
            highlighted = effectiveHighlight,
            confident = true
        )
    }

    /**
     * Filters synthetic emerald/green legal-move dots only when their green channel spikes well
     * above both red/blue AND the square's own green excess, preserving green board themes
     * and brown/wooden piece sets.
     */
    private fun isGreenIndicatorDot(r: Int, g: Int, b: Int, bgGreenExcess: Int): Boolean {
        val greenExcess = g - max(r, b)
        return greenExcess > ABS_GREEN_DOT_EXCESS &&
            (greenExcess - max(0, bgGreenExcess)) > REL_GREEN_DOT_EXCESS
    }

    /**
     * Filters radial crimson/red king-in-check glow (Chess.com / Lichess check halo) relative to
     * the board's unhighlighted parity square baseline so checked kings do not flip color and
     * vacated check squares immediately read as empty, without stripping warm brown pieces.
     */
    private fun isRedCheckGlowTint(r: Int, g: Int, b: Int, baseRedExcess: Int): Boolean {
        if (r < MIN_RED_GLOW_CHANNEL) return false
        val redExcess = r - max(g, b)
        return redExcess > ABS_RED_GLOW_EXCESS &&
            (redExcess - max(0, baseRedExcess)) > REL_RED_GLOW_EXCESS
    }

    companion object {
        private const val CORNER_RATIO = 0.14f
        private const val BOX68_MIN_RATIO = 0.16f
        private const val BOX68_MAX_RATIO = 0.84f
        private const val MAX_INNER_DIM = 96

        private const val ABS_GREEN_DOT_EXCESS = 26
        private const val REL_GREEN_DOT_EXCESS = 24
        private const val MIN_RED_GLOW_CHANNEL = 135
        private const val ABS_RED_GLOW_EXCESS = 38
        private const val REL_RED_GLOW_EXCESS = 32
        private const val MIN_RED_GLOW_PIXELS = 8
        private const val HIGHLIGHT_RGB_DISTANCE_SQ = 22f * 22f
        private const val NORMAL_RGB_DISTANCE_SQ = 20f * 20f
        private const val HIGHLIGHT_CHROMA_DROP_MIN = 14f
        private const val DARK_SQUARE_HALO_MAX_BG_LUMA = 100
        private const val LIGHT_HALO_LUMA_DELTA = 30
        private const val SHARP_EDGE_DELTA = 16
        private const val MIN_ENCLOSED_SPAN_PX = 4
        private const val MIN_OCCUPIED_PIXELS = 9
        private const val MIN_OCCUPIED_RATIO = 0.082f
        private const val MIN_SHARP_EDGE_RATIO = 0.018f
        private const val MIN_PIECE_PEAK_DIST_SQ = 22f * 22f
        private const val MIN_PIECE_LUMA_SPAN = 22
    }
}
