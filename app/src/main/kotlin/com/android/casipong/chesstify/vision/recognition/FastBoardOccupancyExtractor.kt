package com.android.casipong.chesstify.vision.recognition

import android.graphics.Rect
import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Ultra-fast (`< 2.5ms`) 64-square `EMPTY / WHITE / BLACK` occupancy + adaptive highlight extractor.
 *
 * Masks out Chesstify's own floating overlay via [OverlayBoundsTracker], derives per-frame
 * light/dark square baseline colors from parity medians, compares an `8x8` inner-56% RGB patch per
 * square against the last verified `chesslib` board state, and delegates changed squares to
 * [FastSquareCellClassifier].
 */
internal data class FastOccupancyResult(
    val colorSignature: String,
    val highlightMask: String,
    val confidence: Float,
    val occupiedCount: Int,
    val changedSquaresMask: Long = 0L
)

internal class FastBoardOccupancyExtractor {

    private val cellClassifier = FastSquareCellClassifier()
    private val curPatchRgb = IntArray(PATCH_SAMPLES * 3)
    private val curPatchMasked = BooleanArray(PATCH_SAMPLES)

    private var hasReference = false
    var hasDirtyReferenceSquares: Boolean = false
        private set
    private var refBoardLeft = -1
    private var refBoardTop = -1
    private var refBoardRight = -1
    private var refBoardBottom = -1
    private val refPatchRgb = IntArray(64 * PATCH_SAMPLES * 3)
    private val refPatchMasked = BooleanArray(64 * PATCH_SAMPLES)
    private val refBgRgb = IntArray(64 * 3)
    private val refSquareMasked = BooleanArray(64)
    private val refScreenSides = arrayOfNulls<PlayerSide>(64)

    private val curBgRs = IntArray(64)
    private val curBgGs = IntArray(64)
    private val curBgBs = IntArray(64)
    private val curOverlapped = BooleanArray(64)
    private val evenR = IntArray(32)
    private val evenG = IntArray(32)
    private val evenB = IntArray(32)
    private val oddR = IntArray(32)
    private val oddG = IntArray(32)
    private val oddB = IntArray(32)

    private val screenSideGrid = Array(8) { arrayOfNulls<PlayerSide>(8) }
    private val screenHighlights = Array(8) { BooleanArray(8) }
    private val screenChangedFromRef = Array(8) { BooleanArray(8) }

    fun clearReference() {
        hasReference = false
        hasDirtyReferenceSquares = false
    }

    fun captureReference(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        boardRect: Rect,
        canonicalColorSignature: String,
        bottomOrientation: PlayerSide,
        overlayMask: Rect? = null,
        detectedColorSignature: String? = null
    ) {
        if (canonicalColorSignature.length != 64 ||
            frameWidth < 32 ||
            frameHeight < 32 ||
            rgbaBytes.size < frameWidth * frameHeight * 4
        ) {
            return
        }
        val clipped = clipBoardRect(boardRect, frameWidth, frameHeight) ?: return
        val projectedMask = OverlayBoundsTracker.getProjectedFrameMask(frameWidth, frameHeight)
        val cellW = clipped.width() / 8f
        val cellH = clipped.height() / 8f
        val hasDetectedSig = detectedColorSignature != null && detectedColorSignature.length == 64
        var anyDirty = false

        for (sRow in 0..7) {
            val (innerTop, innerBottom) = cellInnerBounds(clipped.top, cellH, sRow, frameHeight)
            for (sCol in 0..7) {
                val (innerLeft, innerRight) = cellInnerBounds(clipped.left, cellW, sCol, frameWidth)
                val sqIdx = sRow * 8 + sCol
                val cRow = if (bottomOrientation == PlayerSide.WHITE) sRow else 7 - sRow
                val cCol = if (bottomOrientation == PlayerSide.WHITE) sCol else 7 - sCol
                val cIdx = cRow * 8 + cCol

                val overlapped = OverlayBoundsTracker.cellOverlapRatio(
                    innerLeft, innerTop, innerRight, innerBottom, overlayMask
                ) > MAX_UNMASKED_CELL_OVERLAP
                // Never record mid-animation / glare-corrupted pixels from a fuzzy-matched square
                // as trusted reference pixels; keep it dirty until a clean 64/64 frame settles.
                val fuzzyMismatch = hasDetectedSig &&
                    detectedColorSignature!![cIdx] != canonicalColorSignature[cIdx]
                if (fuzzyMismatch && !overlapped) {
                    anyDirty = true
                }
                val masked = overlapped || fuzzyMismatch
                refSquareMasked[sqIdx] = masked

                if (!masked) {
                    val (bgR, bgG, bgB) = cellClassifier.sampleCornerBackground(
                        rgbaBytes, frameWidth, innerLeft, innerTop, innerRight, innerBottom
                    )
                    refBgRgb[sqIdx * 3] = bgR
                    refBgRgb[sqIdx * 3 + 1] = bgG
                    refBgRgb[sqIdx * 3 + 2] = bgB

                    samplePatch8x8(
                        rgbaBytes = rgbaBytes,
                        frameWidth = frameWidth,
                        left = innerLeft,
                        top = innerTop,
                        right = innerRight,
                        bottom = innerBottom,
                        projectedMask = projectedMask,
                        out = refPatchRgb,
                        outBaseOffset = sqIdx * PATCH_SAMPLES * 3,
                        outMasked = refPatchMasked,
                        outMaskOffset = sqIdx * PATCH_SAMPLES
                    )
                }

                refScreenSides[sqIdx] = when (canonicalColorSignature[cIdx]) {
                    'W' -> PlayerSide.WHITE
                    'B' -> PlayerSide.BLACK
                    else -> null
                }
            }
        }

        refBoardLeft = clipped.left
        refBoardTop = clipped.top
        refBoardRight = clipped.right
        refBoardBottom = clipped.bottom
        hasReference = true
        hasDirtyReferenceSquares = anyDirty
    }

