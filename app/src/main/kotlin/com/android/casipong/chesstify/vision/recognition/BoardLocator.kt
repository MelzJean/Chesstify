package com.android.casipong.chesstify.vision.recognition

import android.graphics.Bitmap
import android.graphics.Rect
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.vision.capture.FrameBufferUtils
import kotlin.math.abs
import kotlin.math.roundToInt

data class BoardLocationResult(
    val rect: Rect,
    val confidence: Float,
    val isManualRoi: Boolean = false,
    val isSessionLocked: Boolean = false
)

/**
 * Multi-scale, orientation-agnostic 9-line comb chessboard detector (`k = 0..8`).
 * Searches any square board from `25%` up to `100%` of `min(width, height)` (`>= 112px`),
 * supporting edge-to-edge portrait boards, padded puzzle/study boards, and landscape/tablet
 * layouts, locking after 2 consecutive frames at `confidence >= 0.80f`.
 */
class BoardLocator {

    @Volatile
    private var pendingAutoRect: Rect? = null

    @Volatile
    private var pendingConsecutiveHits: Int = 0

    @Volatile
    private var sessionLockedAutoRect: Rect? = null

    @Volatile
    private var lockedMissCount: Int = 0

    fun resetSessionLock() {
        pendingAutoRect = null
        pendingConsecutiveHits = 0
        sessionLockedAutoRect = null
        lockedMissCount = 0
    }

    fun detectBoardRect(bitmap: Bitmap, overlayMask: Rect? = null): BoardLocationResult? {
        if (bitmap.isRecycled || bitmap.width < MIN_BOARD_PX || bitmap.height < MIN_BOARD_PX) {
            return null
        }
        val rgba = FrameBufferUtils.bitmapToRgbaBytes(bitmap)
        return locate(
            rgbaBytes = rgba,
            width = bitmap.width,
            height = bitmap.height,
            overlayMask = overlayMask,
            lockedRoi = null
        )
    }

    fun locate(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        overlayMask: Rect? = null,
        lockedRoi: ManualBoardRoi? = null
    ): BoardLocationResult? {
        if (width < MIN_BOARD_PX || height < MIN_BOARD_PX) return null
        if (rgbaBytes.size < width * height * 4) return null

        if (lockedRoi != null && lockedRoi.isManual && lockedRoi.isValid()) {
            val manualRect = roiToFrameRect(lockedRoi, width, height)
            return BoardLocationResult(
                rect = manualRect,
                confidence = 1.0f,
                isManualRoi = true,
                isSessionLocked = true
            )
        }

        val luma = BoardGridScorer.buildLumaPlane(rgbaBytes, width, height)

        val currentSessionRect = sessionLockedAutoRect
        if (currentSessionRect != null &&
            currentSessionRect.right <= width &&
            currentSessionRect.bottom <= height
        ) {
            val checkerScore = BoardGridScorer.scoreCheckerboard(
                luma = luma,
                width = width,
                height = height,
                rect = currentSessionRect,
                overlayMask = overlayMask,
                minContrast = MIN_CHECKER_CONTRAST
            )
            if (checkerScore >= MIN_LOCKED_REUSE_SCORE) {
                lockedMissCount = 0
                return BoardLocationResult(
                    rect = currentSessionRect,
                    confidence = checkerScore.coerceAtLeast(AUTO_LOCK_CONFIDENCE),
                    isManualRoi = false,
                    isSessionLocked = true
                )
            }
            lockedMissCount++
            if (lockedMissCount < MAX_LOCKED_MISS_FRAMES) {
                return BoardLocationResult(
                    rect = currentSessionRect,
                    confidence = AUTO_LOCK_CONFIDENCE,
                    isManualRoi = false,
                    isSessionLocked = true
                )
            }
            resetSessionLock()
        }

        val colEdges = BoardGridScorer.computeColumnEdgeProfile(luma, width, height, overlayMask)
        val rowEdges = BoardGridScorer.computeRowEdgeProfile(luma, width, height, overlayMask)

        // Sweep 3 scale tiers across min(width, height) from 100% down to 25% (>= 112px)
        // so edge-to-edge, padded, mini puzzle, and landscape/tablet boards all lock cleanly.
        val maxSpan = minOf(width, height)
        val tier1Min = (maxSpan * TIER1_MIN_RATIO).roundToInt().coerceAtLeast(MIN_BOARD_PX)
        val tier2Min = (maxSpan * TIER2_MIN_RATIO).roundToInt().coerceAtLeast(MIN_BOARD_PX)
        val tier3Min = (maxSpan * TIER3_MIN_RATIO).roundToInt().coerceAtLeast(MIN_BOARD_PX)

        val candidates = ArrayList<BoardLocationResult>(3)
        evaluateSizeTier(luma, width, height, colEdges, rowEdges, overlayMask, tier1Min, maxSpan, step = 2)
            ?.let { candidates.add(it) }
        if (tier2Min < tier1Min) {
            evaluateSizeTier(luma, width, height, colEdges, rowEdges, overlayMask, tier2Min, tier1Min, step = 4)
                ?.let { candidates.add(it) }
        }
        if (tier3Min < tier2Min) {
            evaluateSizeTier(luma, width, height, colEdges, rowEdges, overlayMask, tier3Min, tier2Min, step = 4)
                ?.let { candidates.add(it) }
        }

        val bestCandidate = selectBestTierCandidate(candidates)
        return if (bestCandidate != null) {
            val refined = refineBoardRect(luma, width, height, colEdges, rowEdges, bestCandidate, overlayMask)
            recordAutoLockCandidate(refined)
        } else {
            pendingAutoRect = null
            pendingConsecutiveHits = 0
            null
        }
    }

