package com.android.casipong.chesstify.engine

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.PieceType
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlin.math.abs

/**
 * Grandmaster-style attacking heuristic scorer used by [AggressiveMoveSelector] to rank
 * Stockfish `MultiPV` contenders by king-hunt pressure, Stockfish-verified sacrifices,
 * opposite-side castling, pawn storms, X-ray batteries, and anti-simplification tension.
 */
internal object AttackHeuristics {

    private const val BONUS_SOUND_PIECE_SACRIFICE_CP = 48
    private const val BONUS_SOUND_PAWN_SACRIFICE_CP = 26
    private const val BONUS_PROMOTION_CP = 30
    private const val BONUS_FORCING_CHECK_CP = 22
    private const val BONUS_DISPLACING_CHECK_EXTRA_CP = 14
    private const val BONUS_RECAPTURED_CHECK_CP = 8
    private const val BONUS_OPPOSITE_CASTLING_CP = 26
    private const val BONUS_SAME_SIDE_CASTLING_CP = 6
    private const val BONUS_CAPTURE_KING_ZONE_CP = 22
    private const val BONUS_WINNING_CAPTURE_CP = 14
    private const val BONUS_OPENING_KING_FILE_CAPTURE_CP = 15
    private const val BONUS_PAWN_STORM_RANK4_CP = 14
    private const val BONUS_PAWN_STORM_RANK5_CP = 20
    private const val BONUS_PAWN_STORM_RANK6_CP = 28
    private const val BONUS_CENTRAL_PAWN_BREAK_CP = 9
    private const val BONUS_ENEMY_CAMP_INVASION_CP = 4
    private const val BONUS_NEW_KING_RING_HIT_CP = 9
    private const val BONUS_MULTI_ATTACKER_CONVERGENCE_CP = 15
    private const val BONUS_KING_LINE_AIM_CP = 12
    private const val BONUS_HIGH_VALUE_THREAT_CP = 11
    private const val BONUS_ENEMY_KING_DISPLACED_PV_CP = 18
    private const val BONUS_PV_FOLLOWUP_CHECK_CP = 10
    private const val BONUS_PV_KING_CAPTURE_CP = 8

    private const val PENALTY_QUEEN_TRADE_CP = 36
    private const val PENALTY_EQUAL_TRADE_CP = 14
    private const val PENALTY_PASSIVE_RETREAT_CP = 14
    private const val QUEEN_TRADE_SKIP_WIN_CP = 360
    private const val EQUAL_TRADE_SKIP_WIN_CP = 260
    private const val MAX_ATTACK_SCORE_CAP_CP = 95
    private const val MIN_ATTACK_SCORE_FLOOR_CP = -48

