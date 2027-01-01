package com.android.casipong.chesstify.vision.sync

import android.os.SystemClock
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.PieceType
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move

/**
 * Stateless helpers for 8x8 occupancy+color signatures, 1-ply / 2-ply legal move matching,
 * same-origin slide continuation amendment, and mid-game legality repair delegation.
 */
internal object SyncSignatureUtils {

    private const val PERF_TAG = "ChesstifyPerf"
    private var lastMatchLogElapsedMs = 0L

    fun selectBestColorMatchedMove(
        candidates: List<Move>,
        detectedMatrix: List<List<ChessPiece?>>
    ): Move {
        if (candidates.size == 1) return candidates[0]
        val destCoords = BoardSnapshot.parseSquare(candidates[0].to.name.lowercase())
        val detectedKind = destCoords?.let { (r, c) -> detectedMatrix.getOrNull(r)?.getOrNull(c)?.kind }
        if (detectedKind != null) {
            candidates.firstOrNull { pieceTypeToKind(it.promotion.pieceType) == detectedKind }
                ?.let { return it }
        }
        return candidates.firstOrNull { it.promotion.pieceType == PieceType.QUEEN } ?: candidates[0]
    }

    fun buildColorSignature(board: List<List<ChessPiece?>>): String {
        val sb = StringBuilder(64)
        for (r in 0..7) {
            for (c in 0..7) {
                sb.append(
                    when (board[r][c]?.side) {
                        PlayerSide.WHITE -> 'W'
                        PlayerSide.BLACK -> 'B'
                        null -> '.'
                    }
                )
            }
        }
        return sb.toString()
    }

    fun buildBoardColorSignature(board: Board): String {
        val sb = StringBuilder(64)
        for (row in 0..7) {
            for (col in 0..7) {
                val sq = Square.fromValue(BoardSnapshot.squareName(row, col).uppercase())
                val piece = board.getPiece(sq)
                sb.append(
                    when {
                        piece == Piece.NONE -> '.'
                        piece.pieceSide == Side.WHITE -> 'W'
                        else -> 'B'
                    }
                )
            }
        }
        return sb.toString()
    }

    fun countSignatureMatches(sigA: String, sigB: String): Int {
        val len = minOf(sigA.length, sigB.length)
        var matches = 0
        for (i in 0 until len) {
            if (sigA[i] == sigB[i]) matches++
        }
        return matches
    }

    fun countPieces(colorSig: String): Int {
        var count = 0
        for (i in colorSig.indices) {
            if (colorSig[i] != '.') count++
        }
        return count
    }

    fun hasNewHighlight(previousMask: String, currentMask: String): Boolean {
        if (currentMask.length != 64) return false
        if (previousMask.length != 64) return currentMask.contains('H')
        for (i in 0 until 64) {
            if (currentMask[i] == 'H' && previousMask[i] != 'H') return true
        }
        return false
    }

    /**
     * Detects when a player merely tapped/selected an existing piece without playing a move:
     * a single occupied square flipped color classification (`W <-> B`) due to selection highlight
     * glare without vacating (`d != '.'`), that exact square is the sole new highlight, and
     * previous move highlights did not shift into a new 2-square move highlight pair.
     */
    fun isSelectionOnlyPerturbation(
        trackedColorSig: String,
        detectedColorSig: String,
        previousHighlightMask: String,
        currentHighlightMask: String
    ): Boolean {
        if (trackedColorSig.length != 64 || detectedColorSig.length != 64) return false
        if (currentHighlightMask.length != 64) return false
        var diffs = 0
        var diffIdx = -1
        for (i in 0 until 64) {
            val t = trackedColorSig[i]
            val d = detectedColorSig[i]
            if (t != d) {
                diffs++
                if (diffs > 1) return false
                // Vacating an occupied square (d == '.') or occupying an empty square (t == '.')
                // indicates an actual move or active drag and must remain eligible for YOLO fallback.
                if (t == '.' || d == '.') return false
                diffIdx = i
            }
        }
        if (diffs != 1 || diffIdx < 0) return false

        var newHighlights = 0
        var newHighlightIdx = -1
        var lostHighlights = 0
        var totalCurrentHighlights = 0
        for (i in 0 until 64) {
            val curH = currentHighlightMask[i] == 'H'
            if (curH) totalCurrentHighlights++
            val prevH = previousHighlightMask.length == 64 && previousHighlightMask[i] == 'H'
            if (curH && !prevH) {
                newHighlights++
                newHighlightIdx = i
            } else if (!curH && prevH) {
                lostHighlights++
            }
        }
        val looksLikeMovePair = lostHighlights > 0 && totalCurrentHighlights >= 2
        return newHighlights == 1 && newHighlightIdx == diffIdx && !looksLikeMovePair
    }

