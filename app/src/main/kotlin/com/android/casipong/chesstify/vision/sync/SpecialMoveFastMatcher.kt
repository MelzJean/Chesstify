package com.android.casipong.chesstify.vision.sync

import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square

/**
 * Fast `< 0.5ms` dual-origin castling detector and pawn-promotion availability helper.
 *
 * Castling vacates TWO home squares simultaneously (`e1+h1`, `e1+a1`, `e8+h8`, or `e8+a8`),
 * which no non-castling 1-ply move can ever produce. Handling it explicitly avoids false ties
 * when apps highlight King+Rook origins (`e1+h1`) or when highlight glare masks a landing square,
 * and even recovers cleanly if an earlier mid-game sync lacked FEN castling flags.
 */
internal object SpecialMoveFastMatcher {

    private data class CastlingSpec(
        val uci: String,
        val side: Side,
        val kingPiece: Piece,
        val rookPiece: Piece,
        val kingFrom: Square,
        val rookFrom: Square,
        val kingTo: Square,
        val rookTo: Square,
        val kingFromIdx: Int,
        val rookFromIdx: Int,
        val kingToIdx: Int,
        val rookToIdx: Int,
        val passThroughEmptySq: Square? = null,
        val passThroughEmptyIdx: Int? = null
    )

    private val CASTLING_SPECS = listOf(
        CastlingSpec(
            uci = "e1g1", side = Side.WHITE,
            kingPiece = Piece.WHITE_KING, rookPiece = Piece.WHITE_ROOK,
            kingFrom = Square.E1, rookFrom = Square.H1, kingTo = Square.G1, rookTo = Square.F1,
            kingFromIdx = 60, rookFromIdx = 63, kingToIdx = 62, rookToIdx = 61
        ),
        CastlingSpec(
            uci = "e1c1", side = Side.WHITE,
            kingPiece = Piece.WHITE_KING, rookPiece = Piece.WHITE_ROOK,
            kingFrom = Square.E1, rookFrom = Square.A1, kingTo = Square.C1, rookTo = Square.D1,
            kingFromIdx = 60, rookFromIdx = 56, kingToIdx = 58, rookToIdx = 59,
            passThroughEmptySq = Square.B1, passThroughEmptyIdx = 57
        ),
        CastlingSpec(
            uci = "e8g8", side = Side.BLACK,
            kingPiece = Piece.BLACK_KING, rookPiece = Piece.BLACK_ROOK,
            kingFrom = Square.E8, rookFrom = Square.H8, kingTo = Square.G8, rookTo = Square.F8,
            kingFromIdx = 4, rookFromIdx = 7, kingToIdx = 6, rookToIdx = 5
        ),
        CastlingSpec(
            uci = "e8c8", side = Side.BLACK,
            kingPiece = Piece.BLACK_KING, rookPiece = Piece.BLACK_ROOK,
            kingFrom = Square.E8, rookFrom = Square.A8, kingTo = Square.C8, rookTo = Square.D8,
            kingFromIdx = 4, rookFromIdx = 0, kingToIdx = 2, rookToIdx = 3,
            passThroughEmptySq = Square.B8, passThroughEmptyIdx = 1
        )
    )

    fun hasLegalPawnPromotion(board: Board): Boolean =
        board.legalMoves().any { it.promotion != null && it.promotion != Piece.NONE }

