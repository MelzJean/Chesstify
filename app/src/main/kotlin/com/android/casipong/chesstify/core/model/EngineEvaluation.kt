package com.android.casipong.chesstify.core.model

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs

/**
 * Single Stockfish `MultiPV` candidate line with [cp] and [mate] stored from the
 * side-to-move's perspective (matching UCI `info` output directly).
 */
@Immutable
data class EngineCandidateLine(
    val multiPv: Int,
    val depth: Int,
    val cp: Int? = null,
    val mate: Int? = null,
    val pvMoves: List<String> = emptyList(),
    val nodes: Long = 0L,
    val nps: Long = 0L
)

/**
 * Immutable Stockfish engine evaluation snapshot.
 *
 * [centipawns] and [mateIn] are always normalized to White's perspective
 * (positive favors White, negative favors Black).
 */
@Immutable
data class EngineEvaluation(
    val fen: String = "",
    val sideToMove: PlayerSide = PlayerSide.WHITE,
    val depth: Int = 0,
    val selectiveDepth: Int = 0,
    val centipawns: Int? = null,
    val mateIn: Int? = null,
    val bestMove: String? = null,
    val ponderMove: String? = null,
    val pvLine: List<String> = emptyList(),
    val candidateLines: List<EngineCandidateLine> = emptyList(),
    val nodes: Long = 0L,
    val nps: Long = 0L,
    val isSearching: Boolean = false
) {
    val formattedScore: String
        get() = when {
            mateIn != null -> if (mateIn > 0) "M$mateIn" else "-M${abs(mateIn)}"
            centipawns != null -> {
                val pawns = centipawns / 100.0
                if (centipawns > 0) {
                    String.format(Locale.US, "+%.2f", pawns)
                } else {
                    String.format(Locale.US, "%.2f", pawns)
                }
            }
            else -> "0.00"
        }

    val formattedNps: String
        get() = when {
            nps >= 1_000_000L -> String.format(Locale.US, "%.1fMn/s", nps / 1_000_000.0)
            nps >= 1_000L -> String.format(Locale.US, "%.0fkn/s", nps / 1_000.0)
            nps > 0L -> "${nps}n/s"
            else -> "--"
        }
}
