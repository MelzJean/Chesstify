package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.abs

/**
 * Determines whether White is at the bottom (rows 6-7) or Black is at the bottom (rows 6-7).
 *
 * Distinguishes confident opening/middlegame camp formations from sparse endgames where active
 * Kings march into the opponent's half (`whiteKingRow < blackKingRow`), preventing false 180°
 * side flips when resyncing endgames.
 */
class OrientationDetector {

    internal fun detectBottomSideFromLuminance(
        analyses: List<List<SquareAnalysis>>
    ): PlayerSide? {
        var topLumaSum = 0f
        var topCount = 0
        var bottomLumaSum = 0f
        var bottomCount = 0

        for (row in 0..1) {
            for (col in 0..7) {
                val cell = analyses[row][col]
                if (cell.occupied) {
                    topLumaSum += cell.meanFgLuma
                    topCount++
                }
            }
        }
        for (row in 6..7) {
            for (col in 0..7) {
                val cell = analyses[row][col]
                if (cell.occupied) {
                    bottomLumaSum += cell.meanFgLuma
                    bottomCount++
                }
            }
        }

        if (topCount >= MIN_RANK_BAND_PIECES && bottomCount >= MIN_RANK_BAND_PIECES) {
            val topMean = topLumaSum / topCount
            val bottomMean = bottomLumaSum / bottomCount
            if (abs(bottomMean - topMean) >= MIN_TOP_BOTTOM_LUMA_GAP) {
                return if (bottomMean > topMean) PlayerSide.WHITE else PlayerSide.BLACK
            }
        }

        return null
    }

    /**
     * Returns a confident bottom-player side when opening/middlegame rank camps are clear,
     * or `null` in sparse endgames where King/piece positions cannot reliably establish orientation.
     */
    fun detectConfidentBottomSide(screenGrid: List<List<ChessPiece?>>): PlayerSide? {
        var totalPieces = 0
        var topWhite = 0
        var topBlack = 0
        var bottomWhite = 0
        var bottomBlack = 0
        var whiteKingRow: Int? = null
        var blackKingRow: Int? = null
        var whiteWeightedRowSum = 0f
        var whiteWeightTotal = 0f
        var blackWeightedRowSum = 0f
        var blackWeightTotal = 0f

        for (row in 0..7) {
            for (col in 0..7) {
                val piece = screenGrid.getOrNull(row)?.getOrNull(col) ?: continue
                totalPieces++
                if (row <= 1) {
                    if (piece.side == PlayerSide.WHITE) topWhite++ else topBlack++
                } else if (row >= 6) {
                    if (piece.side == PlayerSide.WHITE) bottomWhite++ else bottomBlack++
                }

                // Weight pawns and back-rank pieces more than roaming endgame Kings.
                val weight = when (piece.kind) {
                    PieceKind.PAWN -> 2.0f
                    PieceKind.KING -> if (totalPieces >= MIN_CONFIDENT_CAMP_PIECES) 2.5f else 0.5f
                    else -> 1.0f
                }
                if (piece.side == PlayerSide.WHITE) {
                    if (piece.kind == PieceKind.KING) whiteKingRow = row
                    whiteWeightedRowSum += row * weight
                    whiteWeightTotal += weight
                } else {
                    if (piece.kind == PieceKind.KING) blackKingRow = row
                    blackWeightedRowSum += row * weight
                    blackWeightTotal += weight
                }
            }
        }

        // Strong home-camp signal (opening / middlegame): rows 0-1 vs rows 6-7 clearly belong to opposite sides.
        val whiteBottomCampScore = (bottomWhite - bottomBlack) + (topBlack - topWhite)
        if (totalPieces >= MIN_CONFIDENT_CAMP_PIECES && abs(whiteBottomCampScore) >= 4) {
            return if (whiteBottomCampScore > 0) PlayerSide.WHITE else PlayerSide.BLACK
        }

        // Populated board (>= 18 pieces) with Kings in opposite halves.
        if (totalPieces >= MIN_POPULATED_BOARD_PIECES &&
            whiteKingRow != null &&
            blackKingRow != null &&
            abs(whiteKingRow - blackKingRow) >= 3
        ) {
            return if (whiteKingRow > blackKingRow) PlayerSide.WHITE else PlayerSide.BLACK
        }

        if (totalPieces >= MIN_POPULATED_BOARD_PIECES && whiteWeightTotal > 0f && blackWeightTotal > 0f) {
            val whiteMeanRow = whiteWeightedRowSum / whiteWeightTotal
            val blackMeanRow = blackWeightedRowSum / blackWeightTotal
            if (abs(whiteMeanRow - blackMeanRow) >= 1.4f) {
                return if (whiteMeanRow > blackMeanRow) PlayerSide.WHITE else PlayerSide.BLACK
            }
        }

        // Sparse endgame (< 16 pieces): Kings roam freely across all ranks, so orientation is ambiguous.
        return null
    }