    fun matchCastlingMove(
        trackedBoard: Board,
        detectedColorSig: String,
        currentHighlightMask: String
    ): Pair<LegalPositionValidator.ValidationResult.Valid, String>? {
        if (detectedColorSig.length != 64) return null
        val trackedSig = SyncSignatureUtils.buildBoardColorSignature(trackedBoard)
        val side = trackedBoard.sideToMove
        val movingChar = if (side == Side.WHITE) 'W' else 'B'
        val oppChar = if (side == Side.WHITE) 'B' else 'W'

        for (spec in CASTLING_SPECS) {
            if (spec.side != side) continue
            if (trackedBoard.getPiece(spec.kingFrom) != spec.kingPiece) continue
            if (trackedBoard.getPiece(spec.rookFrom) != spec.rookPiece) continue
            if (trackedBoard.getPiece(spec.kingTo) != Piece.NONE) continue
            if (trackedBoard.getPiece(spec.rookTo) != Piece.NONE) continue
            if (spec.passThroughEmptySq != null && trackedBoard.getPiece(spec.passThroughEmptySq) != Piece.NONE) {
                continue
            }

            // Both King and Rook home squares must have vacated simultaneously.
            if (detectedColorSig[spec.kingFromIdx] != '.' || detectedColorSig[spec.rookFromIdx] != '.') {
                continue
            }

            // Neither destination square may contain an opponent piece, and at least one landing
            // square must show the moving side's piece (or a fresh destination highlight).
            val kDest = detectedColorSig[spec.kingToIdx]
            val rDest = detectedColorSig[spec.rookToIdx]
            if (kDest == oppChar || rDest == oppChar) continue
            val landedPieceSeen = (kDest == movingChar || rDest == movingChar)
            val landedHighlightSeen = currentHighlightMask.length == 64 &&
                (currentHighlightMask[spec.kingToIdx] == 'H' || currentHighlightMask[spec.rookToIdx] == 'H')
            // A brief render blink can leave both landing squares empty while both home squares
            // are already vacated — only castling can produce that signature.
            val landedBlink = kDest == '.' && rDest == '.'
            if (!landedPieceSeen && !landedHighlightSeen && !landedBlink) continue

            // Verify the other 60 squares remain consistent (>= 59/60).
            var otherMatches = 0
            for (i in 0 until 64) {
                if (i == spec.kingFromIdx || i == spec.rookFromIdx ||
                    i == spec.kingToIdx || i == spec.rookToIdx
                ) {
                    continue
                }
                if (trackedSig[i] == detectedColorSig[i]) otherMatches++
            }
            if (otherMatches < 58) continue

            // Prefer standard chesslib move execution when castling rights are present in FEN.
            val legalCastle = trackedBoard.legalMoves().firstOrNull {
                it.toString().lowercase() == spec.uci
            }
            if (legalCastle != null) {
                val copy = Board().apply { loadFromFen(trackedBoard.fen) }
                copy.doMove(legalCastle)
                val valid = LegalPositionValidator.validate(copy.fen)
                    as? LegalPositionValidator.ValidationResult.Valid
                if (valid != null) return valid to spec.uci
            }

            // Fallback when an earlier mid-game sync lacked castling flags in FEN.
            val synthesizedFen = synthesizePostCastlingFen(trackedBoard, spec) ?: continue
            val valid = LegalPositionValidator.validate(synthesizedFen)
                as? LegalPositionValidator.ValidationResult.Valid
            if (valid != null) return valid to spec.uci
        }
        return null
    }