    fun touchesNewHighlight(move: Move, previousMask: String, currentMask: String): Boolean {
        if (currentMask.length != 64) return false
        val fromIdx = squareToIndex(move.from)
        val toIdx = squareToIndex(move.to)
        val fromNew = fromIdx in 0..63 && currentMask[fromIdx] == 'H' &&
            (previousMask.length != 64 || previousMask[fromIdx] != 'H')
        val toNew = toIdx in 0..63 && currentMask[toIdx] == 'H' &&
            (previousMask.length != 64 || previousMask[toIdx] != 'H')
        return fromNew || toNew
    }

    private fun bothEndpointsHighlighted(move: Move, currentMask: String): Boolean {
        if (currentMask.length != 64) return false
        val fromIdx = squareToIndex(move.from)
        val toIdx = squareToIndex(move.to)
        return fromIdx in 0..63 && toIdx in 0..63 &&
            currentMask[fromIdx] == 'H' && currentMask[toIdx] == 'H'
    }

    private fun highlightTouchScore(move: Move, previousMask: String, currentMask: String): Int {
        if (currentMask.length != 64) return 0
        val fromIdx = squareToIndex(move.from)
        val toIdx = squareToIndex(move.to)
        var score = 0
        if (toIdx in 0..63 && currentMask[toIdx] == 'H') {
            score += if (previousMask.length != 64 || previousMask[toIdx] != 'H') {
                DESTINATION_HIGHLIGHT_SCORE
            } else {
                1
            }
        }
        if (fromIdx in 0..63 && currentMask[fromIdx] == 'H') {
            score += if (previousMask.length != 64 || previousMask[fromIdx] != 'H') 2 else 1
        }
        return score
    }

    /**
     * If a sliding piece (`f1 -> d3`) briefly paused over an intermediate legal square (`f1 -> e2`),
     * amends the parent position directly to the final destination square as soon as the piece lands.
     */
    fun findSameOriginMoveAmendment(
        parentFen: String,
        previousMoveUci: String,
        currentTrackedMatches: Int,
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>> = emptyList()
    ): Pair<LegalPositionValidator.ValidationResult.Valid, String>? {
        if (previousMoveUci.length < 4) return null
        val originSquare = previousMoveUci.substring(0, 2).lowercase()
        val parentBoard = runCatching { Board().apply { loadFromFen(parentFen) } }.getOrNull() ?: return null
        val sameOriginMoves = parentBoard.legalMoves().filter {
            it.from.name.lowercase() == originSquare &&
                it.toString().lowercase() != previousMoveUci
        }
        if (sameOriginMoves.isEmpty()) return null

        val exactMatches = ArrayList<Pair<String, Move>>(2)
        var bestFen: String? = null
        var bestMove: Move? = null
        var bestScore = -1
        var secondScore = -1

        for (move in sameOriginMoves) {
            parentBoard.doMove(move)
            val sig = buildBoardColorSignature(parentBoard)
            if (sig == detectedColorSig) {
                exactMatches.add(parentBoard.fen to move)
            } else {
                val score = countSignatureMatches(sig, detectedColorSig)
                if (score > bestScore) {
                    secondScore = bestScore
                    bestScore = score
                    bestFen = parentBoard.fen
                    bestMove = move
                } else if (score > secondScore) {
                    secondScore = score
                }
            }
            parentBoard.undoMove()
        }

        if (exactMatches.isNotEmpty()) {
            val chosen = if (exactMatches.size == 1 || detectedMatrix.isEmpty()) {
                exactMatches[0]
            } else {
                val m = selectBestColorMatchedMove(exactMatches.map { it.second }, detectedMatrix)
                exactMatches.firstOrNull { it.second == m } ?: exactMatches[0]
            }
            val valid = LegalPositionValidator.validate(chosen.first)
                as? LegalPositionValidator.ValidationResult.Valid ?: return null
            return valid to chosen.second.toString().lowercase()
        }

        if (bestFen != null && bestMove != null &&
            bestScore >= 63 &&
            bestScore > currentTrackedMatches &&
            (secondScore < 0 || bestScore - secondScore >= 2)
        ) {
            val valid = LegalPositionValidator.validate(bestFen)
                as? LegalPositionValidator.ValidationResult.Valid ?: return null
            return valid to bestMove.toString().lowercase()
        }
        return null
    }