    /**
     * Reads the color of the pieces sitting on the player's (lower) side of the screen and uses
     * it as the user's side. Back ranks are weighted most heavily so a few invading opponent
     * pieces in the middle ranks cannot flip the orientation, especially when playing Black.
     * Returns `null` when the lower band has no clear color majority or both halves agree on the
     * same color (ambiguous endgame), letting the camp heuristics decide.
     */
    fun detectBottomSideFromLowerBoard(screenGrid: List<List<ChessPiece?>>): PlayerSide? {
        val bottom = bandColorScore(screenGrid, bottom = true)
        val top = bandColorScore(screenGrid, bottom = false)
        val bottomTotal = bottom.first + bottom.second
        if (bottomTotal < MIN_LOWER_BAND_WEIGHT) return null
        val bottomDominance = abs(bottom.first - bottom.second) / bottomTotal
        if (bottomDominance < MIN_LOWER_DOMINANCE) return null
        val lowerSide = if (bottom.first > bottom.second) PlayerSide.WHITE else PlayerSide.BLACK

        val topTotal = top.first + top.second
        if (topTotal >= MIN_LOWER_BAND_WEIGHT) {
            val topDominance = abs(top.first - top.second) / topTotal
            if (topDominance >= MIN_LOWER_DOMINANCE) {
                val upperSide = if (top.first > top.second) PlayerSide.WHITE else PlayerSide.BLACK
                // Both halves dominated by the same color is unreliable (e.g. sparse endgame).
                if (upperSide == lowerSide) return null
            }
        }
        return lowerSide
    }

    private fun bandColorScore(
        screenGrid: List<List<ChessPiece?>>,
        bottom: Boolean
    ): Pair<Float, Float> {
        var white = 0f
        var black = 0f
        for (bandIndex in 0..3) {
            val row = if (bottom) 7 - bandIndex else bandIndex
            val weight = LOWER_BAND_WEIGHTS[bandIndex]
            for (col in 0..7) {
                val piece = screenGrid.getOrNull(row)?.getOrNull(col) ?: continue
                if (piece.side == PlayerSide.WHITE) white += weight else black += weight
            }
        }
        return white to black
    }

    fun detectBottomSide(screenGrid: List<List<ChessPiece?>>): PlayerSide {
        detectBottomSideFromLowerBoard(screenGrid)?.let { return it }
        detectConfidentBottomSide(screenGrid)?.let { return it }
        detectBottomSideFromKings(screenGrid)?.let { return it }

        // Cold-start fallback when no prior session orientation exists yet: weight pawns heavily
        // (unpromoted pawns stay closer to their starting side on average than active endgame Kings).
        var whiteSum = 0f
        var whiteW = 0f
        var blackSum = 0f
        var blackW = 0f
        for (row in 0..7) {
            for (col in 0..7) {
                val piece = screenGrid.getOrNull(row)?.getOrNull(col) ?: continue
                val w = if (piece.kind == PieceKind.PAWN) 2.5f else 0.6f
                if (piece.side == PlayerSide.WHITE) {
                    whiteSum += row * w
                    whiteW += w
                } else {
                    blackSum += row * w
                    blackW += w
                }
            }
        }
        if (whiteW > 0f && blackW > 0f) {
            return if (whiteSum / whiteW >= blackSum / blackW) PlayerSide.WHITE else PlayerSide.BLACK
        }
        return PlayerSide.WHITE
    }

