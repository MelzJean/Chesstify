package com.android.casipong.chesstify.core.model

import androidx.compose.runtime.Immutable

enum class PieceKind(val uppercaseChar: Char) {
    PAWN('P'),
    KNIGHT('N'),
    BISHOP('B'),
    ROOK('R'),
    QUEEN('Q'),
    KING('K')
}

enum class ChessPiece(
    val fenChar: Char,
    val side: PlayerSide,
    val kind: PieceKind
) {
    WHITE_PAWN('P', PlayerSide.WHITE, PieceKind.PAWN),
    WHITE_KNIGHT('N', PlayerSide.WHITE, PieceKind.KNIGHT),
    WHITE_BISHOP('B', PlayerSide.WHITE, PieceKind.BISHOP),
    WHITE_ROOK('R', PlayerSide.WHITE, PieceKind.ROOK),
    WHITE_QUEEN('Q', PlayerSide.WHITE, PieceKind.QUEEN),
    WHITE_KING('K', PlayerSide.WHITE, PieceKind.KING),
    BLACK_PAWN('p', PlayerSide.BLACK, PieceKind.PAWN),
    BLACK_KNIGHT('n', PlayerSide.BLACK, PieceKind.KNIGHT),
    BLACK_BISHOP('b', PlayerSide.BLACK, PieceKind.BISHOP),
    BLACK_ROOK('r', PlayerSide.BLACK, PieceKind.ROOK),
    BLACK_QUEEN('q', PlayerSide.BLACK, PieceKind.QUEEN),
    BLACK_KING('k', PlayerSide.BLACK, PieceKind.KING);

    companion object {
        private val byFenChar = entries.associateBy { it.fenChar }

        fun fromFenChar(char: Char): ChessPiece? = byFenChar[char]
    }
}

/**
 * Immutable representation of an 8x8 chess position.
 *
 * [board] is indexed `[row][col]` where `row = 0` is rank 8, `row = 7` is rank 1,
 * `col = 0` is file 'a', and `col = 7` is file 'h'.
 */
@Immutable
data class BoardSnapshot(
    val board: List<List<ChessPiece?>>,
    val sideToMove: PlayerSide,
    val castlingRights: String = "KQkq",
    val enPassantSquare: String = "-",
    val halfMoveClock: Int = 0,
    val fullMoveNumber: Int = 1,
    val fen: String,
    val confidence: Float = 1.0f,
    val highlightMask: String = "",
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun pieceAt(square: String): ChessPiece? {
        val (row, col) = parseSquare(square) ?: return null
        return board.getOrNull(row)?.getOrNull(col)
    }

    companion object {
        fun squareName(row: Int, col: Int): String {
            require(row in 0..7 && col in 0..7) { "Invalid coordinates: ($row, $col)" }
            val file = ('a'.code + col).toChar()
            val rank = ('8'.code - row).toChar()
            return "$file$rank"
        }

        fun parseSquare(square: String): Pair<Int, Int>? {
            if (square.length < 2) return null
            val file = square[0].lowercaseChar()
            val rank = square[1]
            if (file !in 'a'..'h' || rank !in '1'..'8') return null
            val col = file - 'a'
            val row = '8' - rank
            return row to col
        }
    }
}