    fun computeAttackScore(
        board: Board,
        move: Move,
        pvProfile: PvTacticalAnalyzer.PvProfile,
        bestContenderMaterialDeltaCp: Int,
        baseCp: Int
    ): Int {
        val moverSide = board.sideToMove
        val enemySide = moverSide.flip()
        val ourKingSq = board.getPieceLocation(Piece.make(moverSide, PieceType.KING)).firstOrNull()
            ?: Square.NONE
        val enemyKingSq = board.getPieceLocation(Piece.make(enemySide, PieceType.KING)).firstOrNull()
            ?: Square.NONE

        val preKingZoneAttackers = countDistinctKingZoneAttackers(board, moverSide, enemyKingSq)
        val movedPiece = board.getPiece(move.from)
        if (movedPiece == null || movedPiece == Piece.NONE) return 0
        val capturedPiece = board.getPiece(move.to) ?: Piece.NONE
        val isEnPassant = movedPiece.pieceType == PieceType.PAWN &&
            move.from.file != move.to.file &&
            capturedPiece == Piece.NONE
        val isCapture = capturedPiece != Piece.NONE || isEnPassant
        val isPromotion = move.promotion != null && move.promotion != Piece.NONE
        val isCastling = movedPiece.pieceType == PieceType.KING &&
            abs(move.to.file.ordinal - move.from.file.ordinal) == 2

        var score = 0
        if (isPromotion) score += BONUS_PROMOTION_CP

        // 1. Voluntary Stockfish-verified sacrifice: another sound candidate keeps material, yet
        // this line intentionally invests a pawn/exchange/piece for verified NNUE compensation.
        val voluntarySacrificeCp = bestContenderMaterialDeltaCp - pvProfile.minNetMaterialDeltaCp
        when {
            voluntarySacrificeCp >= 175 -> score += BONUS_SOUND_PIECE_SACRIFICE_CP
            voluntarySacrificeCp >= 85 -> score += BONUS_SOUND_PAWN_SACRIFICE_CP
        }

        // 2. Opposite-side castling ignites mutual king-hunt attacks.
        if (isCastling) {
            val ourCastledFile = move.to.file.ordinal
            val oppositeWings = enemyKingSq != Square.NONE &&
                ((ourCastledFile <= 3 && enemyKingSq.file.ordinal >= 5) ||
                    (ourCastledFile >= 5 && enemyKingSq.file.ordinal <= 3))
            score += if (oppositeWings) BONUS_OPPOSITE_CASTLING_CP else BONUS_SAME_SIDE_CASTLING_CP
        }

        // 3. Captures: reward king-shield destruction & material wins; penalize sterile trades.
        val movedVal = pieceValue(movedPiece.pieceType)
        val capturedVal = when {
            isEnPassant -> 1
            capturedPiece != Piece.NONE -> pieceValue(capturedPiece.pieceType)
            else -> 0
        }
        val nearEnemyKing = enemyKingSq != Square.NONE && chebyshevDistance(move.to, enemyKingSq) <= 2

        if (isCapture) {
            val isDirectQueenTrade = movedPiece.pieceType == PieceType.QUEEN &&
                capturedPiece != Piece.NONE &&
                capturedPiece.pieceType == PieceType.QUEEN
            val isEqualPieceTrade = movedVal in 3..5 &&
                movedVal == capturedVal &&
                !nearEnemyKing &&
                pvProfile.immediateRecaptureOnDest
            when {
                isDirectQueenTrade && baseCp < QUEEN_TRADE_SKIP_WIN_CP ->
                    score -= PENALTY_QUEEN_TRADE_CP
                isEqualPieceTrade && baseCp < EQUAL_TRADE_SKIP_WIN_CP ->
                    score -= PENALTY_EQUAL_TRADE_CP
                nearEnemyKing -> score += BONUS_CAPTURE_KING_ZONE_CP
                capturedVal > movedVal -> score += BONUS_WINNING_CAPTURE_CP
                movedPiece.pieceType == PieceType.PAWN &&
                    enemyKingSq != Square.NONE &&
                    abs(move.from.file.ordinal - enemyKingSq.file.ordinal) <= 1 ->
                    score += BONUS_OPENING_KING_FILE_CAPTURE_CP
                else -> score += 6
            }
        } else if (pvProfile.queensTradedInPv && baseCp < QUEEN_TRADE_SKIP_WIN_CP) {
            score -= (PENALTY_QUEEN_TRADE_CP * 2) / 3
        }

        // 4. Pawn storms (starting from 4th rank: g4/h4/f4 or g5/h5/f5!), central breaks, invasions.
        val relativeDestRank = if (moverSide == Side.WHITE) move.to.rank.ordinal else 7 - move.to.rank.ordinal
        val relativeFromRank = if (moverSide == Side.WHITE) move.from.rank.ordinal else 7 - move.from.rank.ordinal
        val advancesForward = relativeDestRank > relativeFromRank

        if (movedPiece.pieceType == PieceType.PAWN && advancesForward) {
            val aimedAtEnemyKingFlank = enemyKingSq != Square.NONE &&
                abs(move.to.file.ordinal - enemyKingSq.file.ordinal) <= 2 &&
                (ourKingSq == Square.NONE || abs(ourKingSq.file.ordinal - move.to.file.ordinal) >= 2)
            if (aimedAtEnemyKingFlank) {
                score += when {
                    relativeDestRank >= 5 -> BONUS_PAWN_STORM_RANK6_CP
                    relativeDestRank == 4 -> BONUS_PAWN_STORM_RANK5_CP
                    relativeDestRank == 3 -> BONUS_PAWN_STORM_RANK4_CP
                    else -> 4
                }
            } else if (move.to.file.ordinal in 2..5 && relativeDestRank >= 3) {
                score += BONUS_CENTRAL_PAWN_BREAK_CP
            }
        } else if (movedPiece.pieceType != PieceType.KING && !isCastling) {
            if (advancesForward && relativeDestRank >= 4) {
                score += ((relativeDestRank - 3) * BONUS_ENEMY_CAMP_INVASION_CP).coerceAtMost(12)
            }
        }

        // 5. Post-move board inspection: checks, king-ring convergence, X-ray lines, threats.
        var givesCheck = false
        var createsHigherThreat = false
        var postKingZoneAttackers = preKingZoneAttackers
        var directKingRingHits = 0
        var aimsLineAtKing = false

        board.doMove(move)
        try {
            givesCheck = board.isKingAttacked
            val effectiveType: PieceType? = if (isPromotion) {
                move.promotion?.pieceType ?: movedPiece.pieceType
            } else {
                movedPiece.pieceType
            }
            val postPressure = evaluatePostMovePressure(
                board = board,
                destSq = move.to,
                effectiveType = effectiveType,
                movedValue = pieceValue(effectiveType),
                moverSide = moverSide,
                enemySide = enemySide,
                enemyKingSq = enemyKingSq
            )
            directKingRingHits = postPressure.directKingRingHits
            createsHigherThreat = postPressure.threatensHigherOrUndefended
            aimsLineAtKing = postPressure.aimsSliderAtEnemyKing
            postKingZoneAttackers = countDistinctKingZoneAttackers(board, moverSide, enemyKingSq)
        } finally {
            board.undoMove()
        }

        if (givesCheck) {
            score += when {
                pvProfile.enemyKingForcedToMove -> BONUS_FORCING_CHECK_CP + BONUS_DISPLACING_CHECK_EXTRA_CP
                pvProfile.immediateRecaptureOnDest && voluntarySacrificeCp < 85 -> BONUS_RECAPTURED_CHECK_CP
                else -> BONUS_FORCING_CHECK_CP
            }
        }

        val addedAttackers = (postKingZoneAttackers - preKingZoneAttackers).coerceAtLeast(0)
        score += (maxOf(directKingRingHits, addedAttackers) * BONUS_NEW_KING_RING_HIT_CP).coerceAtMost(27)
        if (postKingZoneAttackers >= 3 && (addedAttackers > 0 || directKingRingHits > 0)) {
            score += BONUS_MULTI_ATTACKER_CONVERGENCE_CP
        }
        if (aimsLineAtKing) score += BONUS_KING_LINE_AIM_CP
        if (createsHigherThreat) score += BONUS_HIGH_VALUE_THREAT_CP

        // Penalize passive backward piece retreats into our back two ranks when non-forcing.
        if (!givesCheck && !isCapture && movedPiece.pieceType != PieceType.PAWN &&
            movedPiece.pieceType != PieceType.KING &&
            relativeDestRank < relativeFromRank && relativeDestRank <= 1 &&
            !createsHigherThreat && !aimsLineAtKing
        ) {
            score -= PENALTY_PASSIVE_RETREAT_CP
        }

        // 6. Multi-ply PV follow-up pressure.
        if (!givesCheck && pvProfile.enemyKingForcedToMove) {
            score += BONUS_ENEMY_KING_DISPLACED_PV_CP
        }
        score += (pvProfile.followUpChecks * BONUS_PV_FOLLOWUP_CHECK_CP +
            pvProfile.followUpKingZoneCaptures * BONUS_PV_KING_CAPTURE_CP).coerceAtMost(26)

        return score.coerceIn(MIN_ATTACK_SCORE_FLOOR_CP, MAX_ATTACK_SCORE_CAP_CP)
    }