    private fun evaluateSizeTier(
        luma: IntArray,
        width: Int,
        height: Int,
        colEdges: FloatArray,
        rowEdges: FloatArray,
        overlayMask: Rect?,
        minSize: Int,
        maxSize: Int,
        step: Int
    ): BoardLocationResult? {
        if (maxSize < minSize) return null
        val xCandidates = BoardCombSearch.findHorizontalCandidates(colEdges, width, minSize, maxSize, step)
        return evaluateCandidates(luma, width, height, xCandidates, rowEdges, overlayMask)
    }

    private fun selectBestTierCandidate(candidates: List<BoardLocationResult>): BoardLocationResult? {
        if (candidates.isEmpty()) return null
        // Prefer higher confidence; break close ties (< 0.05) toward the larger board to defeat sub-harmonics.
        var best = candidates[0]
        for (i in 1 until candidates.size) {
            val c = candidates[i]
            val significantlyBetter = c.confidence > best.confidence + 0.05f
            val closeTieAndLarger = abs(c.confidence - best.confidence) <= 0.05f && c.rect.width() > best.rect.width()
            if (significantlyBetter || closeTieAndLarger) {
                best = c
            }
        }
        return best
    }

    private fun recordAutoLockCandidate(candidate: BoardLocationResult): BoardLocationResult {
        if (candidate.confidence < AUTO_LOCK_CONFIDENCE) {
            pendingAutoRect = null
            pendingConsecutiveHits = 0
            return candidate.copy(isSessionLocked = false)
        }

        val prev = pendingAutoRect
        val tolerance = (candidate.rect.width() * 0.025f).roundToInt().coerceIn(4, 14)
        if (prev != null && rectsMatchWithinTolerance(prev, candidate.rect, tolerance)) {
            pendingConsecutiveHits++
        } else {
            pendingAutoRect = Rect(candidate.rect)
            pendingConsecutiveHits = 1
        }

        if (pendingConsecutiveHits >= REQUIRED_CONSECUTIVE_LOCK_FRAMES) {
            sessionLockedAutoRect = Rect(candidate.rect)
            return candidate.copy(isSessionLocked = true)
        }
        return candidate.copy(isSessionLocked = false)
    }

