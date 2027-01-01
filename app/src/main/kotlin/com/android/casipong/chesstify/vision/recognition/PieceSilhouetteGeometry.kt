package com.android.casipong.chesstify.vision.recognition

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class SilhouetteGeometry(
    val pieceLeft: Int,
    val pieceTop: Int,
    val pieceRight: Int,
    val pieceBottom: Int,
    val topWidthRatio: Float,
    val top15WidthRatio: Float,
    val top25WidthRatio: Float,
    val top35WidthRatio: Float,
    val midWidthRatio: Float,
    val baseWidthRatio: Float,
    val crownShoulderWidthRatio: Float,
    val topCrownPeakCount: Int,
    val horizontalAsymmetry: Float
)

/**
 * Computes tightly cropped bounding boxes, normalized `24x24` binary foreground silhouette
 * vectors, and scale-invariant geometric descriptors independent of piece/square tint.
 */
internal object PieceSilhouetteGeometry {

    const val GRID_SIZE = 24
    const val DESCRIPTOR_LEN = GRID_SIZE * GRID_SIZE

    fun computeTightBounds(binaryFg: BooleanArray, w: Int, h: Int): IntArray {
        val rowCounts = IntArray(h)
        val colCounts = IntArray(w)
        var total = 0

        val xMinScan = 1.coerceAtMost(w - 1)
        val xMaxScan = (w - 1).coerceAtLeast(xMinScan + 1)
        val yMinScan = 1.coerceAtMost(h - 1)
        val yMaxScan = (h - 1).coerceAtLeast(yMinScan + 1)

        for (y in yMinScan until yMaxScan) {
            val rowOff = y * w
            for (x in xMinScan until xMaxScan) {
                if (binaryFg[rowOff + x]) {
                    rowCounts[y]++
                    colCounts[x]++
                    total++
                }
            }
        }

        val minRun = if (total >= 24) 2 else 1
        var top = yMinScan
        while (top < yMaxScan - 1 && rowCounts[top] < minRun) top++
        var bottom = yMaxScan - 1
        while (bottom > top && rowCounts[bottom] < minRun) bottom--

        var left = xMinScan
        while (left < xMaxScan - 1 && colCounts[left] < minRun) left++
        var right = xMaxScan - 1
        while (right > left && colCounts[right] < minRun) right--

        if (right - left < 3 || bottom - top < 3) {
            return intArrayOf(
                (w * 0.14f).roundToInt(),
                (h * 0.14f).roundToInt(),
                (w * 0.86f).roundToInt(),
                (h * 0.86f).roundToInt()
            )
        }
        return intArrayOf(left, top, right + 1, bottom + 1)
    }

