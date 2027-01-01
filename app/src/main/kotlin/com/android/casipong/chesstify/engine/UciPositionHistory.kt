package com.android.casipong.chesstify.engine

import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side

/**
 * Tracks the canonical UCI move sequence leading to the active game position so Stockfish receives
 * `position fen <root> moves <...>` with full two-fold / three-fold repetition awareness.
 *
 * Supports both 1-ply and 2-ply legal move bridging (so user-turn-only queries never drop the
 * opponent's intermediate ply) plus a non-mutating [preview] path for speculative ponder probes.
 */
internal class UciPositionHistory {

    data class PositionCommandResult(
        val command: String,
        val isRepetition: Boolean,
        val plyCount: Int,
        val isNewGame: Boolean = false
    )

    private data class BridgedStep(
        val moves: List<String>,
        val resultingFens: List<String>
    )

    private var rootFen: String? = null
    private val moves = ArrayList<String>(96)
    private val pathFens = ArrayList<String>(96)

    @Synchronized
    fun update(fen: String): PositionCommandResult {
        val trimmed = fen.trim()
        val lastKnown = pathFens.lastOrNull()
        if (lastKnown != null && trimmed == lastKnown) {
            val currentPlacement = lastKnown.substringBefore(' ')
            val isRepetition = pathFens.dropLast(1).any { it.substringBefore(' ') == currentPlacement }
            return PositionCommandResult(
                command = buildCommand(lastKnown),
                isRepetition = isRepetition,
                plyCount = moves.size,
                isNewGame = false
            )
        }

        val valid = LegalPositionValidator.validate(trimmed) as? LegalPositionValidator.ValidationResult.Valid
            ?: return PositionCommandResult("position fen $trimmed", isRepetition = false, plyCount = 0)
        val target = valid.normalizedFen
        val isStartPlacement = target.substringBefore(' ') == START_PLACEMENT

        if (isStartPlacement && moves.isNotEmpty()) {
            resetTo(target)
            return PositionCommandResult(
                command = buildCommand(target),
                isRepetition = false,
                plyCount = 0,
                isNewGame = true
            )
        }

        if (rootFen == null || pathFens.isEmpty()) {
            resetTo(target)
        } else if (target != pathFens.last()) {
            val bridged = findOneOrTwoPlyMoves(pathFens.last(), target)
            if (bridged != null) {
                moves.addAll(bridged.moves)
                pathFens.addAll(bridged.resultingFens)
            } else {
                val earlierIndex = pathFens.indexOf(target)
                if (earlierIndex >= 0) {
                    while (moves.size > earlierIndex) {
                        moves.removeAt(moves.lastIndex)
                    }
                    while (pathFens.size > earlierIndex + 1) {
                        pathFens.removeAt(pathFens.lastIndex)
                    }
                } else {
                    resetTo(target)
                }
            }
        }

        val currentPlacement = target.substringBefore(' ')
        val isRepetition = pathFens.dropLast(1).any { it.substringBefore(' ') == currentPlacement }
        return PositionCommandResult(
            command = buildCommand(target),
            isRepetition = isRepetition,
            plyCount = moves.size,
            isNewGame = false
        )
    }

