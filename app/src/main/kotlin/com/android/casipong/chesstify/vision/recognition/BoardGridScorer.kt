package com.android.casipong.chesstify.vision.recognition

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure pixel-level edge profile, alternating 8-column checkerboard scoring, and
 * self-UI detection helpers for [BoardLocator].
 */
internal object BoardGridScorer {

    fun buildLumaPlane(rgbaBytes: ByteArray, width: Int, height: Int): IntArray {
        val total = width * height
        val luma = IntArray(total)
        var byteIdx = 0
        for (i in 0 until total) {
            val r = rgbaBytes[byteIdx].toInt() and 0xFF
            val g = rgbaBytes[byteIdx + 1].toInt() and 0xFF
            val b = rgbaBytes[byteIdx + 2].toInt() and 0xFF
            luma[i] = (77 * r + 150 * g + 29 * b) shr 8
            byteIdx += 4
        }
        return luma
    }

    /**
     * Heuristic guard checking whether the frame matches Chesstify's own deep-slate
     * `#020617` / `#0B1324` background in top and bottom margins.
     */
    fun looksLikeChesstifyBackground(rgbaBytes: ByteArray, width: Int, height: Int): Boolean {
        if (width < 64 || height < 200) return false
        val sampleRows = intArrayOf(
            (height * 0.04f).toInt(),
            (height * 0.08f).toInt(),
            (height * 0.48f).toInt(),
            (height * 0.94f).toInt()
        )
        var matched = 0
        var total = 0
        for (y in sampleRows) {
            var x = width / 8
            while (x < width) {
                val idx = (y * width + x) * 4
                val r = rgbaBytes[idx].toInt() and 0xFF
                val g = rgbaBytes[idx + 1].toInt() and 0xFF
                val b = rgbaBytes[idx + 2].toInt() and 0xFF
                // Chesstify dark obsidian/charcoal across header, cards, and footer
                // (#0B0F12 / #181C1F / #1C2023 as well as legacy #020617 / #0F172A).
                val isObsidianCockpit = r in 6..34 && g in 10..38 && b in 12..44 &&
                    b >= r && (b - r) <= 16
                val isLegacyDeepSlate = r <= 20 && g <= 30 && b in 18..52 && b >= r
                if (isObsidianCockpit || isLegacyDeepSlate) {
                    matched++
                }
                total++
                x += width / 4
            }
        }
        return total > 0 && matched >= (total * 0.85f).roundToInt()
    }

    fun computeColumnEdgeProfile(
        luma: IntArray,
        width: Int,
        height: Int,
        overlayMask: Rect?
    ): FloatArray {
        val profile = FloatArray(width)
        val yStart = (height * 0.06f).toInt().coerceAtLeast(1)
        val yEnd = (height * 0.94f).toInt().coerceAtMost(height - 1)
        val counts = IntArray(width)

        var y = yStart
        while (y < yEnd) {
            val rowOffset = y * width
            for (x in 1 until width - 1) {
                if (isMasked(x, y, overlayMask)) continue
                profile[x] += abs(luma[rowOffset + x + 1] - luma[rowOffset + x - 1])
                counts[x]++
            }
            y += 2
        }

        for (x in 1 until width - 1) {
            if (counts[x] > 0) profile[x] /= counts[x].toFloat()
        }
        return profile
    }

    fun computeRowEdgeProfile(
        luma: IntArray,
        width: Int,
        height: Int,
        overlayMask: Rect?
    ): FloatArray {
        val profile = FloatArray(height)
        for (y in 1 until height - 1) {
            val prevOffset = (y - 1) * width
            val nextOffset = (y + 1) * width
            var sum = 0
            var count = 0
            var x = 2
            while (x < width - 2) {
                if (!isMasked(x, y, overlayMask)) {
                    sum += abs(luma[nextOffset + x] - luma[prevOffset + x])
                    count++
                }
                x += 2
            }
            if (count > 0) profile[y] = sum.toFloat() / count
        }
        return profile
    }