    fun findBestLegalMoveByOccupancy(
        trackedBoard: Board,
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>>,
        minFuzzySquares: Int,
        minFuzzyMargin: Int,
        previousHighlightMask: String,
        currentHighlightMask: String,
        highlightShiftForced: Boolean
    ): Move? {
        val currentMatches = countSignatureMatches(buildBoardColorSignature(trackedBoard), detectedColorSig)
        val legalMoves = trackedBoard.legalMoves()
        val exactMatchedMoves = ArrayList<Move>(4)
        val fuzzyBySig = HashMap<String, MutableList<Move>>(legalMoves.size)
        val scoreBySig = HashMap<String, Int>(legalMoves.size)

        for (move in legalMoves) {
            val fromIdx = squareToIndex(move.from)
            val originVacated = fromIdx !in 0..63 || detectedColorSig[fromIdx] == '.'
            trackedBoard.doMove(move)
            val resultSig = buildBoardColorSignature(trackedBoard)
            if (resultSig == detectedColorSig) {
                exactMatchedMoves.add(move)
            } else if (originVacated) {
                // Never fuzzy-match a move whose piece is still visibly sitting on its origin square.
                fuzzyBySig.getOrPut(resultSig) { ArrayList(2) }.add(move)
                scoreBySig.getOrPut(resultSig) { countSignatureMatches(resultSig, detectedColorSig) }
            }
            trackedBoard.undoMove()
        }

        if (exactMatchedMoves.isNotEmpty()) {
            return selectBestColorMatchedMove(exactMatchedMoves, detectedMatrix)
        }

        var bestSig: String? = null
        var bestRawScore = -1
        var bestWeightedScore = -1
        var secondWeightedScore = -1
        var bestHighlightScore = 0
        var secondHighlightScore = 0
        var bestTouchesHighlight = false
        var bestBothHighlighted = false

        for ((sig, rawScore) in scoreBySig) {
            val moves = fuzzyBySig[sig].orEmpty()
            var highlightScore = 0
            var touchesNew = false
            var bothHighlighted = false
            if (highlightShiftForced) {
                for (move in moves) {
                    val score = highlightTouchScore(move, previousHighlightMask, currentHighlightMask)
                    if (score > highlightScore) highlightScore = score
                    if (!touchesNew && touchesNewHighlight(move, previousHighlightMask, currentHighlightMask)) {
                        touchesNew = true
                    }
                    if (!bothHighlighted && bothEndpointsHighlighted(move, currentHighlightMask)) {
                        bothHighlighted = true
                    }
                }
            }
            val weighted = rawScore + highlightScore
            if (weighted > bestWeightedScore) {
                secondWeightedScore = bestWeightedScore
                secondHighlightScore = bestHighlightScore
                bestWeightedScore = weighted
                bestRawScore = rawScore
                bestHighlightScore = highlightScore
                bestSig = sig
                bestTouchesHighlight = touchesNew
                bestBothHighlighted = bothHighlighted
            } else if (weighted > secondWeightedScore) {
                secondWeightedScore = weighted
                secondHighlightScore = highlightScore
            }
        }

        val requiredMargin = if (highlightShiftForced) 1 else minFuzzyMargin
        val marginOk = secondWeightedScore < 0 || (bestWeightedScore - secondWeightedScore) >= requiredMargin
        val improves = bestRawScore > currentMatches
        val equalWithHighlight = highlightShiftForced &&
            bestTouchesHighlight &&
            bestBothHighlighted &&
            bestRawScore >= currentMatches
        val oneBelowWithDestinationHighlight = highlightShiftForced &&
            bestTouchesHighlight &&
            bestBothHighlighted &&
            bestHighlightScore >= DESTINATION_HIGHLIGHT_SCORE &&
            bestRawScore == currentMatches - 1
        val improvesOrHighlightShift = improves || equalWithHighlight || oneBelowWithDestinationHighlight
        val accepted = bestSig != null &&
            bestRawScore >= minFuzzySquares &&
            improvesOrHighlightShift &&
            marginOk

        val nowElapsed = SystemClock.elapsedRealtime()
        if ((accepted || bestRawScore >= minFuzzySquares - 4) &&
            (accepted || nowElapsed - lastMatchLogElapsedMs >= 400L)
        ) {
            lastMatchLogElapsedMs = nowElapsed
            PerfLog.d(
                PERF_TAG,
                "match cur=$currentMatches best=$bestRawScore W=$bestWeightedScore " +
                    "second=$secondWeightedScore hl=$bestHighlightScore/$secondHighlightScore " +
                    "marginOk=$marginOk improved=$improvesOrHighlightShift " +
                    "hlForced=$highlightShiftForced min=$minFuzzySquares accepted=$accepted"
            )
        }
        if (accepted) {
            val bestMoves = bestSig?.let { fuzzyBySig[it] }.orEmpty()
            if (bestMoves.isNotEmpty()) {
                if (highlightShiftForced) {
                    val maxHighlight = bestMoves.maxOf {
                        highlightTouchScore(it, previousHighlightMask, currentHighlightMask)
                    }
                    if (maxHighlight > 0) {
                        val highlighted = bestMoves.filter {
                            highlightTouchScore(it, previousHighlightMask, currentHighlightMask) == maxHighlight
                        }
                        return selectBestColorMatchedMove(highlighted, detectedMatrix)
                    }
                }
                return selectBestColorMatchedMove(bestMoves, detectedMatrix)
            }
        }
        return null
    }

