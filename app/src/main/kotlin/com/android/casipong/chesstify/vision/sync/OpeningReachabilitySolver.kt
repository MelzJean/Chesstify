package com.android.casipong.chesstify.vision.sync

import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PlayerSide
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square

/**
 * Bounded opening solver from the standard starting position:
 * 1) A precomputed 0..3 ply 64-bit pure-occupancy bitmask cache (`1` = occupied, `0` = empty,
 *    ignoring color and piece type so gray themes, green dots, and highlights cannot mislead it),
 *    checked in both White-bottom and Black-bottom orientations with optional 1-bit mid-drag tolerance.
 * 2) A bounded 1..4 ply `EMPTY/WHITE/BLACK` bitmask search for 4-ply openings.
 */
internal object OpeningReachabilitySolver {

    data class OpeningMatch(
        val fen: String,
        val resolvedBottomSide: PlayerSide,
        val ply: Int,
        val hammingDistance: Int
    )

    private data class BoardStateKey(
        val whiteMask: Long,
        val blackMask: Long,
        val sideToMove: Side
    )

    private data class OpeningCandidate(
        val occupancyMask: Long,
        val whiteMask: Long,
        val blackMask: Long,
        val fen: String,
        val ply: Int
    )

    private const val MAX_PRECOMPUTED_OCCUPANCY_PLIES = 3

    private val canonicalSquares: Array<Square> = Array(64) { idx ->
        val row = idx / 8
        val col = idx % 8
        Square.fromValue(BoardSnapshot.squareName(row, col).uppercase())
    }

    private val precomputedByPly: List<List<OpeningCandidate>> by lazy { buildPrecomputedCache() }

    /**
     * Warms the 0..3 ply occupancy cache off the capture thread so the first mid-game sync
     * does not pay the full DFS cost while a frame is waiting to be processed.
     */
    fun warmUp() {
        precomputedByPly.size
    }

    fun buildOccupancyMask(boardMatrix: List<List<ChessPiece?>>): Long {
        var mask = 0L
        for (row in 0..7) {
            for (col in 0..7) {
                if (boardMatrix[row][col] != null) {
                    mask = mask or (1L shl (row * 8 + col))
                }
            }
        }
        return mask
    }

    fun buildColorMasks(boardMatrix: List<List<ChessPiece?>>): Pair<Long, Long> {
        var whiteMask = 0L
        var blackMask = 0L
        for (row in 0..7) {
            for (col in 0..7) {
                val side = boardMatrix[row][col]?.side ?: continue
                val bit = 1L shl (row * 8 + col)
                if (side == PlayerSide.WHITE) whiteMask = whiteMask or bit else blackMask = blackMask or bit
            }
        }
        return whiteMask to blackMask
    }

