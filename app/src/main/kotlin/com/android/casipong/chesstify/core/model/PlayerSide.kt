package com.android.casipong.chesstify.core.model

/**
 * Represents a chess player side and board perspective orientation.
 */
enum class PlayerSide(val fenToken: Char, val displayName: String) {
    WHITE('w', "White"),
    BLACK('b', "Black");

    fun opposite(): PlayerSide = if (this == WHITE) BLACK else WHITE

    companion object {
        fun fromFenToken(token: String): PlayerSide? = when (token.lowercase()) {
            "w" -> WHITE
            "b" -> BLACK
            else -> null
        }
    }
}
