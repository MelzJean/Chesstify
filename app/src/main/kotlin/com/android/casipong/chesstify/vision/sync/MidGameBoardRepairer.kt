package com.android.casipong.chesstify.vision.sync

import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide

/**
 * Validates a 12-class mid-game board grid via [LegalPositionValidator] and repairs up to two
 * misclassified sliding pieces when a false bishop/rook/queen read creates an illegal check.
 */
internal object MidGameBoardRepairer {

    private const val ILLEGAL_CHECK_REASON_FRAGMENT = "cannot already be in check"

    fun validateOrRepair(
        boardMatrix: List<List<ChessPiece?>>,
        preferredTurn: PlayerSide
    ): LegalPositionValidator.ValidationResult.Valid? {
        val castling = inferPlausibleCastlingRights(boardMatrix)
        val sides = listOf(preferredTurn, preferredTurn.opposite())

        var illegalCheckDetected = false
        for (side in sides) {
            val fen = "${buildPlacementString(boardMatrix)} ${side.fenToken} $castling - 0 1"
            val result = LegalPositionValidator.validate(fen)
            if (result is LegalPositionValidator.ValidationResult.Valid) return result
            if (result is LegalPositionValidator.ValidationResult.Invalid &&
                result.reason.contains(ILLEGAL_CHECK_REASON_FRAGMENT)
            ) {
                illegalCheckDetected = true
            }
        }

        if (!illegalCheckDetected) return null

        for (side in sides) {
            repairSinglePiece(boardMatrix, side, castling)?.let { return it }
        }
        for (side in sides) {
            repairTwoAttackers(boardMatrix, side, castling)?.let { return it }
        }
        return null
    }

    fun inferPlausibleCastlingRights(board: List<List<ChessPiece?>>): String {
        val sb = StringBuilder(4)
        val whiteKingHome = board[7][4] == ChessPiece.WHITE_KING
        if (whiteKingHome && board[7][7] == ChessPiece.WHITE_ROOK) sb.append('K')
        if (whiteKingHome && board[7][0] == ChessPiece.WHITE_ROOK) sb.append('Q')

        val blackKingHome = board[0][4] == ChessPiece.BLACK_KING
        if (blackKingHome && board[0][7] == ChessPiece.BLACK_ROOK) sb.append('k')
        if (blackKingHome && board[0][0] == ChessPiece.BLACK_ROOK) sb.append('q')

        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun repairSinglePiece(
        boardMatrix: List<List<ChessPiece?>>,
        sideToMove: PlayerSide,
        castling: String
    ): LegalPositionValidator.ValidationResult.Valid? {
        for (r in 0..7) {
            for (c in 0..7) {
                val piece = boardMatrix[r][c] ?: continue
                if (piece.side != sideToMove || piece.kind == PieceKind.KING || piece.kind == PieceKind.PAWN) continue
                val replacements = if (r in 1..6) {
                    listOf(PieceKind.PAWN, PieceKind.KNIGHT, PieceKind.ROOK, PieceKind.BISHOP)
                } else {
                    listOf(PieceKind.KNIGHT, PieceKind.ROOK, PieceKind.BISHOP)
                }
                for (rep in replacements) {
                    if (rep == piece.kind) continue
                    val candidate = replaceCell(boardMatrix, r, c, piece.side, rep) ?: continue
                    val fen = "${buildPlacementString(candidate)} ${sideToMove.fenToken} $castling - 0 1"
                    val valid = LegalPositionValidator.validate(fen)
                    if (valid is LegalPositionValidator.ValidationResult.Valid) return valid
                }
            }
        }
        return null
    }

    private fun repairTwoAttackers(
        boardMatrix: List<List<ChessPiece?>>,
        sideToMove: PlayerSide,
        castling: String
    ): LegalPositionValidator.ValidationResult.Valid? {
        val sliderCoords = ArrayList<Pair<Int, Int>>(16)
        for (r in 0..7) {
            for (c in 0..7) {
                val piece = boardMatrix[r][c] ?: continue
                if (piece.kind == PieceKind.QUEEN || piece.kind == PieceKind.ROOK || piece.kind == PieceKind.BISHOP) {
                    sliderCoords.add(r to c)
                }
            }
        }
        for (i in sliderCoords.indices) {
            val (r1, c1) = sliderCoords[i]
            val p1 = boardMatrix[r1][c1] ?: continue
            val rep1 = if (r1 in 1..6) PieceKind.PAWN else PieceKind.KNIGHT
            val step1 = replaceCell(boardMatrix, r1, c1, p1.side, rep1) ?: continue
            for (j in i + 1 until sliderCoords.size) {
                val (r2, c2) = sliderCoords[j]
                val p2 = step1[r2][c2] ?: continue
                val rep2 = if (r2 in 1..6) PieceKind.PAWN else PieceKind.KNIGHT
                val step2 = replaceCell(step1, r2, c2, p2.side, rep2) ?: continue
                val fen = "${buildPlacementString(step2)} ${sideToMove.fenToken} $castling - 0 1"
                val valid = LegalPositionValidator.validate(fen)
                if (valid is LegalPositionValidator.ValidationResult.Valid) return valid
            }
        }
        return null
    }

    private fun replaceCell(
        boardMatrix: List<List<ChessPiece?>>,
        targetR: Int,
        targetC: Int,
        side: PlayerSide,
        kind: PieceKind
    ): List<List<ChessPiece?>>? {
        val ch = if (side == PlayerSide.WHITE) kind.uppercaseChar else kind.uppercaseChar.lowercaseChar()
        val replacement = ChessPiece.fromFenChar(ch) ?: return null
        return boardMatrix.mapIndexed { rr, row ->
            if (rr != targetR) row else row.mapIndexed { cc, cell -> if (cc == targetC) replacement else cell }
        }
    }

    private fun buildPlacementString(board: List<List<ChessPiece?>>): String {
        val sb = StringBuilder(64)
        for (row in 0..7) {
            if (row > 0) sb.append('/')
            var empty = 0
            for (col in 0..7) {
                val p = board[row][col]
                if (p == null) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(p.fenChar)
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return sb.toString()
    }
}