    fun findUniqueOpeningMatch(
        boardMatrix: List<List<ChessPiece?>>,
        preferredBottomSide: PlayerSide,
        allowOrientationFlip: Boolean = true
    ): OpeningMatch? {
        val occupancyMask = buildOccupancyMask(boardMatrix)
        val (whiteMask, blackMask) = buildColorMasks(boardMatrix)
        val flippedOccupancy = java.lang.Long.reverse(occupancyMask)
        val flippedWhite = java.lang.Long.reverse(whiteMask)
        val flippedBlack = java.lang.Long.reverse(blackMask)

        // Pass 1: exact 0-bit pure-occupancy match at shallowest ply (0 -> 1 -> 2 -> 3).
        for (ply in 0..MAX_PRECOMPUTED_OCCUPANCY_PLIES) {
            val candidates = precomputedByPly[ply]
            val directMatches = candidates.filter { it.occupancyMask == occupancyMask }
            val flippedMatches = if (allowOrientationFlip) {
                candidates.filter { it.occupancyMask == flippedOccupancy }
            } else {
                emptyList()
            }
            if (directMatches.isEmpty() && flippedMatches.isEmpty()) continue

            return resolveOrientationMatch(
                directUnique = directMatches.singleOrNull(),
                flippedUnique = flippedMatches.singleOrNull(),
                detectedWhite = whiteMask,
                detectedBlack = blackMask,
                flippedWhite = flippedWhite,
                flippedBlack = flippedBlack,
                preferredBottomSide = preferredBottomSide,
                hammingDistance = 0
            )
        }

        // Pass 2: 1-bit tolerance across all 0..3 plies if a single piece is mid-drag/occluded.
        val allCandidates = precomputedByPly.flatten()
        val directNear = allCandidates.filter { java.lang.Long.bitCount(it.occupancyMask xor occupancyMask) == 1 }
        val flippedNear = if (allowOrientationFlip) {
            allCandidates.filter { java.lang.Long.bitCount(it.occupancyMask xor flippedOccupancy) == 1 }
        } else {
            emptyList()
        }
        if (directNear.isEmpty() && flippedNear.isEmpty()) return null

        return resolveOrientationMatch(
            directUnique = directNear.singleOrNull(),
            flippedUnique = flippedNear.singleOrNull(),
            detectedWhite = whiteMask,
            detectedBlack = blackMask,
            flippedWhite = flippedWhite,
            flippedBlack = flippedBlack,
            preferredBottomSide = preferredBottomSide,
            hammingDistance = 1
        )
    }

    private fun resolveOrientationMatch(
        directUnique: OpeningCandidate?,
        flippedUnique: OpeningCandidate?,
        detectedWhite: Long,
        detectedBlack: Long,
        flippedWhite: Long,
        flippedBlack: Long,
        preferredBottomSide: PlayerSide,
        hammingDistance: Int
    ): OpeningMatch? {
        if (directUnique == null && flippedUnique == null) return null
        if (directUnique != null && flippedUnique == null) {
            return OpeningMatch(directUnique.fen, preferredBottomSide, directUnique.ply, hammingDistance)
        }
        if (flippedUnique != null && directUnique == null) {
            return OpeningMatch(flippedUnique.fen, preferredBottomSide.opposite(), flippedUnique.ply, hammingDistance)
        }
        val direct = directUnique!!
        val flipped = flippedUnique!!
        val directScore = colorAgreement(direct, detectedWhite, detectedBlack)
        val flippedScore = colorAgreement(flipped, flippedWhite, flippedBlack)
        return if (flippedScore > directScore + 2) {
            OpeningMatch(flipped.fen, preferredBottomSide.opposite(), flipped.ply, hammingDistance)
        } else {
            OpeningMatch(direct.fen, preferredBottomSide, direct.ply, hammingDistance)
        }
    }

    private fun colorAgreement(
        candidate: OpeningCandidate,
        detectedWhite: Long,
        detectedBlack: Long
    ): Int = java.lang.Long.bitCount(candidate.whiteMask and detectedWhite) +
        java.lang.Long.bitCount(candidate.blackMask and detectedBlack)

    private fun buildPrecomputedCache(): List<List<OpeningCandidate>> {
        val byPly = List(MAX_PRECOMPUTED_OCCUPANCY_PLIES + 1) { ArrayList<OpeningCandidate>() }
        val visitedAtPly = List(MAX_PRECOMPUTED_OCCUPANCY_PLIES + 1) { HashSet<BoardStateKey>(256) }
        val board = Board()
        val (startW, startB) = computeMasks(board)
        val startKey = BoardStateKey(startW, startB, board.sideToMove)
        visitedAtPly[0].add(startKey)
        byPly[0].add(OpeningCandidate(startW or startB, startW, startB, board.fen, 0))

        fun dfs(depth: Int, targetDepth: Int) {
            val moves = board.legalMoves()
            for (move in moves) {
                board.doMove(move)
                val (wMask, bMask) = computeMasks(board)
                val key = BoardStateKey(wMask, bMask, board.sideToMove)
                val nextDepth = depth + 1
                if (visitedAtPly[nextDepth].add(key)) {
                    if (nextDepth == targetDepth) {
                        byPly[targetDepth].add(
                            OpeningCandidate(wMask or bMask, wMask, bMask, board.fen, targetDepth)
                        )
                    } else {
                        dfs(nextDepth, targetDepth)
                    }
                }
                board.undoMove()
            }
        }

        for (targetPly in 1..MAX_PRECOMPUTED_OCCUPANCY_PLIES) {
            dfs(0, targetPly)
        }
        return byPly
    }

