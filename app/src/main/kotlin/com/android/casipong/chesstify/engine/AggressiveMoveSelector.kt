package com.android.casipong.chesstify.engine

import com.android.casipong.chesstify.core.model.EngineCandidateLine
import com.android.casipong.chesstify.core.model.PlayStyle
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.move.Move

/**
 * Style-aware candidate selector over Stockfish `MultiPV` lines.
 *
 * - [PlayStyle.SOLID]: Trusts pure single-PV Stockfish NNUE evaluation (`MultiPV=1`, `Contempt=0`),
 *   never discarding equal (`-0.20..+0.20`) positions and only sidestepping an explicit PV
 *   repetition when a clearly better (`>= +0.15`) same-depth move exists within `15 cp`.
 * - [PlayStyle.BALANCED]: Tight `20 cp` tie-break window favoring active initiative and anti-draw play.
 * - [PlayStyle.ATTACKER]: Phase-aware safe centipawn window (`38..105 cp`) combined with
 *   [PvTacticalAnalyzer] + [AttackHeuristics] to launch Stockfish-verified sacrifices, pawn storms,
 *   opposite-side castling attacks, and multi-piece king hunts without blundering.
 */
object AggressiveMoveSelector {

    private const val ATTACKER_CONTEMPT_PENALTY_CP = 115
    private const val BALANCED_CONTEMPT_PENALTY_CP = 55
    private const val ATTACKER_NON_DRAW_MIN_CP = -35
    private const val BALANCED_NON_DRAW_MIN_CP = -10
    private const val SOLID_NON_DRAW_MIN_CP = 15
    private const val SOLID_MAX_SWITCH_LOSS_CP = 15
    private const val ROOT_DRAW_CP_TOLERANCE = 15

    private const val BALANCED_WINDOW_CP = 20
    private const val ATTACK_WINDOW_TENSE_CP = 52
    private const val ATTACK_WINDOW_ADVANTAGE_CP = 65
    private const val ATTACK_WINDOW_CRUSHING_CP = 105
    private const val ATTACK_WINDOW_DEFENDING_CP = 38

    private const val CRUSHING_THRESHOLD_CP = 350
    private const val ADVANTAGE_THRESHOLD_CP = 160
    private const val DEFENDING_THRESHOLD_CP = -80
    private const val SEARCHING_INCUMBENT_STABILITY_CP = 14
    private const val FINAL_INCUMBENT_TIEBREAK_CP = 4

    private data class EvaluatedCandidate(
        val line: EngineCandidateLine,
        val firstMove: Move,
        val baseCp: Int,
        val pvProfile: PvTacticalAnalyzer.PvProfile,
        val isDrawOrRepetition: Boolean,
        val adjustedCp: Int
    )

    private data class ScoredCandidate(
        val entry: EvaluatedCandidate,
        val attackScore: Int
    )