    fun findTwoPlyRecovery(
        trackedBoard: Board,
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>> = emptyList(),
        minFuzzySquares: Int = 62,
        previousHighlightMask: String = "",
        currentHighlightMask: String = ""
    ): Pair<LegalPositionValidator.ValidationResult.Valid, String>? {
        val board = Board().apply { loadFromFen(trackedBoard.fen) }
        val currentMatches = countSignatureMatches(buildBoardColorSignature(board), detectedColorSig)
        if (64 - currentMatches > MAX_TWO_PLY_CHANGED_SQUARES) return null
        val useHighlights = hasNewHighlight(previousHighlightMask, currentHighlightMask)
        val firstMoves = board.legalMoves()

        val exactPairs = ArrayList<Pair<String, Move>>(2)
        var bestFuzzyFen: String? = null
        val bestFuzzyMoves = ArrayList<Move>(2)
        var bestRawScore = -1
        var bestWeightedScore = -1
        var secondWeightedScore = -1
        var bestHighlightBonus = 0

        for (m1 in firstMoves) {
            board.doMove(m1)
            val secondMoves = board.legalMoves()
            for (m2 in secondMoves) {
                board.doMove(m2)
                val sig = buildBoardColorSignature(board)
                if (sig == detectedColorSig) {
                    exactPairs.add(board.fen to m2)
                } else {
                    val rawScore = countSignatureMatches(sig, detectedColorSig)
                    val hlBonus = if (useHighlights) {
                        highlightTouchScore(m2, previousHighlightMask, currentHighlightMask)
                    } else {
                        0
                    }
                    val weighted = rawScore + hlBonus
                    if (weighted > bestWeightedScore) {
                        secondWeightedScore = bestWeightedScore
                        bestWeightedScore = weighted
                        bestRawScore = rawScore
                        bestHighlightBonus = hlBonus
                        bestFuzzyFen = board.fen
                        bestFuzzyMoves.clear()
                        bestFuzzyMoves.add(m2)
                    } else if (weighted == bestWeightedScore && board.fen == bestFuzzyFen) {
                        bestFuzzyMoves.add(m2)
                    } else if (weighted > secondWeightedScore) {
                        secondWeightedScore = weighted
                    }
                }
                board.undoMove()
            }
            board.undoMove()
        }

        if (exactPairs.isNotEmpty()) {
            val chosen = if (exactPairs.size == 1 || detectedMatrix.isEmpty()) {
                exactPairs[0]
            } else {
                val chosenMove = selectBestColorMatchedMove(exactPairs.map { it.second }, detectedMatrix)
                exactPairs.firstOrNull { it.second == chosenMove } ?: exactPairs[0]
            }
            val valid = LegalPositionValidator.validate(chosen.first)
                as? LegalPositionValidator.ValidationResult.Valid
            if (valid != null) return valid to chosen.second.toString().lowercase()
        }

        val improvesOrHighlighted = bestRawScore > currentMatches ||
            (useHighlights && bestHighlightBonus >= DESTINATION_HIGHLIGHT_SCORE && bestRawScore >= currentMatches)
        val requiredMargin = if (useHighlights && bestHighlightBonus >= DESTINATION_HIGHLIGHT_SCORE) 1 else 2

        if (bestFuzzyFen != null && bestFuzzyMoves.isNotEmpty() &&
            bestRawScore >= minFuzzySquares &&
            improvesOrHighlighted &&
            (secondWeightedScore < 0 || bestWeightedScore - secondWeightedScore >= requiredMargin)
        ) {
            val chosenMove = if (detectedMatrix.isNotEmpty()) {
                selectBestColorMatchedMove(bestFuzzyMoves, detectedMatrix)
            } else {
                bestFuzzyMoves[0]
            }
            val valid = LegalPositionValidator.validate(bestFuzzyFen)
                as? LegalPositionValidator.ValidationResult.Valid
            if (valid != null) return valid to chosenMove.toString().lowercase()
        }
        return null
    }

    fun validateOrRepairMidGameBoard(
        boardMatrix: List<List<ChessPiece?>>,
        preferredTurn: PlayerSide
    ): LegalPositionValidator.ValidationResult.Valid? =
        MidGameBoardRepairer.validateOrRepair(boardMatrix, preferredTurn)

    private fun squareToIndex(square: Square): Int {
        val coords = BoardSnapshot.parseSquare(square.name.lowercase()) ?: return -1
        return coords.first * 8 + coords.second
    }

    private fun pieceTypeToKind(type: PieceType?): PieceKind? = when (type) {
        PieceType.PAWN -> PieceKind.PAWN
        PieceType.KNIGHT -> PieceKind.KNIGHT
        PieceType.BISHOP -> PieceKind.BISHOP
        PieceType.ROOK -> PieceKind.ROOK
        PieceType.QUEEN -> PieceKind.QUEEN
        PieceType.KING -> PieceKind.KING
        else -> null
    }

    private const val MAX_TWO_PLY_CHANGED_SQUARES = 4
    private const val DESTINATION_HIGHLIGHT_SCORE = 3
}