    /**
     * Builds a repetition-aware UCI `position` command for a speculative opponent/ponder position
     * without mutating the canonical live game history.
     */
    @Synchronized
    fun preview(fen: String): PositionCommandResult {
        val trimmed = fen.trim()
        val start = rootFen
        val lastFen = pathFens.lastOrNull()
        if (start != null && lastFen != null && trimmed == lastFen) {
            val placement = lastFen.substringBefore(' ')
            val rep = pathFens.dropLast(1).any { it.substringBefore(' ') == placement }
            return PositionCommandResult(buildCommand(lastFen), rep, moves.size)
        }

        val valid = LegalPositionValidator.validate(trimmed) as? LegalPositionValidator.ValidationResult.Valid
            ?: return PositionCommandResult("position fen $trimmed", isRepetition = false, plyCount = 0)
        val target = valid.normalizedFen

        if (start == null || lastFen == null) {
            return PositionCommandResult("position fen $target", isRepetition = false, plyCount = 0)
        }
        if (target == lastFen) {
            val placement = target.substringBefore(' ')
            val rep = pathFens.dropLast(1).any { it.substringBefore(' ') == placement }
            return PositionCommandResult(buildCommand(target), rep, moves.size)
        }

        val bridged = findOneOrTwoPlyMoves(lastFen, target)
        if (bridged != null) {
            val allMoves = ArrayList<String>(moves.size + bridged.moves.size).apply {
                addAll(moves)
                addAll(bridged.moves)
            }
            val placement = target.substringBefore(' ')
            val rep = pathFens.any { it.substringBefore(' ') == placement }
            val cmd = "position fen $start moves ${allMoves.joinToString(" ")}"
            return PositionCommandResult(cmd, rep, allMoves.size)
        }

        return PositionCommandResult("position fen $target", isRepetition = false, plyCount = 0)
    }

    @Synchronized
    fun reset() {
        rootFen = null
        moves.clear()
        pathFens.clear()
    }

    private fun resetTo(fen: String) {
        rootFen = fen
        moves.clear()
        pathFens.clear()
        pathFens.add(fen)
    }

    private fun buildCommand(targetFen: String): String {
        val start = rootFen
        if (start == null || pathFens.lastOrNull() != targetFen) {
            return "position fen $targetFen"
        }
        val base = "position fen $start"
        return if (moves.isEmpty()) base else "$base moves ${moves.joinToString(" ")}"
    }

    private fun findOneOrTwoPlyMoves(fromFen: String, toFen: String): BridgedStep? {
        val fromBoard = runCatching { Board().apply { loadFromFen(fromFen) } }.getOrNull() ?: return null
        val toBoard = runCatching { Board().apply { loadFromFen(toFen) } }.getOrNull() ?: return null
        val targetWhiteBb = toBoard.getBitboard(Side.WHITE)
        val targetBlackBb = toBoard.getBitboard(Side.BLACK)

        if (fromBoard.sideToMove != toBoard.sideToMove) {
            for (m1 in fromBoard.legalMoves()) {
                fromBoard.doMove(m1)
                val matched = fromBoard.getBitboard(Side.WHITE) == targetWhiteBb &&
                    fromBoard.getBitboard(Side.BLACK) == targetBlackBb &&
                    fromBoard.fen == toFen
                fromBoard.undoMove()
                if (matched) {
                    return BridgedStep(
                        moves = listOf(m1.toString().lowercase()),
                        resultingFens = listOf(toFen)
                    )
                }
            }
            return null
        }

        // Same side to move: bridge a 2-ply (user + opponent) sequence using fast bitboard pruning.
        for (m1 in fromBoard.legalMoves()) {
            fromBoard.doMove(m1)
            val diffAfterM1 = java.lang.Long.bitCount(
                (fromBoard.getBitboard(Side.WHITE) xor targetWhiteBb) or
                    (fromBoard.getBitboard(Side.BLACK) xor targetBlackBb)
            )
            if (diffAfterM1 <= MAX_SINGLE_PLY_BIT_DIFF) {
                val midFen = fromBoard.fen
                for (m2 in fromBoard.legalMoves()) {
                    fromBoard.doMove(m2)
                    val matched = fromBoard.getBitboard(Side.WHITE) == targetWhiteBb &&
                        fromBoard.getBitboard(Side.BLACK) == targetBlackBb &&
                        fromBoard.fen == toFen
                    fromBoard.undoMove()
                    if (matched) {
                        fromBoard.undoMove()
                        return BridgedStep(
                            moves = listOf(m1.toString().lowercase(), m2.toString().lowercase()),
                            resultingFens = listOf(midFen, toFen)
                        )
                    }
                }
            }
            fromBoard.undoMove()
        }
        return null
    }

    companion object {
        private const val MAX_SINGLE_PLY_BIT_DIFF = 4
        private val START_PLACEMENT = LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ')
    }
}
