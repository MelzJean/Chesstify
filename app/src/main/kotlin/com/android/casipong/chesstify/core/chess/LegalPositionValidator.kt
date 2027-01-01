package com.android.casipong.chesstify.core.chess

import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PlayerSide
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.PieceType
import com.github.bhlangonijr.chesslib.Rank
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square

/**
 * Validates FEN syntax and chess legality rules via chesslib before any position
 * is dispatched to Stockfish.
 */
object LegalPositionValidator {

    const val STANDARD_START_FEN =
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CANONICAL_SQUARES: Array<Square> = Array(64) { idx ->
        Square.fromValue(BoardSnapshot.squareName(idx / 8, idx % 8).uppercase())
    }
    private val PAWN_BACK_RANKS_MASK: Long = run {
        var mask = 0L
        for (sq in Square.entries) {
            if (sq != Square.NONE && (sq.rank == Rank.RANK_1 || sq.rank == Rank.RANK_8)) {
                mask = mask or sq.bitboard
            }
        }
        mask
    }

    sealed interface ValidationResult {
        data class Valid(
            val normalizedFen: String,
            val snapshot: BoardSnapshot,
            val legalMoveCount: Int = 0,
            val hasLegalPromotion: Boolean = false
        ) : ValidationResult

        data class Invalid(val reason: String) : ValidationResult
    }

    enum class GameStatus {
        ONGOING,
        CHECK,
        CHECKMATE,
        STALEMATE,
        DRAW
    }

    data class PositionStatus(
        val status: GameStatus,
        val kingInCheckSquare: String?,
        val label: String
    )

    fun validate(fen: String): ValidationResult {
        val trimmed = fen.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult.Invalid("FEN string is empty.")
        }

        val fields = trimmed.split(WHITESPACE_REGEX)
        if (fields.size != 6) {
            return ValidationResult.Invalid("FEN must contain 6 space-separated fields.")
        }

        val board = Board()
        try {
            board.loadFromFen(trimmed)
        } catch (e: Exception) {
            return ValidationResult.Invalid("Malformed FEN: ${e.message ?: "parse error"}")
        }

        if (java.lang.Long.bitCount(board.getBitboard(Piece.WHITE_KING)) != 1 ||
            java.lang.Long.bitCount(board.getBitboard(Piece.BLACK_KING)) != 1
        ) {
            return ValidationResult.Invalid(
                "Position must contain exactly 1 White king and 1 Black king."
            )
        }

        val allPawnsBb = board.getBitboard(Piece.WHITE_PAWN) or board.getBitboard(Piece.BLACK_PAWN)
        if ((allPawnsBb and PAWN_BACK_RANKS_MASK) != 0L) {
            for (sq in CANONICAL_SQUARES) {
                if ((sq.bitboard and allPawnsBb and PAWN_BACK_RANKS_MASK) != 0L) {
                    return ValidationResult.Invalid(
                        "Illegal pawn placement on ${sq.name.lowercase()}."
                    )
                }
            }
        }

        val nonMovingSide = board.sideToMove.flip()
        val nonMovingKingSq = board.getPieceLocation(
            Piece.make(nonMovingSide, PieceType.KING)
        ).first()
        if (board.squareAttackedBy(nonMovingKingSq, board.sideToMove) != 0L) {
            return ValidationResult.Invalid(
                "Non-moving side's king cannot already be in check."
            )
        }

        val legalMoves = try {
            board.legalMoves()
        } catch (e: Exception) {
            return ValidationResult.Invalid(
                "Failed legal move verification: ${e.message ?: "illegal board"}"
            )
        }

