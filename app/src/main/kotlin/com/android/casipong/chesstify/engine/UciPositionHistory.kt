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

    private var rootFen: String? = null
    private val moves = ArrayList<String>(96)
    private val pathFens = ArrayList<String>(96)

    @Synchronized
    fun update(fen: String): PositionCommandResult {
        val valid = LegalPositionValidator.validate(fen) as? LegalPositionValidator.ValidationResult.Valid
            ?: return PositionCommandResult("position fen $fen", isRepetition = false, plyCount = 0)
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
                moves.addAll(bridged)
                rebuildPath()
            } else {
                val earlierIndex = pathFens.indexOf(target)
                if (earlierIndex >= 0) {
                    repeat(moves.size - earlierIndex) { moves.removeAt(moves.lastIndex) }
                    rebuildPath()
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
        val valid = LegalPositionValidator.validate(fen) as? LegalPositionValidator.ValidationResult.Valid
            ?: return PositionCommandResult("position fen $fen", isRepetition = false, plyCount = 0)
        val target = valid.normalizedFen
        val start = rootFen
        val lastFen = pathFens.lastOrNull()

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
            val allMoves = ArrayList<String>(moves.size + bridged.size).apply {
                addAll(moves)
                addAll(bridged)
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

    private fun rebuildPath() {
        val start = rootFen ?: return
        val board = runCatching { Board().apply { loadFromFen(start) } }.getOrNull() ?: return
        val rebuilt = ArrayList<String>(moves.size + 1)
        rebuilt.add(board.fen)
        for (uci in moves) {
            val move = board.legalMoves().firstOrNull { it.toString().lowercase() == uci } ?: return
            board.doMove(move)
            rebuilt.add(board.fen)
        }
        pathFens.clear()
        pathFens.addAll(rebuilt)
    }

    private fun buildCommand(targetFen: String): String {
        val start = rootFen
        if (start == null || pathFens.lastOrNull() != targetFen) {
            return "position fen $targetFen"
        }
        val base = "position fen $start"
        return if (moves.isEmpty()) base else "$base moves ${moves.joinToString(" ")}"
    }

    private fun findOneOrTwoPlyMoves(fromFen: String, toFen: String): List<String>? {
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
                if (matched) return listOf(m1.toString().lowercase())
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
                for (m2 in fromBoard.legalMoves()) {
                    fromBoard.doMove(m2)
                    val matched = fromBoard.getBitboard(Side.WHITE) == targetWhiteBb &&
                        fromBoard.getBitboard(Side.BLACK) == targetBlackBb &&
                        fromBoard.fen == toFen
                    fromBoard.undoMove()
                    if (matched) {
                        fromBoard.undoMove()
                        return listOf(m1.toString().lowercase(), m2.toString().lowercase())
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