    private data class PostMovePressure(
        val directKingRingHits: Int,
        val threatensHigherOrUndefended: Boolean,
        val aimsSliderAtEnemyKing: Boolean
    )

    private fun evaluatePostMovePressure(
        board: Board,
        destSq: Square,
        effectiveType: PieceType?,
        movedValue: Int,
        moverSide: Side,
        enemySide: Side,
        enemyKingSq: Square
    ): PostMovePressure {
        var ringHits = 0
        var threatens = false
        var aimsLine = false
        val moverBit = destSq.bitboard

        if (enemyKingSq != Square.NONE) {
            val kf = enemyKingSq.file.ordinal
            val kr = enemyKingSq.rank.ordinal
            for (df in -1..1) {
                for (dr in -1..1) {
                    if (df == 0 && dr == 0) continue
                    val f = kf + df
                    val r = kr + dr
                    if (f !in 0..7 || r !in 0..7) continue
                    val ringSq = Square.squareAt(r * 8 + f)
                    if ((board.squareAttackedBy(ringSq, moverSide) and moverBit) != 0L) {
                        ringHits++
                    }
                }
            }
            val df = abs(destSq.file.ordinal - kf)
            val dr = abs(destSq.rank.ordinal - kr)
            aimsLine = when (effectiveType) {
                PieceType.QUEEN -> df == 0 || dr == 0 || df == dr
                PieceType.ROOK -> df <= 1 || dr == 0
                PieceType.BISHOP -> abs(df - dr) <= 1 && (df + dr) >= 2
                else -> false
            }
        }

        if (movedValue in 1..9) {
            for (sq in Square.entries) {
                if (sq == Square.NONE) continue
                val target = board.getPiece(sq)
                if (target == Piece.NONE || target.pieceSide != enemySide || target.pieceType == PieceType.KING) {
                    continue
                }
                if ((board.squareAttackedBy(sq, moverSide) and moverBit) != 0L) {
                    val targetVal = pieceValue(target.pieceType)
                    val defended = board.squareAttackedBy(sq, enemySide) != 0L
                    if (targetVal > movedValue || (!defended && targetVal >= 3)) {
                        threatens = true
                        break
                    }
                }
            }
        }
        return PostMovePressure(ringHits, threatens, aimsLine)
    }

    private fun countDistinctKingZoneAttackers(board: Board, attackerSide: Side, enemyKingSq: Square): Int {
        if (enemyKingSq == Square.NONE) return 0
        var attackersMask = 0L
        val kf = enemyKingSq.file.ordinal
        val kr = enemyKingSq.rank.ordinal
        for (df in -1..1) {
            for (dr in -1..1) {
                val f = kf + df
                val r = kr + dr
                if (f !in 0..7 || r !in 0..7) continue
                attackersMask = attackersMask or board.squareAttackedBy(Square.squareAt(r * 8 + f), attackerSide)
            }
        }
        return java.lang.Long.bitCount(attackersMask)
    }

    private fun chebyshevDistance(a: Square, b: Square): Int =
        maxOf(abs(a.file.ordinal - b.file.ordinal), abs(a.rank.ordinal - b.rank.ordinal))

    private fun pieceValue(type: PieceType?): Int = when (type) {
        PieceType.PAWN -> 1
        PieceType.KNIGHT, PieceType.BISHOP -> 3
        PieceType.ROOK -> 5
        PieceType.QUEEN -> 9
        PieceType.KING -> 100
        PieceType.NONE, null -> 0
    }
}