    fun buildTightBinaryDescriptor24(
        binaryFg: BooleanArray,
        w: Int,
        h: Int
    ): Pair<FloatArray, SilhouetteGeometry> {
        val bounds = computeTightBounds(binaryFg, w, h)
        val left = bounds[0]
        val top = bounds[1]
        val right = bounds[2]
        val bottom = bounds[3]
        val boxW = (right - left).coerceAtLeast(1)
        val boxH = (bottom - top).coerceAtLeast(1)

        val raw24 = FloatArray(DESCRIPTOR_LEN)
        for (gr in 0 until GRID_SIZE) {
            val y0 = (top + gr * boxH / GRID_SIZE.toFloat()).toInt().coerceIn(0, h - 1)
            val y1 = (top + (gr + 1) * boxH / GRID_SIZE.toFloat()).toInt().coerceIn(y0 + 1, h)
            for (gc in 0 until GRID_SIZE) {
                val x0 = (left + gc * boxW / GRID_SIZE.toFloat()).toInt().coerceIn(0, w - 1)
                val x1 = (left + (gc + 1) * boxW / GRID_SIZE.toFloat()).toInt().coerceIn(x0 + 1, w)
                var hits = 0
                var total = 0
                for (y in y0 until y1) {
                    val rowOff = y * w
                    for (x in x0 until x1) {
                        if (binaryFg[rowOff + x]) hits++
                        total++
                    }
                }
                raw24[gr * GRID_SIZE + gc] = if (total > 0) hits.toFloat() / total else 0f
            }
        }

        val topWidth = meanSpanWidth(raw24, 0, 3)
        val top15Width = meanSpanWidth(raw24, 0, 2)
        val top25Width = meanSpanWidth(raw24, 0, 5)
        val top35Width = meanSpanWidth(raw24, 4, 8)
        val crownWidth = meanSpanWidth(raw24, 4, 9)
        val midWidth = meanSpanWidth(raw24, 11, 15)
        val baseWidth = meanSpanWidth(raw24, 19, 23).coerceAtLeast(1f)
        val gridWidth = GRID_SIZE.toFloat()
        val topCrownPeaks = countMaxRowPeaks(raw24, 0, 4)
        val fullAsym = computeHorizontalAsymmetry(raw24, 0, GRID_SIZE)
        val upperAsym = computeHorizontalAsymmetry(raw24, 0, 14)

        val geometry = SilhouetteGeometry(
            pieceLeft = left,
            pieceTop = top,
            pieceRight = right,
            pieceBottom = bottom,
            topWidthRatio = (topWidth / gridWidth).coerceIn(0f, 1f),
            top15WidthRatio = (top15Width / gridWidth).coerceIn(0f, 1f),
            top25WidthRatio = (top25Width / gridWidth).coerceIn(0f, 1f),
            top35WidthRatio = (top35Width / gridWidth).coerceIn(0f, 1f),
            midWidthRatio = (midWidth / gridWidth).coerceIn(0f, 1f),
            baseWidthRatio = (baseWidth / gridWidth).coerceIn(0f, 1f),
            crownShoulderWidthRatio = (crownWidth / baseWidth).coerceIn(0f, 1.5f),
            topCrownPeakCount = topCrownPeaks,
            horizontalAsymmetry = max(fullAsym, upperAsym * 0.85f)
        )
        return normalizeL2(raw24) to geometry
    }

    private fun countMaxRowPeaks(grid24: FloatArray, rStart: Int, rEndInclusive: Int): Int {
        var maxPeaks = 0
        for (r in rStart..rEndInclusive) {
            var peaks = 0
            var inRun = false
            for (c in 0 until GRID_SIZE) {
                val active = grid24[r * GRID_SIZE + c] >= 0.35f
                if (active && !inRun) {
                    peaks++
                    inRun = true
                } else if (!active) {
                    inRun = false
                }
            }
            if (peaks > maxPeaks) maxPeaks = peaks
        }
        return maxPeaks
    }

    private fun meanSpanWidth(grid24: FloatArray, rStart: Int, rEndInclusive: Int): Float {
        var spanSum = 0f
        var rows = 0
        for (r in rStart..rEndInclusive) {
            var minC = GRID_SIZE
            var maxC = -1
            for (c in 0 until GRID_SIZE) {
                if (grid24[r * GRID_SIZE + c] >= 0.35f) {
                    if (c < minC) minC = c
                    if (c > maxC) maxC = c
                }
            }
            if (maxC >= minC) {
                spanSum += (maxC - minC + 1)
                rows++
            }
        }
        return if (rows > 0) spanSum / rows else 0f
    }

    private fun computeHorizontalAsymmetry(grid24: FloatArray, rStart: Int, rEndExclusive: Int): Float {
        var mass = 0f
        var weightedX = 0f
        var mirrorDiff = 0f
        for (r in rStart until rEndExclusive) {
            for (c in 0 until GRID_SIZE) {
                val v = grid24[r * GRID_SIZE + c]
                mass += v
                weightedX += c * v
                if (c < GRID_SIZE / 2) {
                    mirrorDiff += abs(v - grid24[r * GRID_SIZE + (GRID_SIZE - 1 - c)])
                }
            }
        }
        if (mass <= 1e-4f) return 0f
        val comOffset = abs((weightedX / (mass * (GRID_SIZE - 1))) - 0.5f)
        val mirrorRatio = (mirrorDiff * 2f) / mass
        return max(comOffset * 1.4f, mirrorRatio * 0.45f)
    }

    fun normalizeL2(vec: FloatArray): FloatArray {
        var normSq = 0f
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq).coerceAtLeast(1e-5f)
        val out = FloatArray(vec.size)
        for (i in vec.indices) out[i] = vec[i] / norm
        return out
    }
}