    /**
     * Computes per-row 8-column alternating light/dark contrast across [left .. left + boardSize]
     * so [BoardLocator] can pinpoint the sharp top and bottom edges where a chessboard starts/ends.
     */
    fun computeRowAlternationSignal(
        luma: IntArray,
        width: Int,
        height: Int,
        left: Int,
        boardSize: Int,
        overlayMask: Rect?
    ): FloatArray {
        val signal = FloatArray(height)
        val cellW = boardSize / 8f
        if (cellW < 8f) return signal

        val colSamples = IntArray(8)
        for (y in 0 until height) {
            var validCols = 0
            for (c in 0..7) {
                val cx = (left + (c + 0.16f) * cellW).roundToInt().coerceIn(0, width - 1)
                val cx2 = (left + (c + 0.84f) * cellW).roundToInt().coerceIn(0, width - 1)
                val s1 = if (!isMasked(cx, y, overlayMask)) luma[y * width + cx] else -1
                val s2 = if (!isMasked(cx2, y, overlayMask)) luma[y * width + cx2] else -1
                val avg = when {
                    s1 >= 0 && s2 >= 0 -> (s1 + s2) / 2
                    s1 >= 0 -> s1
                    s2 >= 0 -> s2
                    else -> -1
                }
                colSamples[c] = avg
                if (avg >= 0) validCols++
            }
            if (validCols < 4) continue

            var stepSum = 0
            var stepCount = 0
            for (c in 0..6) {
                if (colSamples[c] >= 0 && colSamples[c + 1] >= 0) {
                    stepSum += abs(colSamples[c] - colSamples[c + 1])
                    stepCount++
                }
            }
            if (stepCount > 0) {
                signal[y] = stepSum.toFloat() / stepCount
            }
        }
        return signal
    }

    fun scoreBandEnvelope(
        rowSignal: FloatArray,
        rowEdges: FloatArray,
        top: Int,
        boardSize: Int,
        height: Int
    ): Float {
        val bottom = top + boardSize
        if (top < 0 || bottom > height) return 0f

        var insideSum = 0f
        var insideCount = 0
        var y = top + 4
        while (y < bottom - 4) {
            insideSum += rowSignal[y]
            insideCount++
            y += 4
        }
        val insideMean = if (insideCount > 0) insideSum / insideCount else 0f

        var outsideSum = 0f
        var outsideCount = 0
        val bandPad = (boardSize / 8).coerceIn(8, 28)
        for (oy in (top - bandPad).coerceAtLeast(0) until (top - 2).coerceAtLeast(0)) {
            outsideSum += rowSignal[oy]
            outsideCount++
        }
        for (oy in (bottom + 2).coerceAtMost(height) until (bottom + bandPad).coerceAtMost(height)) {
            outsideSum += rowSignal[oy]
            outsideCount++
        }
        val outsideMean = if (outsideCount > 0) outsideSum / outsideCount else 0f

        val topBorderEdge = rowEdges.getOrNull(top) ?: 0f
        val bottomBorderEdge = rowEdges.getOrNull((bottom - 1).coerceAtMost(height - 1)) ?: 0f
        val transitionContrast = (insideMean - outsideMean).coerceAtLeast(0f)
        val borderStrength = (topBorderEdge + bottomBorderEdge) * 0.5f

        return ((transitionContrast / 28f) * 0.65f + (borderStrength / 40f) * 0.35f).coerceIn(0f, 1f)
    }

