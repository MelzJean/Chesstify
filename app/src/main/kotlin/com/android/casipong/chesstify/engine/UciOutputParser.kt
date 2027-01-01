package com.android.casipong.chesstify.engine

import com.android.casipong.chesstify.core.model.EngineCandidateLine
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.PlayerSide

/**
 * Pure parser for Stockfish UCI `info` (`multipv 1..6`) and `bestmove` output lines.
 *
 * Ignores transient aspiration-window `lowerbound` / `upperbound` probes once an exact PV move is
 * known and signals [ParsedInfoResult.isIterationComplete] only when the final MultiPV slot of a
 * depth iteration finishes, preventing mid-iteration partial-batch arrow flicker.
 */
internal object UciOutputParser {

    data class ParsedInfoResult(
        val evaluation: EngineEvaluation,
        val isIterationComplete: Boolean
    )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private const val MAX_MULTIPV_LINES = 6

    fun applyInfoLine(
        line: String,
        current: EngineEvaluation,
        activeFen: String,
        activeSide: PlayerSide,
        activeMultiPvLimit: Int = MAX_MULTIPV_LINES,
        legalMoveCount: Int = MAX_MULTIPV_LINES
    ): ParsedInfoResult {
        if (line.startsWith("info string") || current.fen != activeFen) {
            return ParsedInfoResult(current, isIterationComplete = false)
        }
        val tokens = line.split(WHITESPACE_REGEX)

        var depth: Int? = null
        var selDepth: Int? = null
        var multiPv = 1
        var cpScore: Int? = null
        var mateScore: Int? = null
        var isBoundOnly = false
        var nodes: Long? = null
        var nps: Long? = null
        var pvMoves: List<String> = emptyList()

        var i = 1
        while (i < tokens.size) {
            when (tokens[i]) {
                "depth" -> depth = tokens.getOrNull(++i)?.toIntOrNull()
                "seldepth" -> selDepth = tokens.getOrNull(++i)?.toIntOrNull()
                "multipv" -> multiPv = tokens.getOrNull(++i)?.toIntOrNull() ?: 1
                "nodes" -> nodes = tokens.getOrNull(++i)?.toLongOrNull()
                "nps" -> nps = tokens.getOrNull(++i)?.toLongOrNull()
                "score" -> {
                    val kind = tokens.getOrNull(i + 1)
                    val value = tokens.getOrNull(i + 2)?.toIntOrNull()
                    val bound = tokens.getOrNull(i + 3)
                    isBoundOnly = (bound == "lowerbound" || bound == "upperbound")
                    if (kind == "cp" && value != null) {
                        cpScore = value
                        mateScore = null
                    } else if (kind == "mate" && value != null) {
                        mateScore = value
                        cpScore = null
                    }
                    i += 2
                }
                "pv" -> {
                    if (i + 1 < tokens.size) {
                        pvMoves = tokens.subList(i + 1, tokens.size).toList()
                    }
                    break
                }
            }
            i++
        }

        val effectiveLimit = activeMultiPvLimit.coerceIn(1, MAX_MULTIPV_LINES)
        val expectedSlots = if (legalMoveCount > 0) {
            minOf(effectiveLimit, legalMoveCount)
        } else {
            effectiveLimit
        }
        if (depth == null || multiPv !in 1..effectiveLimit) {
            return ParsedInfoResult(current, isIterationComplete = false)
        }
        if (cpScore == null && mateScore == null && pvMoves.isEmpty()) {
            return ParsedInfoResult(current, isIterationComplete = false)
        }

        // Aspiration fail-high / fail-low bound lines fire every few ms during re-searches and carry
        // truncated 1-move PVs; never let them overwrite an established exact PV or trigger emission.
        if (isBoundOnly && !current.bestMove.isNullOrBlank()) {
            return ParsedInfoResult(
                evaluation = current.copy(
                    selectiveDepth = selDepth ?: current.selectiveDepth,
                    nodes = nodes ?: current.nodes,
                    nps = nps ?: current.nps
                ),
                isIterationComplete = false
            )
        }

        val existingCandidate = current.candidateLines.firstOrNull { it.multiPv == multiPv }
        val shouldUpdateCandidate = !isBoundOnly || existingCandidate == null
        val updatedCandidates = if (shouldUpdateCandidate) {
            val resolvedPv = if (pvMoves.isNotEmpty()) pvMoves else existingCandidate?.pvMoves.orEmpty()
            val rootUci = resolvedPv.firstOrNull()?.trim()?.lowercase()
            val nextCandidate = EngineCandidateLine(
                multiPv = multiPv,
                depth = depth,
                cp = cpScore ?: if (mateScore != null) null else existingCandidate?.cp,
                mate = mateScore ?: if (cpScore != null) null else existingCandidate?.mate,
                pvMoves = resolvedPv,
                nodes = nodes ?: existingCandidate?.nodes ?: 0L,
                nps = nps ?: existingCandidate?.nps ?: 0L
            )
            val maxSeenDepth = maxOf(current.depth, depth)
            (current.candidateLines.filter { prev ->
                prev.multiPv in 1..effectiveLimit &&
                    prev.multiPv != multiPv &&
                    prev.depth >= maxSeenDepth - 1 &&
                    (rootUci == null || prev.pvMoves.firstOrNull()?.trim()?.lowercase() != rootUci)
            } + nextCandidate).sortedBy { it.multiPv }
        } else {
            current.candidateLines.filter { it.multiPv in 1..effectiveLimit }
        }

        val iterationComplete = !isBoundOnly &&
            pvMoves.isNotEmpty() &&
            multiPv == expectedSlots

        if (multiPv != 1) {
            val fallbackBest = current.bestMove
                ?: updatedCandidates.firstOrNull { it.pvMoves.isNotEmpty() }?.pvMoves?.firstOrNull()
            return ParsedInfoResult(
                evaluation = current.copy(
                    depth = maxOf(current.depth, depth),
                    selectiveDepth = selDepth ?: current.selectiveDepth,
                    bestMove = fallbackBest,
                    candidateLines = updatedCandidates,
                    nodes = nodes ?: current.nodes,
                    nps = nps ?: current.nps,
                    isSearching = true
                ),
                isIterationComplete = iterationComplete
            )
        }

        val sign = if (activeSide == PlayerSide.BLACK) -1 else 1
        val whiteCp = cpScore?.let { it * sign }
        val whiteMate = mateScore?.let { it * sign }
        val hasNewScore = whiteCp != null || whiteMate != null
        val shouldUpdateScore = !isBoundOnly || (current.centipawns == null && current.mateIn == null)

        val nextEval = current.copy(
            depth = depth,
            selectiveDepth = selDepth ?: current.selectiveDepth,
            centipawns = when {
                !shouldUpdateScore || !hasNewScore -> current.centipawns
                whiteMate != null -> null
                else -> whiteCp
            },
            mateIn = when {
                !shouldUpdateScore || !hasNewScore -> current.mateIn
                whiteCp != null -> null
                else -> whiteMate
            },
            bestMove = if (!isBoundOnly && pvMoves.isNotEmpty()) {
                pvMoves.first()
            } else {
                current.bestMove ?: pvMoves.firstOrNull()
            },
            ponderMove = if (!isBoundOnly && pvMoves.isNotEmpty()) {
                pvMoves.getOrNull(1)
            } else {
                current.ponderMove
            },
            pvLine = if (!isBoundOnly && pvMoves.isNotEmpty()) pvMoves else current.pvLine,
            candidateLines = updatedCandidates,
            nodes = nodes ?: current.nodes,
            nps = nps ?: current.nps,
            isSearching = true
        )
        return ParsedInfoResult(nextEval, isIterationComplete = iterationComplete)
    }

    fun applyBestMoveLine(
        line: String,
        current: EngineEvaluation,
        activeFen: String
    ): EngineEvaluation {
        if (current.fen != activeFen) return current
        val tokens = line.split(WHITESPACE_REGEX)
        val rawBest = tokens.getOrNull(1)
        val bestMove = rawBest?.takeUnless { it == "(none)" || it == "0000" }

        val ponderIndex = tokens.indexOf("ponder")
        val rawPonder = if (ponderIndex != -1) tokens.getOrNull(ponderIndex + 1) else null
        val ponderMove = rawPonder?.takeUnless { it == "(none)" || it == "0000" }

        return current.copy(
            bestMove = bestMove ?: current.bestMove,
            ponderMove = ponderMove ?: current.ponderMove,
            isSearching = false
        )
    }
}
