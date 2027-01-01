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

    private data class ColorBitboardKey(
        val whiteBb: Long,
        val blackBb: Long
    )

    private val CANONICAL_SQUARES: Array<Square> = Array(64) { idx ->
        Square.fromValue(BoardSnapshot.squareName(idx / 8, idx % 8).uppercase())
    }

    private val CANONICAL_SQUARE_BITBOARDS: LongArray = LongArray(64) { idx ->
        CANONICAL_SQUARES[idx].bitboard
    }

    private val SQUARE_TO_CANONICAL_INDEX: IntArray = IntArray(Square.entries.size) { -1 }.also { table ->
        for (idx in 0 until 64) {
            table[CANONICAL_SQUARES[idx].ordinal] = idx
        }
    }

    fun selectBestColorMatchedMove(
        candidates: List<Move>,
        detectedMatrix: List<List<ChessPiece?>>
    ): Move {
        if (candidates.size == 1) return candidates[0]
        val destIdx = squareToIndex(candidates[0].to)
        val detectedKind = if (destIdx in 0..63) {
            detectedMatrix.getOrNull(destIdx / 8)?.getOrNull(destIdx % 8)?.kind
        } else {
            null
        }
        if (detectedKind != null) {
            candidates.firstOrNull { pieceTypeToKind(it.promotion.pieceType) == detectedKind }
                ?.let { return it }
        }
        return candidates.firstOrNull { it.promotion.pieceType == PieceType.QUEEN } ?: candidates[0]
    }

    fun buildColorSignature(board: List<List<ChessPiece?>>): String {
        val chars = CharArray(64)
        var i = 0
        for (r in 0..7) {
            val row = board[r]
            for (c in 0..7) {
                chars[i++] = when (row[c]?.side) {
                    PlayerSide.WHITE -> 'W'
                    PlayerSide.BLACK -> 'B'
                    null -> '.'
                }
            }
        }
        return String(chars)
    }

    fun buildBoardColorSignature(board: Board): String {
        val whiteBb = board.getBitboard(Side.WHITE)
        val blackBb = board.getBitboard(Side.BLACK)
        val chars = CharArray(64)
        for (i in 0 until 64) {
            val bit = CANONICAL_SQUARE_BITBOARDS[i]
            chars[i] = when {
                (whiteBb and bit) != 0L -> 'W'
                (blackBb and bit) != 0L -> 'B'
                else -> '.'
            }
        }
        return String(chars)
    }

    private fun colorSigToChesslibMasks(colorSig: String): Pair<Long, Long> {
        var whiteBb = 0L
        var blackBb = 0L
        val len = minOf(64, colorSig.length)
        for (i in 0 until len) {
            val bit = CANONICAL_SQUARE_BITBOARDS[i]
            when (colorSig[i]) {
                'W' -> whiteBb = whiteBb or bit
                'B' -> blackBb = blackBb or bit
            }
        }
        return whiteBb to blackBb
    }

    private fun canonicalMaskToChesslibMask(canonicalMask: Long): Long {
        if (canonicalMask == 0L) return 0L
        var out = 0L
        for (i in 0 until 64) {
            if ((canonicalMask and (1L shl i)) != 0L) {
                out = out or CANONICAL_SQUARE_BITBOARDS[i]
            }
        }
        return out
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

    private fun destinationHasNewHighlight(move: Move, previousMask: String, currentMask: String): Boolean {
        if (currentMask.length != 64) return false
        val toIdx = squareToIndex(move.to)
        return toIdx in 0..63 && currentMask[toIdx] == 'H' &&
            (previousMask.length != 64 || previousMask[toIdx] != 'H')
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
        if (previousMoveUci.length < 4 || detectedColorSig.length != 64) return null
        val originSquare = previousMoveUci.substring(0, 2).lowercase()
        val parentBoard = runCatching { Board().apply { loadFromFen(parentFen) } }.getOrNull() ?: return null
        val sameOriginMoves = parentBoard.legalMoves().filter {
            it.from.name.lowercase() == originSquare &&
                it.toString().lowercase() != previousMoveUci
        }
        if (sameOriginMoves.isEmpty()) return null

        val (detW, detB) = colorSigToChesslibMasks(detectedColorSig)
        val exactMatches = ArrayList<Pair<String, Move>>(2)
        var bestFen: String? = null
        var bestMove: Move? = null
        var bestScore = -1
        var secondScore = -1

        for (move in sameOriginMoves) {
            parentBoard.doMove(move)
            val bw = parentBoard.getBitboard(Side.WHITE)
            val bb = parentBoard.getBitboard(Side.BLACK)
            if (bw == detW && bb == detB) {
                exactMatches.add(parentBoard.fen to move)
            } else {
                val score = 64 - java.lang.Long.bitCount((bw xor detW) or (bb xor detB))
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
        highlightShiftForced: Boolean,
        changedSquaresMask: Long = 0L
    ): Move? {
        if (detectedColorSig.length != 64) return null
        val (detW, detB) = colorSigToChesslibMasks(detectedColorSig)
        val detOcc = detW or detB
        val preW = trackedBoard.getBitboard(Side.WHITE)
        val preB = trackedBoard.getBitboard(Side.BLACK)
        val preOcc = preW or preB
        val changedBb = canonicalMaskToChesslibMask(changedSquaresMask)
        val currentMatches = 64 - java.lang.Long.bitCount((preW xor detW) or (preB xor detB))

        val legalMoves = trackedBoard.legalMoves()
        val exactMatchedMoves = ArrayList<Move>(4)
        val binaryQuietExactMoves = ArrayList<Move>(4)
        val captureColorGlareMoves = ArrayList<Move>(4)
        val fuzzyByKey = HashMap<ColorBitboardKey, MutableList<Move>>(legalMoves.size)
        val scoreByKey = HashMap<ColorBitboardKey, Int>(legalMoves.size)

        for (move in legalMoves) {
            val fromIdx = squareToIndex(move.from)
            val originVacated = fromIdx !in 0..63 || detectedColorSig[fromIdx] == '.'
            trackedBoard.doMove(move)
            val bw = trackedBoard.getBitboard(Side.WHITE)
            val bb = trackedBoard.getBitboard(Side.BLACK)
            val mismatchBits = (bw xor detW) or (bb xor detB)
            if (mismatchBits == 0L) {
                exactMatchedMoves.add(move)
            } else if (originVacated) {
                val resOcc = bw or bb
                val checkedKingBit = if (trackedBoard.isKingAttacked) {
                    trackedBoard.getBitboard(Piece.make(trackedBoard.sideToMove, PieceType.KING))
                } else {
                    0L
                }
                val allowedGlareBits = move.to.bitboard or checkedKingBit
                if (((resOcc xor detOcc) and checkedKingBit.inv()) == 0L &&
                    (mismatchBits and allowedGlareBits.inv()) == 0L
                ) {
                    if ((preOcc and move.to.bitboard) == 0L) {
                        binaryQuietExactMoves.add(move)
                    } else {
                        captureColorGlareMoves.add(move)
                    }
                }
                // Never fuzzy-match a move whose piece is still visibly sitting on its origin square.
                val key = ColorBitboardKey(bw, bb)
                fuzzyByKey.getOrPut(key) { ArrayList(2) }.add(move)
                scoreByKey.getOrPut(key) { 64 - java.lang.Long.bitCount(mismatchBits) }
            }
            trackedBoard.undoMove()
        }

        if (exactMatchedMoves.isNotEmpty()) {
            return selectBestColorMatchedMove(exactMatchedMoves, detectedMatrix)
        }
        // A quiet move whose 64-square binary occupancy (occupied vs empty) matches 64/64 and whose
        // only color mismatch is highlight/shading glare on the newly occupied destination square
        // is mathematically unique among all chess moves.
        if (binaryQuietExactMoves.isNotEmpty()) {
            return selectBestColorMatchedMove(binaryQuietExactMoves, detectedMatrix)
        }
        // A capture whose origin vacated, whose 62 non-endpoint squares all match, and whose
        // destination square had its piece color obscured by glare is unambiguous whenever only one
        // capture exists from that origin or only one capture destination actually changed pixels.
        if (captureColorGlareMoves.isNotEmpty()) {
            val distinctDests = captureColorGlareMoves.map { it.to }.distinct()
            if (distinctDests.size == 1) {
                return selectBestColorMatchedMove(captureColorGlareMoves, detectedMatrix)
            }
            val disambiguated = captureColorGlareMoves.filter { move ->
                (changedBb and move.to.bitboard) != 0L ||
                    destinationHasNewHighlight(move, previousHighlightMask, currentHighlightMask)
            }
            if (disambiguated.isNotEmpty() && disambiguated.map { it.to }.distinct().size == 1) {
                return selectBestColorMatchedMove(disambiguated, detectedMatrix)
            }
        }

        var bestKey: ColorBitboardKey? = null
        var bestRawScore = -1
        var bestWeightedScore = -1
        var secondWeightedScore = -1
        var bestHighlightScore = 0
        var secondHighlightScore = 0
        var bestTouchesHighlight = false
        var bestBothHighlighted = false
        var bestBothChangedFromRef = false

        for ((key, rawScore) in scoreByKey) {
            val moves = fuzzyByKey[key].orEmpty()
            var highlightScore = 0
            var pixelChangeBonus = 0
            var touchesNew = false
            var bothHighlighted = false
            var bothChanged = false
            for (move in moves) {
                if (highlightShiftForced) {
                    val score = highlightTouchScore(move, previousHighlightMask, currentHighlightMask)
                    if (score > highlightScore) highlightScore = score
                    if (!touchesNew && touchesNewHighlight(move, previousHighlightMask, currentHighlightMask)) {
                        touchesNew = true
                    }
                    if (!bothHighlighted && bothEndpointsHighlighted(move, currentHighlightMask)) {
                        bothHighlighted = true
                    }
                }
                if (changedBb != 0L &&
                    (changedBb and move.from.bitboard) != 0L &&
                    (changedBb and move.to.bitboard) != 0L
                ) {
                    bothChanged = true
                    pixelChangeBonus = 2
                }
            }
            val weighted = rawScore + highlightScore + pixelChangeBonus
            if (weighted > bestWeightedScore) {
                secondWeightedScore = bestWeightedScore
                secondHighlightScore = bestHighlightScore
                bestWeightedScore = weighted
                bestRawScore = rawScore
                bestHighlightScore = highlightScore
                bestKey = key
                bestTouchesHighlight = touchesNew
                bestBothHighlighted = bothHighlighted
                bestBothChangedFromRef = bothChanged
            } else if (weighted > secondWeightedScore) {
                secondWeightedScore = weighted
                secondHighlightScore = highlightScore
            }
        }

        val requiredMargin = if (highlightShiftForced || bestBothChangedFromRef) 1 else minFuzzyMargin
        val marginOk = secondWeightedScore < 0 || (bestWeightedScore - secondWeightedScore) >= requiredMargin
        val improves = bestRawScore > currentMatches
        val equalWithHighlight = highlightShiftForced &&
            bestTouchesHighlight &&
            bestBothHighlighted &&
            bestRawScore >= currentMatches
        val equalWithPixelChange = bestBothChangedFromRef && bestRawScore >= currentMatches
        val oneBelowWithDestinationHighlight = highlightShiftForced &&
            bestTouchesHighlight &&
            bestBothHighlighted &&
            bestHighlightScore >= DESTINATION_HIGHLIGHT_SCORE &&
            bestRawScore == currentMatches - 1
        val improvesOrHighlightShift = improves ||
            equalWithHighlight ||
            equalWithPixelChange ||
            oneBelowWithDestinationHighlight
        val accepted = bestKey != null &&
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
            val bestMoves = bestKey?.let { fuzzyByKey[it] }.orEmpty()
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
        if (detectedColorSig.length != 64) return null
        val (detW, detB) = colorSigToChesslibMasks(detectedColorSig)
        val preW = trackedBoard.getBitboard(Side.WHITE)
        val preB = trackedBoard.getBitboard(Side.BLACK)
        val currentMatches = 64 - java.lang.Long.bitCount((preW xor detW) or (preB xor detB))
        if (64 - currentMatches > MAX_TWO_PLY_CHANGED_SQUARES) return null

        val board = Board().apply { loadFromFen(trackedBoard.fen) }
        val useHighlights = hasNewHighlight(previousHighlightMask, currentHighlightMask)
        val firstMoves = board.legalMoves()

        val exactPairs = ArrayList<Pair<String, Move>>(2)
        var bestFuzzyKey: ColorBitboardKey? = null
        var bestFuzzyFen: String? = null
        val bestFuzzyMoves = ArrayList<Move>(2)
        var bestRawScore = -1
        var bestWeightedScore = -1
        var secondWeightedScore = -1
        var bestHighlightBonus = 0

        for (m1 in firstMoves) {
            board.doMove(m1)
            // Prune 1st-ply branches that moved too far away to reach detW/detB in 1 more ply.
            val midDiff = java.lang.Long.bitCount(
                (board.getBitboard(Side.WHITE) xor detW) or (board.getBitboard(Side.BLACK) xor detB)
            )
            if (midDiff <= MAX_TWO_PLY_MID_DIFF_SQUARES) {
                val secondMoves = board.legalMoves()
                for (m2 in secondMoves) {
                    board.doMove(m2)
                    val bw = board.getBitboard(Side.WHITE)
                    val bb = board.getBitboard(Side.BLACK)
                    if (bw == detW && bb == detB) {
                        exactPairs.add(board.fen to m2)
                    } else {
                        val rawScore = 64 - java.lang.Long.bitCount((bw xor detW) or (bb xor detB))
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
                            bestFuzzyKey = ColorBitboardKey(bw, bb)
                            bestFuzzyFen = if (rawScore >= minFuzzySquares) board.fen else null
                            bestFuzzyMoves.clear()
                            bestFuzzyMoves.add(m2)
                        } else if (weighted == bestWeightedScore &&
                            bestFuzzyKey?.whiteBb == bw &&
                            bestFuzzyKey?.blackBb == bb
                        ) {
                            bestFuzzyMoves.add(m2)
                        } else if (weighted > secondWeightedScore) {
                            secondWeightedScore = weighted
                        }
                    }
                    board.undoMove()
                }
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
        val ord = square.ordinal
        return if (ord in SQUARE_TO_CANONICAL_INDEX.indices) SQUARE_TO_CANONICAL_INDEX[ord] else -1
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
    private const val MAX_TWO_PLY_MID_DIFF_SQUARES = 6
    private const val DESTINATION_HIGHLIGHT_SCORE = 3
}