        val normalizedFen = board.fen
        val snapshot = buildSnapshot(board, normalizedFen)
        val hasPromo = legalMoves.any { it.promotion != null && it.promotion != Piece.NONE }
        return ValidationResult.Valid(
            normalizedFen = normalizedFen,
            snapshot = snapshot,
            legalMoveCount = legalMoves.size,
            hasLegalPromotion = hasPromo
        )
    }

    fun legalMovesFrom(fen: String, fromSquare: String): List<String> {
        val board = loadBoardOrNull(fen) ?: return emptyList()
        val fromLower = fromSquare.lowercase()
        return board.legalMoves()
            .map { it.toString().lowercase() }
            .filter { it.startsWith(fromLower) && it.length >= 4 }
    }

    fun firstLegalMove(fen: String): String? {
        val board = loadBoardOrNull(fen) ?: return null
        return board.legalMoves().firstOrNull()?.toString()?.lowercase()
    }

    fun applyUciMove(fen: String, uciMove: String): ValidationResult {
        val board = loadBoardOrNull(fen)
            ?: return ValidationResult.Invalid("Cannot apply move to invalid FEN.")
        val targetUci = uciMove.trim().lowercase()
        val matchedMove = board.legalMoves().firstOrNull {
            it.toString().lowercase() == targetUci
        } ?: return ValidationResult.Invalid("Illegal move: $uciMove")

        board.doMove(matchedMove)
        return validate(board.fen)
    }

    fun analyzeStatus(fen: String): PositionStatus {
        val board = loadBoardOrNull(fen)
            ?: return PositionStatus(GameStatus.ONGOING, null, "Invalid position")
        val sideName = if (board.sideToMove == Side.WHITE) "White" else "Black"
        val inCheck = board.isKingAttacked
        val kingSq = if (inCheck) {
            board.getPieceLocation(Piece.make(board.sideToMove, PieceType.KING))
                .firstOrNull()?.name?.lowercase()
        } else {
            null
        }

        return when {
            board.isMated -> PositionStatus(
                status = GameStatus.CHECKMATE,
                kingInCheckSquare = kingSq,
                label = "Checkmate — ${if (board.sideToMove == Side.WHITE) "Black" else "White"} wins"
            )
            board.isStaleMate -> PositionStatus(
                status = GameStatus.STALEMATE,
                kingInCheckSquare = null,
                label = "Stalemate — Draw"
            )
            board.isDraw -> PositionStatus(
                status = GameStatus.DRAW,
                kingInCheckSquare = kingSq,
                label = "Draw"
            )
            inCheck -> PositionStatus(
                status = GameStatus.CHECK,
                kingInCheckSquare = kingSq,
                label = "$sideName to move (Check)"
            )
            else -> PositionStatus(
                status = GameStatus.ONGOING,
                kingInCheckSquare = null,
                label = "$sideName to move"
            )
        }
    }

    fun createStartingSnapshot(): BoardSnapshot {
        return when (val res = validate(STANDARD_START_FEN)) {
            is ValidationResult.Valid -> res.snapshot
            is ValidationResult.Invalid -> error("Standard start FEN failed validation: ${res.reason}")
        }
    }

    private fun loadBoardOrNull(fen: String): Board? {
        return try {
            Board().apply { loadFromFen(fen.trim()) }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildSnapshot(board: Board, normalizedFen: String): BoardSnapshot {
        val fields = normalizedFen.split(" ")
        val matrix = List(8) { row ->
            val rowBase = row * 8
            List(8) { col ->
                mapPiece(board.getPiece(CANONICAL_SQUARES[rowBase + col]))
            }
        }
        val sideToMove = if (board.sideToMove == Side.WHITE) PlayerSide.WHITE else PlayerSide.BLACK
        return BoardSnapshot(
            board = matrix,
            sideToMove = sideToMove,
            castlingRights = fields.getOrElse(2) { "-" },
            enPassantSquare = fields.getOrElse(3) { "-" },
            halfMoveClock = fields.getOrElse(4) { "0" }.toIntOrNull() ?: 0,
            fullMoveNumber = fields.getOrElse(5) { "1" }.toIntOrNull() ?: 1,
            fen = normalizedFen
        )
    }

    private fun mapPiece(piece: Piece): ChessPiece? = when (piece) {
        Piece.WHITE_PAWN -> ChessPiece.WHITE_PAWN
        Piece.WHITE_KNIGHT -> ChessPiece.WHITE_KNIGHT
        Piece.WHITE_BISHOP -> ChessPiece.WHITE_BISHOP
        Piece.WHITE_ROOK -> ChessPiece.WHITE_ROOK
        Piece.WHITE_QUEEN -> ChessPiece.WHITE_QUEEN
        Piece.WHITE_KING -> ChessPiece.WHITE_KING
        Piece.BLACK_PAWN -> ChessPiece.BLACK_PAWN
        Piece.BLACK_KNIGHT -> ChessPiece.BLACK_KNIGHT
        Piece.BLACK_BISHOP -> ChessPiece.BLACK_BISHOP
        Piece.BLACK_ROOK -> ChessPiece.BLACK_ROOK
        Piece.BLACK_QUEEN -> ChessPiece.BLACK_QUEEN
        Piece.BLACK_KING -> ChessPiece.BLACK_KING
        Piece.NONE -> null
    }
}