    /**
     * King-row heuristic: the king sitting on the lower screen rank (greater row index) is the
     * bottom side. Unambiguous whenever both kings are detected, even in sparse endgames.
     */
    private fun detectBottomSideFromKings(screenGrid: List<List<ChessPiece?>>): PlayerSide? {
        var bottomKingRow = -1
        var bottomKingSide: PlayerSide? = null
        for (row in 0..7) {
            for (col in 0..7) {
                val piece = screenGrid.getOrNull(row)?.getOrNull(col) ?: continue
                if (piece.kind != PieceKind.KING) continue
                if (row > bottomKingRow) {
                    bottomKingRow = row
                    bottomKingSide = piece.side
                }
            }
        }
        return bottomKingSide
    }

    fun toCanonicalBoard(
        screenGrid: List<List<ChessPiece?>>,
        bottomSide: PlayerSide
    ): List<List<ChessPiece?>> {
        if (bottomSide == PlayerSide.WHITE) return screenGrid
        return List(8) { rankIdx ->
            List(8) { fileIdx ->
                screenGrid[7 - rankIdx][7 - fileIdx]
            }
        }
    }

    fun toCanonicalHighlightMask(
        screenHighlights: List<List<Boolean>>,
        bottomSide: PlayerSide
    ): String {
        val sb = StringBuilder(64)
        for (rankIdx in 0..7) {
            for (fileIdx in 0..7) {
                val srcRow = if (bottomSide == PlayerSide.WHITE) rankIdx else 7 - rankIdx
                val srcCol = if (bottomSide == PlayerSide.WHITE) fileIdx else 7 - fileIdx
                sb.append(if (screenHighlights[srcRow][srcCol]) 'H' else '.')
            }
        }
        return sb.toString()
    }

    /**
     * Detects an unmistakable early-opening home camp (`>= 27` pieces on the board with strong
     * opposite-color rank camps on `0..1` vs `6..7`), such as starting a new game as Black after
     * White has already played `1. e4` or `1. d4`.
     */
    fun detectOpeningCampBottomSide(screenGrid: List<List<ChessPiece?>>): PlayerSide? {
        var totalPieces = 0
        var topWhite = 0
        var topBlack = 0
        var bottomWhite = 0
        var bottomBlack = 0
        for (row in 0..7) {
            for (col in 0..7) {
                val piece = screenGrid.getOrNull(row)?.getOrNull(col) ?: continue
                totalPieces++
                if (row <= 1) {
                    if (piece.side == PlayerSide.WHITE) topWhite++ else topBlack++
                } else if (row >= 6) {
                    if (piece.side == PlayerSide.WHITE) bottomWhite++ else bottomBlack++
                }
            }
        }
        if (totalPieces < MIN_OPENING_CAMP_PIECES) return null
        val whiteBottomCampScore = (bottomWhite - bottomBlack) + (topBlack - topWhite)
        if (abs(whiteBottomCampScore) < MIN_OPENING_CAMP_SCORE) return null
        return if (whiteBottomCampScore > 0) PlayerSide.WHITE else PlayerSide.BLACK
    }

    companion object {
        private const val MIN_TOP_BOTTOM_LUMA_GAP = 16f
        private const val MIN_RANK_BAND_PIECES = 4
        private const val MIN_CONFIDENT_CAMP_PIECES = 14
        private const val MIN_POPULATED_BOARD_PIECES = 18
        private const val MIN_OPENING_CAMP_PIECES = 27
        private const val MIN_OPENING_CAMP_SCORE = 16
        private val LOWER_BAND_WEIGHTS = floatArrayOf(3.0f, 2.5f, 1.0f, 0.4f)
        private const val MIN_LOWER_BAND_WEIGHT = 4f
        private const val MIN_LOWER_DOMINANCE = 0.62f
    }
}