    fun sampleGridLineEnergy(
        profile: FloatArray,
        start: Int,
        boardSize: Int,
        limit: Int
    ): Float {
        // 9-line comb (outer borders k=0,8 weighted gently + 7 internal boundaries k=1..7).
        var total = 0f
        var weightSum = 0f
        for (k in 0..8) {
            val pos = (start + k * boardSize / 8f).roundToInt().coerceIn(0, limit - 1)
            var localPeak = 0f
            for (d in -1..1) {
                val idx = pos + d
                if (idx in 0 until limit && profile[idx] > localPeak) {
                    localPeak = profile[idx]
                }
            }
            val weight = if (k == 0 || k == 8) 0.7f else 1.0f
            total += localPeak * weight
            weightSum += weight
        }
        return if (weightSum > 0f) total / weightSum else 0f
    }

    /**
     * Evaluates an 8x8 square band for consistent alternating light/dark corner parity
     * across all 8 columns and 8 rows.
     */
    fun scoreCheckerboard(
        luma: IntArray,
        width: Int,
        height: Int,
        rect: Rect,
        overlayMask: Rect?,
        minContrast: Int
    ): Float {
        val cellSize = rect.width() / 8f
        if (cellSize < 12f) return 0f

        val cellLuma = IntArray(64) { -1 }
        val evenLumas = ArrayList<Int>(32)
        val oddLumas = ArrayList<Int>(32)
        val cornerOffsets = floatArrayOf(0.14f, 0.86f)

        for (r in 0..7) {
            for (c in 0..7) {
                val cellLeft = rect.left + c * cellSize
                val cellTop = rect.top + r * cellSize
                var sum = 0
                var count = 0
                for (oy in cornerOffsets) {
                    for (ox in cornerOffsets) {
                        val sx = (cellLeft + ox * cellSize).roundToInt().coerceIn(0, width - 1)
                        val sy = (cellTop + oy * cellSize).roundToInt().coerceIn(0, height - 1)
                        if (!isMasked(sx, sy, overlayMask)) {
                            sum += luma[sy * width + sx]
                            count++
                        }
                    }
                }
                if (count > 0) {
                    val avg = sum / count
                    cellLuma[r * 8 + c] = avg
                    if ((r + c) % 2 == 0) evenLumas.add(avg) else oddLumas.add(avg)
                }
            }
        }

        if (evenLumas.size < 18 || oddLumas.size < 18) return 0f

        val evenMedian = evenLumas.sorted()[evenLumas.size / 2]
        val oddMedian = oddLumas.sorted()[oddLumas.size / 2]
        val contrast = abs(evenMedian - oddMedian)
        if (contrast < minContrast) return 0f

        val tolerance = maxOf(18, (contrast * 0.35f).roundToInt())
        val evenMatches = evenLumas.count { abs(it - evenMedian) <= tolerance }
        val oddMatches = oddLumas.count { abs(it - oddMedian) <= tolerance }
        val consistency = (evenMatches + oddMatches).toFloat() / (evenLumas.size + oddLumas.size)
        if (consistency < 0.62f) return 0f

        // Verify direct adjacent-column alternation across the 8 columns.
        var altPairs = 0
        var altCorrect = 0
        for (r in 0..7) {
            for (c in 0..6) {
                val a = cellLuma[r * 8 + c]
                val b = cellLuma[r * 8 + c + 1]
                if (a >= 0 && b >= 0) {
                    altPairs++
                    if (abs(a - b) >= minContrast * 0.6f) altCorrect++
                }
            }
        }
        val altRatio = if (altPairs > 0) altCorrect.toFloat() / altPairs else 0f
        if (altRatio < 0.56f) return 0f

        val contrastScore = ((contrast - 10f) / 65f).coerceIn(0f, 1f)
        return (consistency * 0.48f + altRatio * 0.32f + contrastScore * 0.20f).coerceIn(0f, 1f)
    }

    fun isMasked(x: Int, y: Int, mask: Rect?): Boolean = OverlayBoundsTracker.isMasked(x, y, mask)

    fun overlayOverlapRatio(candidate: Rect, mask: Rect?): Float =
        OverlayBoundsTracker.overlapRatio(candidate, mask)
}
