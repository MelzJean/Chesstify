package com.android.casipong.chesstify.vision.recognition

import android.graphics.Rect
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reconciles per-side king uniqueness and extracts adaptive 8x8 square highlight masks
 * for [YoloPostProcessor].
 */
internal object YoloKingReconciler {

    private const val MIN_MISSING_KING_PROMOTION_SCORE = 0.30f
    private const val PARITY_HIGHLIGHT_CHANNEL_DELTA = 18
    private const val PARITY_HIGHLIGHT_L1_DELTA = 36
    private const val MAX_UNMASKED_CELL_OVERLAP = 0.08f

    fun enforceSingleKingPerSide(
        grid: MutableList<MutableList<ChessPiece?>>,
        cellConfidence: Array<FloatArray>,
        whiteKingScores: Array<FloatArray>,
        blackKingScores: Array<FloatArray>,
        nonKingFallbacks: Array<Array<ChessPiece?>>
    ) {
        for (side in listOf(PlayerSide.WHITE, PlayerSide.BLACK)) {
            var bestKingRow = -1
            var bestKingCol = -1
            var bestKingScore = -1f
            var bestCandidateRow = -1
            var bestCandidateCol = -1
            var bestCandidateScore = -1f
            var kingCount = 0

            for (r in 0..7) {
                for (c in 0..7) {
                    val piece = grid[r][c] ?: continue
                    if (piece.side != side) continue
                    val kingScore = if (side == PlayerSide.WHITE) whiteKingScores[r][c] else blackKingScores[r][c]
                    if (kingScore > bestCandidateScore) {
                        bestCandidateScore = kingScore
                        bestCandidateRow = r
                        bestCandidateCol = c
                    }
                    if (piece.kind != PieceKind.KING) continue

                    kingCount++
                    val rankScore = kingScore * 0.6f + cellConfidence[r][c] * 0.4f
                    if (rankScore > bestKingScore) {
                        bestKingScore = rankScore
                        bestKingRow = r
                        bestKingCol = c
                    }
                }
            }

            if (kingCount == 0) {
                if (bestCandidateRow >= 0 && bestCandidateScore >= MIN_MISSING_KING_PROMOTION_SCORE) {
                    grid[bestCandidateRow][bestCandidateCol] = kingPiece(side)
                }
                continue
            }

            if (bestKingRow < 0) continue

            for (r in 0..7) {
                for (c in 0..7) {
                    val piece = grid[r][c] ?: continue
                    if (piece.side != side || piece.kind != PieceKind.KING) continue
                    if (r == bestKingRow && c == bestKingCol) continue
                    grid[r][c] = nonKingFallbacks[r][c]?.takeIf { it.side == side }
                }
            }
        }
    }

    /**
     * Extracts 8x8 move-highlight flags using adaptive light/dark square parity medians while
     * masking out Chesstify's own floating overlay bounds ([overlayMask]) so overlapped squares
     * never produce false move highlights.
     */
    fun extractAdaptiveHighlights(
        rgbaBytes: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        boardRect: Rect,
        overlayMask: Rect? = null
    ): List<List<Boolean>> {
        val cellW = boardRect.width() / 8f
        val cellH = boardRect.height() / 8f
        val bgRs = IntArray(64)
        val bgGs = IntArray(64)
        val bgBs = IntArray(64)
        val overlapped = BooleanArray(64)
        val evenR = IntArray(32)
        val evenG = IntArray(32)
        val evenB = IntArray(32)
        val oddR = IntArray(32)
        val oddG = IntArray(32)
        val oddB = IntArray(32)
        var evenN = 0
        var oddN = 0
        val offsets = floatArrayOf(0.10f, 0.90f)

        for (r in 0..7) {
            val cellTop = (boardRect.top + r * cellH).roundToInt().coerceIn(0, frameHeight - 1)
            val cellBottom = (boardRect.top + (r + 1) * cellH).roundToInt().coerceIn(cellTop + 1, frameHeight)
            for (c in 0..7) {
                val cellLeft = (boardRect.left + c * cellW).roundToInt().coerceIn(0, frameWidth - 1)
                val cellRight = (boardRect.left + (c + 1) * cellW).roundToInt().coerceIn(cellLeft + 1, frameWidth)
                val sq = r * 8 + c
                val isMasked = OverlayBoundsTracker.cellOverlapRatio(
                    cellLeft,
                    cellTop,
                    cellRight,
                    cellBottom,
                    overlayMask
                ) > MAX_UNMASKED_CELL_OVERLAP
                overlapped[sq] = isMasked

                var rSum = 0
                var gSum = 0
                var bSum = 0
                var samples = 0
                for (oy in offsets) {
                    for (ox in offsets) {
                        val sx = (boardRect.left + (c + ox) * cellW).roundToInt().coerceIn(0, frameWidth - 1)
                        val sy = (boardRect.top + (r + oy) * cellH).roundToInt().coerceIn(0, frameHeight - 1)
                        val idx = (sy * frameWidth + sx) * 4
                        if (idx + 2 < rgbaBytes.size) {
                            rSum += rgbaBytes[idx].toInt() and 0xFF
                            gSum += rgbaBytes[idx + 1].toInt() and 0xFF
                            bSum += rgbaBytes[idx + 2].toInt() and 0xFF
                            samples++
                        }
                    }
                }
                val mr = if (samples > 0) rSum / samples else 128
                val mg = if (samples > 0) gSum / samples else 128
                val mb = if (samples > 0) bSum / samples else 128
                bgRs[sq] = mr
                bgGs[sq] = mg
                bgBs[sq] = mb
                if (!isMasked) {
                    if ((r + c) and 1 == 0) {
                        evenR[evenN] = mr
                        evenG[evenN] = mg
                        evenB[evenN] = mb
                        evenN++
                    } else {
                        oddR[oddN] = mr
                        oddG[oddN] = mg
                        oddB[oddN] = mb
                        oddN++
                    }
                }
            }
        }

        val (baseEvenR, baseEvenG, baseEvenB) = medianRgb(evenR, evenG, evenB, evenN)
        val (baseOddR, baseOddG, baseOddB) = medianRgb(oddR, oddG, oddB, oddN)

        return List(8) { r ->
            List(8) { c ->
                val sq = r * 8 + c
                if (overlapped[sq]) {
                    false
                } else {
                    val isEven = (r + c) and 1 == 0
                    val br = if (isEven) baseEvenR else baseOddR
                    val bg = if (isEven) baseEvenG else baseOddG
                    val bb = if (isEven) baseEvenB else baseOddB
                    val dr = abs(bgRs[sq] - br)
                    val dg = abs(bgGs[sq] - bg)
                    val db = abs(bgBs[sq] - bb)
                    val maxDelta = max(dr, max(dg, db))
                    maxDelta >= PARITY_HIGHLIGHT_CHANNEL_DELTA ||
                        (dr + dg + db) >= PARITY_HIGHLIGHT_L1_DELTA
                }
            }
        }
    }

    private fun medianRgb(rs: IntArray, gs: IntArray, bs: IntArray, n: Int): Triple<Int, Int, Int> {
        if (n <= 0) return Triple(128, 128, 128)
        rs.sort(0, n)
        gs.sort(0, n)
        bs.sort(0, n)
        val mid = n / 2
        return Triple(rs[mid], gs[mid], bs[mid])
    }

    private fun kingPiece(side: PlayerSide): ChessPiece =
        if (side == PlayerSide.WHITE) ChessPiece.WHITE_KING else ChessPiece.BLACK_KING
}
