package com.android.casipong.chesstify.engine

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.PieceType
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlin.math.abs

/**
 * Multi-ply Principal Variation tactical analyzer for [AggressiveMoveSelector] and [AttackHeuristics].
 *
 * Inspects up to 6 plies of Stockfish's own PV to detect voluntary Stockfish-verified sacrifices,
 * enemy king displacement / castling-rights destruction, queen-trade simplifications, follow-up
 * checks, and draw/repetition loops.
 */
internal object PvTacticalAnalyzer {

    data class PvProfile(
        val isDrawOrRepetition: Boolean,
        val minNetMaterialDeltaCp: Int,
        val queensTradedInPv: Boolean,
        val enemyKingForcedToMove: Boolean,
        val followUpChecks: Int,
        val followUpKingZoneCaptures: Int,
        val immediateRecaptureOnDest: Boolean
    )

    private const val MAX_ANALYZED_PV_PLIES = 6

    fun analyzePv(
        board: Board,
        pvMoves: List<String>,
        rootLegalByUci: Map<String, Move>
    ): PvProfile {
        if (pvMoves.isEmpty()) {
            return PvProfile(
                isDrawOrRepetition = false,
                minNetMaterialDeltaCp = 0,
                queensTradedInPv = false,
                enemyKingForcedToMove = false,
                followUpChecks = 0,
                followUpKingZoneCaptures = 0,
                immediateRecaptureOnDest = false
            )
        }

        val moverSide = board.sideToMove
        val enemySide = moverSide.flip()
        val rootNetMat = materialBalanceCp(board, moverSide)
        val rootHadQueens = hasBothQueens(board)
        val rootEnemyKingSq = board.getPieceLocation(Piece.make(enemySide, PieceType.KING)).firstOrNull()
            ?: Square.NONE

        val seenPlacements = HashSet<String>(pvMoves.size + 1)
        seenPlacements.add(board.fen.substringBefore(' '))

        var isDrawOrRep = false
        var minMatDelta = 0
        var queensTraded = false
        var enemyKingMoved = false
        var followUpChecks = 0
        var followUpKingCaptures = 0
        var immediateRecapture = false
        var firstMoveDest: Square = Square.NONE

        var applied = 0
        try {
            for (idx in pvMoves.indices) {
                val uci = pvMoves[idx].trim().lowercase()
                val move = if (idx == 0) {
                    rootLegalByUci[uci]
                } else {
                    board.legalMoves().firstOrNull { it.toString().lowercase() == uci }
                } ?: break

                val plySide = board.sideToMove
                val preDestPiece = board.getPiece(move.to)
                val enemyKingNow = board.getPieceLocation(Piece.make(enemySide, PieceType.KING)).firstOrNull()
                    ?: rootEnemyKingSq

                if (idx == 0) {
                    firstMoveDest = move.to
                } else if (idx == 1 && plySide == enemySide && move.to == firstMoveDest) {
                    immediateRecapture = true
                }

                if (plySide == enemySide && idx < MAX_ANALYZED_PV_PLIES) {
                    val movedPiece = board.getPiece(move.from)
                    if (movedPiece != null && movedPiece != Piece.NONE && movedPiece.pieceType == PieceType.KING) {
                        val isCastling = abs(move.to.file.ordinal - move.from.file.ordinal) == 2
                        if (!isCastling) {
                            enemyKingMoved = true
                        }
                    }
                }

                board.doMove(move)
                applied++

                if (board.isStaleMate || board.isInsufficientMaterial || board.isDraw) {
                    isDrawOrRep = true
                }
                val placement = board.fen.substringBefore(' ')
                if (!seenPlacements.add(placement)) {
                    isDrawOrRep = true
                }

                if (idx < MAX_ANALYZED_PV_PLIES) {
                    // Sample net material after opponent replies (odd idx) or end of short PV so
                    // mid-exchange captures are measured fairly after recaptures settle.
                    if (plySide == enemySide || idx == pvMoves.lastIndex) {
                        val delta = materialBalanceCp(board, moverSide) - rootNetMat
                        if (delta < minMatDelta) {
                            minMatDelta = delta
                        }
                    }
                    if (rootHadQueens && idx <= 3 && !hasBothQueens(board)) {
                        queensTraded = true
                    }
                    if (idx >= 2 && plySide == moverSide) {
                        if (board.isKingAttacked) {
                            followUpChecks++
                        }
                        if (preDestPiece != Piece.NONE &&
                            enemyKingNow != Square.NONE &&
                            chebyshev(move.to, enemyKingNow) <= 2
                        ) {
                            followUpKingCaptures++
                        }
                    }
                }
            }
        } finally {
            repeat(applied) { board.undoMove() }
        }

        return PvProfile(
            isDrawOrRepetition = isDrawOrRep,
            minNetMaterialDeltaCp = minMatDelta,
            queensTradedInPv = queensTraded,
            enemyKingForcedToMove = enemyKingMoved,
            followUpChecks = followUpChecks,
            followUpKingZoneCaptures = followUpKingCaptures,
            immediateRecaptureOnDest = immediateRecapture
        )
    }

    fun isPvDrawOrRepetition(
        board: Board,
        pvMoves: List<String>,
        rootLegalByUci: Map<String, Move>
    ): Boolean {
        if (pvMoves.isEmpty()) return false
        val seenPlacements = HashSet<String>(pvMoves.size + 1)
        seenPlacements.add(board.fen.substringBefore(' '))
        var applied = 0
        return try {
            for (idx in pvMoves.indices) {
                val uci = pvMoves[idx].trim().lowercase()
                val move = if (idx == 0) {
                    rootLegalByUci[uci]
                } else {
                    board.legalMoves().firstOrNull { it.toString().lowercase() == uci }
                } ?: break
                board.doMove(move)
                applied++
                if (board.isStaleMate || board.isInsufficientMaterial || board.isDraw) return true
                if (!seenPlacements.add(board.fen.substringBefore(' '))) return true
            }
            false
        } finally {
            repeat(applied) { board.undoMove() }
        }
    }

    private fun hasBothQueens(board: Board): Boolean =
        board.getBitboard(Piece.WHITE_QUEEN) != 0L && board.getBitboard(Piece.BLACK_QUEEN) != 0L

    private fun materialBalanceCp(board: Board, perspective: Side): Int {
        val white = sideMaterialCp(board, Side.WHITE)
        val black = sideMaterialCp(board, Side.BLACK)
        return if (perspective == Side.WHITE) white - black else black - white
    }

    private fun sideMaterialCp(board: Board, side: Side): Int {
        val pawns = java.lang.Long.bitCount(board.getBitboard(Piece.make(side, PieceType.PAWN))) * 100
        val knights = java.lang.Long.bitCount(board.getBitboard(Piece.make(side, PieceType.KNIGHT))) * 310
        val bishops = java.lang.Long.bitCount(board.getBitboard(Piece.make(side, PieceType.BISHOP))) * 325
        val rooks = java.lang.Long.bitCount(board.getBitboard(Piece.make(side, PieceType.ROOK))) * 500
        val queens = java.lang.Long.bitCount(board.getBitboard(Piece.make(side, PieceType.QUEEN))) * 950
        return pawns + knights + bishops + rooks + queens
    }

    private fun chebyshev(a: Square, b: Square): Int =
        maxOf(abs(a.file.ordinal - b.file.ordinal), abs(a.rank.ordinal - b.rank.ordinal))
}