    fun selectBestAttackingLine(
        board: Board,
        candidates: List<EngineCandidateLine>,
        playStyle: PlayStyle = PlayStyle.DEFAULT,
        authoritativeBestMove: String? = null,
        incumbentMove: String? = null,
        isSearching: Boolean = false
    ): EngineCandidateLine? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]

        val legalByUci = runCatching {
            board.legalMoves().associateBy { it.toString().lowercase() }
        }.getOrNull() ?: return candidates[0]

        val normalizedAuthBest = authoritativeBestMove?.trim()?.lowercase()
        val coherentPairs = filterDepthCoherentCandidates(candidates, legalByUci, normalizedAuthBest)
        if (coherentPairs.isEmpty()) return candidates[0]
        if (coherentPairs.size == 1) return coherentPairs[0].first

        // 1. Always lock onto the fastest forced checkmate when one is on the board.
        val matingCandidates = coherentPairs.filter { (line, _) -> (line.mate ?: 0) > 0 }
        if (matingCandidates.isNotEmpty()) {
            val minMate = matingCandidates.minOf { it.first.mate!! }
            val fastestMates = matingCandidates.filter { it.first.mate == minMate }
            if (fastestMates.size == 1) return fastestMates[0].first
            return fastestMates.maxByOrNull { (line, move) ->
                val profile = PvTacticalAnalyzer.analyzePv(board, line.pvMoves, legalByUci)
                AttackHeuristics.computeAttackScore(board, move, profile, 0, 10_000)
            }?.first ?: fastestMates[0].first
        }

        // 2. SOLID mode: pure superhuman Stockfish accuracy. Never discard equal (-0.20..+0.20)
        // moves; only sidestep an explicit PV repetition/draw when a winning (>= +15 cp) alternative
        // at the same search depth exists within 15 cp.
        if (playStyle == PlayStyle.SOLID) {
            val sortedSolid = coherentPairs.sortedWith(
                compareByDescending<Pair<EngineCandidateLine, Move>> { baseCentipawns(it.first) }
                    .thenBy { it.first.multiPv }
            )
            val topSolid = sortedSolid.first()
            val topCp = baseCentipawns(topSolid.first)
            if (PvTacticalAnalyzer.isPvDrawOrRepetition(board, topSolid.first.pvMoves, legalByUci)) {
                val safeWinAlternative = sortedSolid.drop(1).firstOrNull { (line, _) ->
                    val cp = baseCentipawns(line)
                    line.depth >= topSolid.first.depth &&
                        cp >= SOLID_NON_DRAW_MIN_CP &&
                        (topCp - cp) <= SOLID_MAX_SWITCH_LOSS_CP &&
                        !PvTacticalAnalyzer.isPvDrawOrRepetition(board, line.pvMoves, legalByUci)
                }
                if (safeWinAlternative != null) return safeWinAlternative.first
            }
            return topSolid.first
        }

        val halfMoveClock = board.fen.split(' ').getOrNull(4)?.toIntOrNull() ?: 0
        val rootIsObjectivelyDrawn = board.isStaleMate ||
            board.isInsufficientMaterial ||
            board.isDraw ||
            halfMoveClock >= 100

        val isAttacker = playStyle == PlayStyle.ATTACKER
        val contemptPenalty = if (isAttacker) ATTACKER_CONTEMPT_PENALTY_CP else BALANCED_CONTEMPT_PENALTY_CP
        val nonDrawMinCp = if (isAttacker) ATTACKER_NON_DRAW_MIN_CP else BALANCED_NON_DRAW_MIN_CP

        val evaluated = coherentPairs.map { (line, move) ->
            val cp = baseCentipawns(line)
            val profile = PvTacticalAnalyzer.analyzePv(board, line.pvMoves, legalByUci)
            val repeatsOrDraws = !rootIsObjectivelyDrawn &&
                profile.isDrawOrRepetition &&
                cp <= 40 &&
                cp >= -ROOT_DRAW_CP_TOLERANCE
            EvaluatedCandidate(
                line = line,
                firstMove = move,
                baseCp = cp,
                pvProfile = profile,
                isDrawOrRepetition = repeatsOrDraws,
                adjustedCp = cp
            )
        }

        val topRaw = evaluated.maxByOrNull { it.baseCp } ?: return coherentPairs[0].first
        val hasSoundNonDrawingMove = evaluated.any {
            !it.isDrawOrRepetition && it.baseCp >= nonDrawMinCp
        }
        val afterContempt = if (hasSoundNonDrawingMove) {
            evaluated.map { entry ->
                if (entry.isDrawOrRepetition) {
                    entry.copy(adjustedCp = entry.baseCp - contemptPenalty)
                } else {
                    entry
                }
            }
        } else {
            evaluated
        }

        val topAdjustedCp = afterContempt.maxOf { it.adjustedCp }
        val windowCp = resolveWindowCp(isAttacker, topRaw.baseCp)
        val safeFloorCp = resolveSafeFloorCp(isAttacker, topRaw.baseCp, windowCp)

        val contenders = afterContempt.filter { entry ->
            (entry.mateIsNotForcedLoss()) &&
                (topAdjustedCp - entry.adjustedCp <= windowCp) &&
                (entry.baseCp >= safeFloorCp)
        }
        if (contenders.isEmpty()) return afterContempt.maxByOrNull { it.adjustedCp }?.line
        if (contenders.size == 1) return contenders[0].line

        val normalizedIncumbent = incumbentMove?.trim()?.lowercase()
        val incumbentBonus = if (isSearching) SEARCHING_INCUMBENT_STABILITY_CP else FINAL_INCUMBENT_TIEBREAK_CP
        val bestContenderMatDelta = contenders.maxOf { it.pvProfile.minNetMaterialDeltaCp }
        val scored = contenders.map { entry ->
            val rawAttack = AttackHeuristics.computeAttackScore(
                board = board,
                move = entry.firstMove,
                pvProfile = entry.pvProfile,
                bestContenderMaterialDeltaCp = bestContenderMatDelta,
                baseCp = entry.baseCp
            )
            val weightedAttack = if (isAttacker) rawAttack else (rawAttack * 45) / 100
            val stabilityBias = if (normalizedIncumbent != null &&
                entry.firstMove.toString().lowercase() == normalizedIncumbent
            ) {
                incumbentBonus
            } else {
                0
            }
            ScoredCandidate(entry, weightedAttack + stabilityBias)
        }

        return scored.maxWithOrNull(
            compareBy<ScoredCandidate> { it.entry.adjustedCp + it.attackScore }
                .thenBy { it.attackScore }
                .thenBy { it.entry.adjustedCp }
                .thenByDescending { -it.entry.line.multiPv }
        )?.entry?.line ?: contenders[0].line
    }

    /**
     * Prevents stale scores from `depth - 1` MultiPV slots (when `movetime` expires mid-iteration
     * right after `MultiPV 1` updates at a new depth) from overriding deeper evaluations.
     */
    private fun filterDepthCoherentCandidates(
        candidates: List<EngineCandidateLine>,
        legalByUci: Map<String, Move>,
        authoritativeBestMove: String?
    ): List<Pair<EngineCandidateLine, Move>> {
        val legalPairs = candidates.mapNotNull { candidate ->
            val uci = candidate.pvMoves.firstOrNull()?.trim()?.lowercase() ?: return@mapNotNull null
            val move = legalByUci[uci] ?: return@mapNotNull null
            candidate to move
        }
        if (legalPairs.size <= 1) return legalPairs

        val anchor = legalPairs.firstOrNull { (_, move) ->
            authoritativeBestMove != null && move.toString().lowercase() == authoritativeBestMove
        }?.first ?: legalPairs.firstOrNull { it.first.multiPv == 1 }?.first ?: legalPairs.maxBy { it.first.depth }.first

        val anchorDepth = anchor.depth
        val anchorCp = baseCentipawns(anchor)

        return legalPairs.mapNotNull { (line, move) ->
            when {
                line === anchor || line.depth >= anchorDepth -> line to move
                line.depth == anchorDepth - 1 -> {
                    val rawCp = baseCentipawns(line)
                    // If anchor failed low at anchorDepth while this slot still holds a stale
                    // depth-1 optimistic score > 30 cp above anchor, drop the unverified stale slot.
                    if (rawCp > anchorCp + 30) {
                        null
                    } else if (line.cp != null && anchor.cp != null && rawCp > anchorCp) {
                        line.copy(cp = anchor.cp - 5) to move
                    } else {
                        line to move
                    }
                }
                else -> null
            }
        }
    }

    private fun resolveWindowCp(isAttacker: Boolean, topCp: Int): Int {
        if (!isAttacker) return BALANCED_WINDOW_CP
        return when {
            topCp >= CRUSHING_THRESHOLD_CP -> ATTACK_WINDOW_CRUSHING_CP
            topCp >= ADVANTAGE_THRESHOLD_CP -> ATTACK_WINDOW_ADVANTAGE_CP
            topCp < DEFENDING_THRESHOLD_CP -> ATTACK_WINDOW_DEFENDING_CP
            else -> ATTACK_WINDOW_TENSE_CP
        }
    }

    private fun resolveSafeFloorCp(isAttacker: Boolean, topCp: Int, windowCp: Int): Int {
        if (!isAttacker) {
            return if (topCp >= 120) maxOf(75, topCp - windowCp) else topCp - windowCp
        }
        return when {
            topCp >= CRUSHING_THRESHOLD_CP -> maxOf(250, topCp - windowCp)
            topCp >= ADVANTAGE_THRESHOLD_CP -> maxOf(120, topCp - windowCp)
            topCp >= 45 -> maxOf(-10, topCp - windowCp)
            else -> topCp - windowCp
        }
    }

    private fun EvaluatedCandidate.mateIsNotForcedLoss(): Boolean = (line.mate ?: 0) >= 0

    private fun baseCentipawns(line: EngineCandidateLine): Int {
        line.cp?.let { return it }
        val mate = line.mate ?: return 0
        return if (mate > 0) 100_000 - mate * 100 else -100_000 + (-mate) * 100
    }
}