    private fun rectsMatchWithinTolerance(a: Rect, b: Rect, tolerancePx: Int): Boolean =
        abs(a.left - b.left) <= tolerancePx &&
            abs(a.top - b.top) <= tolerancePx &&
            abs(a.width() - b.width()) <= tolerancePx

    private fun evaluateCandidates(
        luma: IntArray,
        width: Int,
        height: Int,
        xCandidates: List<Triple<Int, Int, Float>>,
        rowEdges: FloatArray,
        overlayMask: Rect?
    ): BoardLocationResult? {
        var bestResult: BoardLocationResult? = null
        val maxSpan = minOf(width, height).toFloat().coerceAtLeast(1f)
        for ((left, boardSize, xCombEnergy) in xCandidates) {
            val rowAltSignal = BoardGridScorer.computeRowAlternationSignal(
                luma = luma,
                width = width,
                height = height,
                left = left,
                boardSize = boardSize,
                overlayMask = overlayMask
            )
            val topCandidates = BoardCombSearch.findVerticalGridCandidates(rowEdges, rowAltSignal, height, boardSize)
            for ((rawTop, _) in topCandidates) {
                val refinedTop = BoardCombSearch.refineOffset(rowEdges, height, rawTop, boardSize)
                val candidateRect = Rect(left, refinedTop, left + boardSize, refinedTop + boardSize)

                if (BoardGridScorer.overlayOverlapRatio(candidateRect, overlayMask) > MAX_OVERLAY_OVERLAP) {
                    continue
                }

                val checkerScore = BoardGridScorer.scoreCheckerboard(
                    luma = luma,
                    width = width,
                    height = height,
                    rect = candidateRect,
                    overlayMask = overlayMask,
                    minContrast = MIN_CHECKER_CONTRAST
                )
                if (checkerScore <= 0f) continue

                val yCombEnergy = BoardGridScorer.sampleGridLineEnergy(rowEdges, refinedTop, boardSize, height)
                val combScore = (((xCombEnergy + yCombEnergy) * 0.5f) / COMB_ENERGY_NORM).coerceIn(0f, 1f)
                val envelopeScore = BoardGridScorer.scoreBandEnvelope(
                    rowSignal = rowAltSignal,
                    rowEdges = rowEdges,
                    top = refinedTop,
                    boardSize = boardSize,
                    height = height
                )
                val scalePrior = (boardSize / maxSpan).coerceIn(0f, 1f)
                val confidence = (
                    checkerScore * 0.52f +
                        combScore * 0.24f +
                        envelopeScore * 0.21f +
                        scalePrior * 0.03f
                    ).coerceIn(0f, 1f)

                if (confidence >= MIN_CANDIDATE_CONFIDENCE &&
                    (bestResult == null || confidence > bestResult.confidence)
                ) {
                    bestResult = BoardLocationResult(rect = candidateRect, confidence = confidence)
                }
            }
        }
        return bestResult
    }