    fun extract(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        boardRect: Rect,
        bottomOrientation: PlayerSide,
        overlayMask: Rect? = null
    ): FastOccupancyResult? {
        if (frameWidth < 32 || frameHeight < 32 || rgbaBytes.size < frameWidth * frameHeight * 4) {
            return null
        }
        val clipped = clipBoardRect(boardRect, frameWidth, frameHeight) ?: return null
        val projectedMask = OverlayBoundsTracker.getProjectedFrameMask(frameWidth, frameHeight)
        val canUseRef = hasReference &&
            abs(clipped.left - refBoardLeft) <= 4 &&
            abs(clipped.top - refBoardTop) <= 4 &&
            abs(clipped.right - refBoardRight) <= 4 &&
            abs(clipped.bottom - refBoardBottom) <= 4

        val cellW = clipped.width() / 8f
        val cellH = clipped.height() / 8f
        var evenN = 0
        var oddN = 0

        for (row in 0..7) {
            val (innerTop, innerBottom) = cellInnerBounds(clipped.top, cellH, row, frameHeight)
            for (col in 0..7) {
                val (innerLeft, innerRight) = cellInnerBounds(clipped.left, cellW, col, frameWidth)
                val sqIdx = row * 8 + col
                val masked = OverlayBoundsTracker.cellOverlapRatio(
                    innerLeft, innerTop, innerRight, innerBottom, overlayMask
                ) > MAX_UNMASKED_CELL_OVERLAP
                curOverlapped[sqIdx] = masked

                val (bgR, bgG, bgB) = cellClassifier.sampleCornerBackground(
                    rgbaBytes, frameWidth, innerLeft, innerTop, innerRight, innerBottom
                )
                curBgRs[sqIdx] = bgR
                curBgGs[sqIdx] = bgG
                curBgBs[sqIdx] = bgB
                if (!masked) {
                    if ((row + col) and 1 == 0) {
                        evenR[evenN] = bgR; evenG[evenN] = bgG; evenB[evenN] = bgB
                        evenN++
                    } else {
                        oddR[oddN] = bgR; oddG[oddN] = bgG; oddB[oddN] = bgB
                        oddN++
                    }
                }
            }
        }

        val (baseEvenR, baseEvenG, baseEvenB) = medianRgb(evenR, evenG, evenB, evenN)
        val (baseOddR, baseOddG, baseOddB) = medianRgb(oddR, oddG, oddB, oddN)

        var occupiedCount = 0
        var confidentSquares = 0

        for (row in 0..7) {
            val (innerTop, innerBottom) = cellInnerBounds(clipped.top, cellH, row, frameHeight)
            for (col in 0..7) {
                val (innerLeft, innerRight) = cellInnerBounds(clipped.left, cellW, col, frameWidth)
                val sqIdx = row * 8 + col
                val bgR = curBgRs[sqIdx]
                val bgG = curBgGs[sqIdx]
                val bgB = curBgBs[sqIdx]
                val isEven = (row + col) and 1 == 0
                val baseR = if (isEven) baseEvenR else baseOddR
                val baseG = if (isEven) baseEvenG else baseOddG
                val baseB = if (isEven) baseEvenB else baseOddB
                val maxChDiff = max(abs(bgR - baseR), max(abs(bgG - baseG), abs(bgB - baseB)))
                val sumChDiff = abs(bgR - baseR) + abs(bgG - baseG) + abs(bgB - baseB)
                val isHighlighted = !curOverlapped[sqIdx] &&
                    (maxChDiff >= PARITY_HIGHLIGHT_CHANNEL_DELTA || sumChDiff >= PARITY_HIGHLIGHT_L1_DELTA)

                var changedFromRef = false
                val classification = when {
                    curOverlapped[sqIdx] && canUseRef -> FastCellClassification(
                        side = refScreenSides[sqIdx],
                        highlighted = false,
                        confident = false
                    )
                    canUseRef && !refSquareMasked[sqIdx] && isSquareUnchangedFromReference(
                        rgbaBytes = rgbaBytes,
                        frameWidth = frameWidth,
                        left = innerLeft,
                        top = innerTop,
                        right = innerRight,
                        bottom = innerBottom,
                        curBgR = bgR,
                        curBgG = bgG,
                        curBgB = bgB,
                        sqIdx = sqIdx,
                        projectedMask = projectedMask
                    ) -> FastCellClassification(
                        side = refScreenSides[sqIdx],
                        highlighted = isHighlighted,
                        confident = true
                    )
                    else -> {
                        changedFromRef = canUseRef && !refSquareMasked[sqIdx]
                        cellClassifier.classifyCellFullRes(
                            rgbaBytes = rgbaBytes,
                            frameWidth = frameWidth,
                            left = innerLeft,
                            top = innerTop,
                            right = innerRight,
                            bottom = innerBottom,
                            bgR = bgR,
                            bgG = bgG,
                            bgB = bgB,
                            isHighlighted = isHighlighted,
                            projectedMask = projectedMask,
                            baseR = baseR,
                            baseG = baseG,
                            baseB = baseB
                        )
                    }
                }

                screenSideGrid[row][col] = classification.side
                screenHighlights[row][col] = classification.highlighted
                screenChangedFromRef[row][col] = changedFromRef
                if (classification.side != null) occupiedCount++
                if (classification.confident) confidentSquares++
            }
        }

        val sigBuilder = StringBuilder(64)
        val highlightBuilder = StringBuilder(64)
        var changedMask = 0L
        for (cRow in 0..7) {
            for (cCol in 0..7) {
                val srcRow = if (bottomOrientation == PlayerSide.WHITE) cRow else 7 - cRow
                val srcCol = if (bottomOrientation == PlayerSide.WHITE) cCol else 7 - cCol
                sigBuilder.append(
                    when (screenSideGrid[srcRow][srcCol]) {
                        PlayerSide.WHITE -> 'W'
                        PlayerSide.BLACK -> 'B'
                        null -> '.'
                    }
                )
                highlightBuilder.append(if (screenHighlights[srcRow][srcCol]) 'H' else '.')
                if (screenChangedFromRef[srcRow][srcCol]) {
                    changedMask = changedMask or (1L shl (cRow * 8 + cCol))
                }
            }
        }

        return FastOccupancyResult(
            colorSignature = sigBuilder.toString(),
            highlightMask = highlightBuilder.toString(),
            confidence = (confidentSquares / 64f).coerceIn(0f, 1f),
            occupiedCount = occupiedCount,
            changedSquaresMask = changedMask
        )
    }

