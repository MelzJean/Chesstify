package com.android.casipong.chesstify.core.model

/**
 * Controls how aggressively [com.android.casipong.chesstify.engine.AggressiveMoveSelector]
 * ranks Stockfish `MultiPV` candidate lines.
 */
enum class PlayStyle(val label: String) {
    SOLID("Solid"),
    BALANCED("Balanced"),
    ATTACKER("Attacker");

    companion object {
        val DEFAULT: PlayStyle = ATTACKER

        fun fromStorage(raw: String?): PlayStyle =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DEFAULT
    }
}