    private fun refineBoardRect(
        luma: IntArray,
        width: Int,
        height: Int,
        colEdges: FloatArray,
        rowEdges: FloatArray,
        initial: BoardLocationResult,
        overlayMask: Rect?
    ): BoardLocationResult {
        val base = initial.rect
        val bestLeft0 = BoardCombSearch.refineOffset(colEdges, width, base.left, base.width())
        val bestTop0 = BoardCombSearch.refineOffset(rowEdges, height, base.top, base.height())
        val maxSide0 = minOf(width - bestLeft0, height - bestTop0)
        var bestRect = Rect(
            bestLeft0,
            bestTop0,
            bestLeft0 + base.width().coerceAtMost(maxSide0),
            bestTop0 + base.width().coerceAtMost(maxSide0)
        )
        var bestScore = scoreInnerRefinement(luma, width, height, colEdges, rowEdges, bestRect, overlayMask)

        // Search inward insets (up to ~6% of board size) to exclude decorative outer borders
        // (such as PlayChess's reddish-brown frame) so k=0..8 grid lines sit on actual square edges.
        val maxInset = (base.width() * 0.06f).roundToInt().coerceIn(6, 28)
        var inset = 0
        while (inset <= maxInset) {
            val innerLeft = (bestLeft0 + inset).coerceIn(0, width - MIN_BOARD_PX)
            val innerTop = (bestTop0 + inset).coerceIn(0, height - MIN_BOARD_PX)
            val maxSquare = minOf(width - innerLeft, height - innerTop)
            val nominalSize = (base.width() - inset * 2).coerceIn(MIN_BOARD_PX, maxSquare)

            for (ds in -4..4 step 2) {
                val candSize = (nominalSize + ds).coerceIn(MIN_BOARD_PX, maxSquare)
                val candLeft = BoardCombSearch.refineOffset(colEdges, width, innerLeft, candSize)
                val candTop = BoardCombSearch.refineOffset(rowEdges, height, innerTop, candSize)
                val candRect = Rect(candLeft, candTop, candLeft + candSize, candTop + candSize)
                val score = scoreInnerRefinement(luma, width, height, colEdges, rowEdges, candRect, overlayMask)
                if (score > bestScore + 0.005f) {
                    bestScore = score
                    bestRect = candRect
                }
            }
            inset += 2
        }

        val refinedChecker = BoardGridScorer.scoreCheckerboard(
            luma = luma,
            width = width,
            height = height,
            rect = bestRect,
            overlayMask = overlayMask,
            minContrast = MIN_CHECKER_CONTRAST
        )
        return if (refinedChecker >= 0.50f) {
            initial.copy(rect = bestRect)
        } else {
            initial
        }
    }

    private fun scoreInnerRefinement(
        luma: IntArray,
        width: Int,
        height: Int,
        colEdges: FloatArray,
        rowEdges: FloatArray,
        rect: Rect,
        overlayMask: Rect?
    ): Float {
        val checker = BoardGridScorer.scoreCheckerboard(
            luma = luma,
            width = width,
            height = height,
            rect = rect,
            overlayMask = overlayMask,
            minContrast = MIN_CHECKER_CONTRAST
        )
        if (checker <= 0f) return 0f
        val comb = (BoardCombSearch.combPairEnergy(
            colEdges = colEdges,
            rowEdges = rowEdges,
            left = rect.left,
            top = rect.top,
            size = rect.width(),
            width = width,
            height = height
        ) * 0.5f / COMB_ENERGY_NORM).coerceIn(0f, 1f)
        return checker * 0.65f + comb * 0.35f
    }

    private fun roiToFrameRect(roi: ManualBoardRoi, width: Int, height: Int): Rect {
        val l = (roi.left * width).roundToInt().coerceIn(0, width - 8)
        val t = (roi.top * height).roundToInt().coerceIn(0, height - 8)
        val r = (roi.right * width).roundToInt().coerceIn(l + 8, width)
        val b = (roi.bottom * height).roundToInt().coerceIn(t + 8, height)
        val side = minOf(r - l, b - t)
        return Rect(l, t, l + side, t + side)
    }

    companion object {
        private const val MIN_BOARD_PX = 112
        private const val MIN_CHECKER_CONTRAST = 12
        private const val MIN_CANDIDATE_CONFIDENCE = 0.52f
        private const val AUTO_LOCK_CONFIDENCE = 0.72f
        private const val MIN_LOCKED_REUSE_SCORE = 0.52f
        private const val MAX_LOCKED_MISS_FRAMES = 15
        private const val REQUIRED_CONSECUTIVE_LOCK_FRAMES = 2
        private const val COMB_ENERGY_NORM = 20f
        private const val TIER1_MIN_RATIO = 0.85f
        private const val TIER2_MIN_RATIO = 0.55f
        private const val TIER3_MIN_RATIO = 0.25f
        private const val MAX_OVERLAY_OVERLAP = 0.45f
    }
}