    fun findReachableFen(targetColorSig: String, maxPlies: Int = 4): String? {
        if (targetColorSig.length != 64 || maxPlies < 1) return null

        var targetWhite = 0L
        var targetBlack = 0L
        for (i in 0 until 64) {
            when (targetColorSig[i]) {
                'W' -> targetWhite = targetWhite or (1L shl i)
                'B' -> targetBlack = targetBlack or (1L shl i)
            }
        }

        val board = Board()
        val (startW, startB) = computeMasks(board)
        val initialDiff = mismatchCount(startW, startB, targetWhite, targetBlack)
        if (initialDiff == 0) return board.fen
        if (initialDiff > maxPlies * 2 + 2) return null

        val budget = intArrayOf(MAX_SEARCH_STATES)
        for (targetDepth in 1..maxPlies) {
            val visited = HashSet<BoardStateKey>(256)
            val found = searchAtDepth(
                board = board,
                depth = 0,
                targetDepth = targetDepth,
                targetWhite = targetWhite,
                targetBlack = targetBlack,
                visited = visited,
                budget = budget
            )
            if (found != null) return found
            if (budget[0] <= 0) return null
        }
        return null
    }

    private fun searchAtDepth(
        board: Board,
        depth: Int,
        targetDepth: Int,
        targetWhite: Long,
        targetBlack: Long,
        visited: HashSet<BoardStateKey>,
        budget: IntArray
    ): String? {
        if (budget[0] <= 0) return null
        val remaining = targetDepth - depth
        val legalMoves = board.legalMoves()

        for (move in legalMoves) {
            if (budget[0] <= 0) return null
            board.doMove(move)
            val (nextW, nextB) = computeMasks(board)
            if (nextW == targetWhite && nextB == targetBlack) {
                val matchedFen = board.fen
                board.undoMove()
                return matchedFen
            }

            if (remaining > 1) {
                val maxPossibleDelta = (remaining - 1) * 2 + 2
                if (mismatchCount(nextW, nextB, targetWhite, targetBlack) <= maxPossibleDelta) {
                    val key = BoardStateKey(nextW, nextB, board.sideToMove)
                    if (visited.add(key)) {
                        budget[0]--
                        val hit = searchAtDepth(
                            board = board,
                            depth = depth + 1,
                            targetDepth = targetDepth,
                            targetWhite = targetWhite,
                            targetBlack = targetBlack,
                            visited = visited,
                            budget = budget
                        )
                        if (hit != null) {
                            board.undoMove()
                            return hit
                        }
                    }
                }
            }
            board.undoMove()
        }
        return null
    }

    private fun computeMasks(board: Board): Pair<Long, Long> {
        var whiteMask = 0L
        var blackMask = 0L
        for (i in 0 until 64) {
            val piece = board.getPiece(canonicalSquares[i])
            if (piece != Piece.NONE) {
                val bit = 1L shl i
                if (piece.pieceSide == Side.WHITE) {
                    whiteMask = whiteMask or bit
                } else {
                    blackMask = blackMask or bit
                }
            }
        }
        return whiteMask to blackMask
    }

    private fun mismatchCount(wA: Long, bA: Long, wB: Long, bB: Long): Int =
        java.lang.Long.bitCount((wA xor wB) or (bA xor bB))

    private const val MAX_SEARCH_STATES = 60_000
}