    private fun medianRgb(rs: IntArray, gs: IntArray, bs: IntArray, n: Int): Triple<Int, Int, Int> {
        if (n <= 0) return Triple(128, 128, 128)
        rs.sort(0, n)
        gs.sort(0, n)
        bs.sort(0, n)
        val mid = n / 2
        return Triple(rs[mid], gs[mid], bs[mid])
    }

    private fun isSquareUnchangedFromReference(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        curBgR: Int,
        curBgG: Int,
        curBgB: Int,
        sqIdx: Int,
        projectedMask: FrameProjectedMask?
    ): Boolean {
        samplePatch8x8(
            rgbaBytes = rgbaBytes,
            frameWidth = frameWidth,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            projectedMask = projectedMask,
            out = curPatchRgb,
            outBaseOffset = 0,
            outMasked = curPatchMasked,
            outMaskOffset = 0
        )
        val refBase = sqIdx * PATCH_SAMPLES * 3
        val refMaskBase = sqIdx * PATCH_SAMPLES
        val refBgR = refBgRgb[sqIdx * 3]
        val refBgG = refBgRgb[sqIdx * 3 + 1]
        val refBgB = refBgRgb[sqIdx * 3 + 2]

        var effectiveSum = 0
        var changedCount = 0
        var activeSamples = 0

        for (i in 0 until PATCH_SAMPLES) {
            if (curPatchMasked[i] || refPatchMasked[refMaskBase + i]) continue
            val cOff = i * 3
            val rOff = refBase + cOff
            val curR = curPatchRgb[cOff]
            val curG = curPatchRgb[cOff + 1]
            val curB = curPatchRgb[cOff + 2]
            val rr = refPatchRgb[rOff]
            val rg = refPatchRgb[rOff + 1]
            val rb = refPatchRgb[rOff + 2]

            activeSamples++
            val rawDiff = max(abs(curR - rr), max(abs(curG - rg), abs(curB - rb)))
            val normDiff = max(
                abs((curR - curBgR) - (rr - refBgR)),
                max(abs((curG - curBgG) - (rg - refBgG)), abs((curB - curBgB) - (rb - refBgB)))
            )
            val effectiveDiff = minOf(rawDiff, normDiff)
            effectiveSum += effectiveDiff
            if (effectiveDiff >= REF_SAMPLE_DIFF_TRIGGER) changedCount++
        }

        if (activeSamples < 16) return false
        return changedCount <= 3 && (effectiveSum.toFloat() / activeSamples) < 7.5f
    }