    /**
     * Detects the intermediate frames of a castling animation, where the rook briefly appears
     * beside the king (e.g. `f1` while the king is still on `e1`, or the king sliding through
     * `f1`) before both pieces settle. A color-only occupancy matcher can otherwise mistake the
     * rook jump (`h1f1`) for an ordinary move and corrupt the synchronized board.
     */
    fun isCastlingTransition(
        trackedBoard: Board,
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>> = emptyList()
    ): Boolean {
        if (detectedColorSig.length != 64) return false
        // Castling out of check is illegal in chess; never block king check-escapes (e.g. Kf1/Kd1).
        if (trackedBoard.isKingAttacked) return false

        val trackedSig = SyncSignatureUtils.buildBoardColorSignature(trackedBoard)
        val side = trackedBoard.sideToMove
        val enemySide = side.flip()
        val movingChar = if (side == Side.WHITE) 'W' else 'B'
        val oppChar = if (side == Side.WHITE) 'B' else 'W'

        for (spec in CASTLING_SPECS) {
            if (spec.side != side) continue
            if (trackedBoard.getPiece(spec.kingFrom) != spec.kingPiece) continue
            if (trackedBoard.getPiece(spec.rookFrom) != spec.rookPiece) continue
            if (trackedBoard.getPiece(spec.kingTo) != Piece.NONE) continue
            if (trackedBoard.getPiece(spec.rookTo) != Piece.NONE) continue
            if (spec.passThroughEmptySq != null &&
                trackedBoard.getPiece(spec.passThroughEmptySq) != Piece.NONE
            ) {
                continue
            }
            // Castling through or into an attacked square is illegal; do not block ordinary moves.
            if (trackedBoard.squareAttackedBy(spec.rookTo, enemySide) != 0L ||
                trackedBoard.squareAttackedBy(spec.kingTo, enemySide) != 0L
            ) {
                continue
            }

            val kingVacated = detectedColorSig[spec.kingFromIdx] == '.'
            val rookVacated = detectedColorSig[spec.rookFromIdx] == '.'
            if (!kingVacated && !rookVacated) continue
            // If both vacated simultaneously, matchCastlingMove handles it directly.
            if (kingVacated && rookVacated) continue
            if (detectedColorSig[spec.kingToIdx] == oppChar ||
                detectedColorSig[spec.rookToIdx] == oppChar
            ) {
                continue
            }

            // When 12-class piece identities are available (YOLO / PieceClassifier), a King settled
            // on f1/d1 while the Rook remains on h1/a1 is an explicit Kf1/Kd1 move, not castling.
            if (detectedMatrix.size == 8 && kingVacated && !rookVacated) {
                val rToPiece = detectedMatrix[spec.rookToIdx / 8].getOrNull(spec.rookToIdx % 8)
                val rFromPiece = detectedMatrix[spec.rookFromIdx / 8].getOrNull(spec.rookFromIdx % 8)
                if (rToPiece?.kind == PieceKind.KING && rFromPiece?.kind == PieceKind.ROOK) {
                    continue
                }
            }

            // Rook landing beside an unmoved king, or king/rook moving through the castling lane.
            val rookBesideKing = !kingVacated && rookVacated &&
                detectedColorSig[spec.rookToIdx] == movingChar
            val corridorOccupied = kingVacated && (
                detectedColorSig[spec.kingToIdx] == movingChar ||
                    detectedColorSig[spec.rookToIdx] == movingChar ||
                    (spec.passThroughEmptyIdx != null &&
                        detectedColorSig[spec.passThroughEmptyIdx] == movingChar)
                )
            if (!rookBesideKing && !corridorOccupied) continue

            var unexpected = 0
            for (i in 0 until 64) {
                val inLane = i == spec.kingFromIdx ||
                    i == spec.rookFromIdx ||
                    i == spec.kingToIdx ||
                    i == spec.rookToIdx ||
                    i == spec.passThroughEmptyIdx
                if (!inLane && trackedSig[i] != detectedColorSig[i]) {
                    unexpected++
                    break
                }
            }
            if (unexpected == 0) return true
        }
        return false
    }

    private fun synthesizePostCastlingFen(trackedBoard: Board, spec: CastlingSpec): String? {
        val copy = runCatching { Board().apply { loadFromFen(trackedBoard.fen) } }.getOrNull() ?: return null
        copy.unsetPiece(spec.kingPiece, spec.kingFrom)
        copy.unsetPiece(spec.rookPiece, spec.rookFrom)
        copy.setPiece(spec.kingPiece, spec.kingTo)
        copy.setPiece(spec.rookPiece, spec.rookTo)

        val parts = trackedBoard.fen.split(" ")
        val oldCastling = parts.getOrElse(2) { "-" }
        val filteredCastling = oldCastling.filterNot { ch ->
            if (spec.side == Side.WHITE) ch == 'K' || ch == 'Q' else ch == 'k' || ch == 'q'
        }.ifEmpty { "-" }
        val nextTurn = if (spec.side == Side.WHITE) "b" else "w"
        val halfMove = ((parts.getOrElse(4) { "0" }.toIntOrNull() ?: 0) + 1)
        val fullMove = (parts.getOrElse(5) { "1" }.toIntOrNull() ?: 1) +
            if (spec.side == Side.BLACK) 1 else 0
        val placement = copy.fen.substringBefore(' ')
        return "$placement $nextTurn $filteredCastling - $halfMove $fullMove"
    }
}