    private fun samplePatch8x8(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        projectedMask: FrameProjectedMask?,
        out: IntArray,
        outBaseOffset: Int,
        outMasked: BooleanArray,
        outMaskOffset: Int
    ) {
        val w = right - left
        val h = bottom - top
        val x0 = left + w * PATCH_MIN_RATIO
        val y0 = top + h * PATCH_MIN_RATIO
        val pw = (w * (PATCH_MAX_RATIO - PATCH_MIN_RATIO)).coerceAtLeast(1f)
        val ph = (h * (PATCH_MAX_RATIO - PATCH_MIN_RATIO)).coerceAtLeast(1f)

        var idx = outBaseOffset
        var mIdx = outMaskOffset
        for (py in 0 until PATCH_GRID) {
            val sy = (y0 + (py + 0.5f) * ph / PATCH_GRID).toInt().coerceIn(top, bottom - 1)
            val rowOff = sy * frameWidth
            for (px in 0 until PATCH_GRID) {
                val sx = (x0 + (px + 0.5f) * pw / PATCH_GRID).toInt().coerceIn(left, right - 1)
                outMasked[mIdx++] = projectedMask != null && projectedMask.contains(sx, sy)
                val byteIdx = (rowOff + sx) * 4
                out[idx++] = rgbaBytes[byteIdx].toInt() and 0xFF
                out[idx++] = rgbaBytes[byteIdx + 1].toInt() and 0xFF
                out[idx++] = rgbaBytes[byteIdx + 2].toInt() and 0xFF
            }
        }
    }

    private fun clipBoardRect(boardRect: Rect, frameWidth: Int, frameHeight: Int): Rect? {
        val l = boardRect.left.coerceIn(0, frameWidth - 16)
        val t = boardRect.top.coerceIn(0, frameHeight - 16)
        val r = boardRect.right.coerceIn(l + 16, frameWidth)
        val b = boardRect.bottom.coerceIn(t + 16, frameHeight)
        return if (r - l >= 32 && b - t >= 32) Rect(l, t, r, b) else null
    }

    private fun cellInnerBounds(origin: Int, cellSize: Float, index: Int, maxLimit: Int): Pair<Int, Int> {
        val cStart = (origin + index * cellSize).roundToInt().coerceIn(0, maxLimit - 2)
        val cEnd = (origin + (index + 1) * cellSize).roundToInt().coerceIn(cStart + 2, maxLimit)
        val margin = ((cEnd - cStart) * INNER_MARGIN_RATIO).roundToInt()
        val innerStart = (cStart + margin).coerceIn(cStart, cEnd - 2)
        val innerEnd = (cEnd - margin).coerceIn(innerStart + 2, cEnd)
        return innerStart to innerEnd
    }

    companion object {
        private const val INNER_MARGIN_RATIO = 0.04f
        private const val PATCH_MIN_RATIO = 0.22f
        private const val PATCH_MAX_RATIO = 0.78f
        private const val PATCH_GRID = 8
        private const val PATCH_SAMPLES = PATCH_GRID * PATCH_GRID
        private const val REF_SAMPLE_DIFF_TRIGGER = 18
        private const val MAX_UNMASKED_CELL_OVERLAP = 0.08f
        private const val PARITY_HIGHLIGHT_CHANNEL_DELTA = 18
        private const val PARITY_HIGHLIGHT_L1_DELTA = 36
    }
}
