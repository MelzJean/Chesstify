package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.core.model.PieceKind

/**
 * Scale-invariant geometric fallback scoring and hard cutoffs for uncalibrated
 * classification, enforcing wide-coronet Queen (`top25WidthRatio >= 0.50f * baseWidthRatio` or
 * `>= 3` top crown peaks) vs. narrow-ear Knight (`top25WidthRatio < 0.40f` and `asymmetry >= 0.14f`)
 * as well as sparse endgame (`totalPieces <= 12`) rules.
 */
internal object PieceGeometricScorer {

    fun passesUncalibratedGeometricGate(
        kind: PieceKind,
        a: SquareAnalysis,
        isSparseEndgame: Boolean
    ): Boolean {
        val h = a.fgHeightRatio
        val topW = a.topWidthRatio
        val top15 = a.top15WidthRatio
        val top25 = a.top25WidthRatio
        val top35 = a.top35WidthRatio
        val midW = a.midWidthRatio
        val baseW = a.baseWidthRatio
        val area = a.areaRatio
        val asym = a.horizontalAsymmetry
        val peaks = a.topCrownPeakCount

        return when (kind) {
            PieceKind.PAWN -> if (isSparseEndgame) {
                h <= 0.67f && area <= 0.28f && topW < 0.42f && asym < 0.11f
            } else {
                h <= 0.69f && topW < 0.42f && asym < 0.11f
            }
            PieceKind.BISHOP -> h >= 0.70f && topW < 0.34f && asym < 0.11f
            PieceKind.ROOK -> topW >= 0.52f && midW >= 0.65f * baseW && asym < 0.12f
            PieceKind.QUEEN -> {
                val hasCoronet = top25 >= 0.50f * baseW || peaks >= 3
                val flaredOrPeaked = topW > midW * 1.05f || peaks >= 3
                val queenCore = h >= 0.72f && hasCoronet && flaredOrPeaked && asym < 0.22f
                if (isSparseEndgame) queenCore && top15 >= 0.28f else queenCore
            }
            PieceKind.KNIGHT -> {
                val narrowPointedTop = top25 < 0.40f && peaks < 3
                val compactPawn = isSparseEndgame && h <= 0.67f && area <= 0.28f && asym < 0.14f
                narrowPointedTop && asym >= 0.14f && !compactPawn
            }
            PieceKind.KING -> if (isSparseEndgame) {
                h >= 0.72f && top15 < 0.28f && top35 >= 0.45f && asym < 0.12f
            } else {
                h >= 0.72f && asym < 0.12f
            }
        }
    }

    fun geometricShapeScore(
        kind: PieceKind,
        a: SquareAnalysis,
        isSparseEndgame: Boolean
    ): Float {
        val h = a.fgHeightRatio
        val topW = a.topWidthRatio
        val top15 = a.top15WidthRatio
        val top25 = a.top25WidthRatio
        val top35 = a.top35WidthRatio
        val midW = a.midWidthRatio
        val baseW = a.baseWidthRatio.coerceAtLeast(0.05f)
        val crownW = a.crownShoulderWidthRatio
        val area = a.areaRatio
        val asym = a.horizontalAsymmetry
        val peaks = a.topCrownPeakCount

        return when (kind) {
            PieceKind.PAWN -> {
                val maxH = if (isSparseEndgame) 0.67f else 0.69f
                val heightFit = if (h <= maxH) 1.0f else (1f - (h - maxH) * 6.0f).coerceIn(0f, 0.30f)
                val areaFit = if (!isSparseEndgame || area <= 0.28f) 1.0f else (1f - (area - 0.28f) * 5.0f).coerceIn(0f, 0.25f)
                val topFit = if (topW < 0.42f) 1.0f else (1f - (topW - 0.42f) * 4.0f).coerceIn(0f, 0.25f)
                val symFit = if (asym < 0.11f) 0.95f else 0.10f
                val raw = heightFit * 0.38f + areaFit * 0.22f + topFit * 0.20f + symFit * 0.20f
                if (passesUncalibratedGeometricGate(PieceKind.PAWN, a, isSparseEndgame)) raw else raw * 0.30f
            }
            PieceKind.KNIGHT -> {
                val topEarFit = when {
                    peaks >= 3 || top25 >= 0.40f -> 0.05f
                    top25 < 0.36f -> 1.0f
                    else -> 0.78f
                }
                val asymFit = if (asym >= 0.14f) {
                    (0.82f + (asym - 0.14f) * 1.4f).coerceIn(0f, 1f)
                } else {
                    (asym / 0.14f) * 0.28f
                }
                val heightFit = if (h in 0.60f..0.85f) 0.92f else 0.45f
                val raw = topEarFit * 0.38f + asymFit * 0.44f + heightFit * 0.18f
                if (passesUncalibratedGeometricGate(PieceKind.KNIGHT, a, isSparseEndgame)) raw else (raw * 0.25f).coerceAtMost(0.20f)
            }
            PieceKind.BISHOP -> {
                val heightFit = if (h >= 0.70f) (if (h <= 0.85f) 0.96f else 0.70f) else 0.05f
                val narrowTopFit = if (topW < 0.34f) 1.0f else (1f - (topW - 0.34f) * 3.5f).coerceIn(0f, 0.35f)
                val nonCrownFit = if (crownW < 0.60f) 0.90f else 0.40f
                val symFit = if (asym < 0.11f) 0.95f else 0.05f
                val raw = heightFit * 0.34f + narrowTopFit * 0.36f + nonCrownFit * 0.15f + symFit * 0.15f
                if (h >= 0.70f && topW < 0.34f && asym < 0.11f) raw else (raw * 0.25f).coerceAtMost(0.18f)
            }
            PieceKind.ROOK -> {
                val wideTopFit = if (topW >= 0.52f) 1.0f else (topW / 0.52f * 0.45f).coerceIn(0f, 0.45f)
                val rectBodyFit = if (midW >= 0.65f * baseW) 1.0f else ((midW / (0.65f * baseW)) * 0.40f).coerceIn(0f, 0.40f)
                val heightFit = if (h in 0.56f..0.76f) 0.95f else if (h > 0.76f) 0.55f else 0.65f
                val symFit = if (asym < 0.12f) 0.95f else 0.15f
                val raw = wideTopFit * 0.35f + rectBodyFit * 0.35f + heightFit * 0.18f + symFit * 0.12f
                if (topW >= 0.52f && midW >= 0.65f * baseW && asym < 0.12f) raw else (raw * 0.30f).coerceAtMost(0.22f)
            }
            PieceKind.QUEEN -> {
                val heightFit = if (h >= 0.72f) 1.0f else 0.05f
                val coronetFit = when {
                    peaks >= 3 -> 1.0f
                    top25 >= 0.50f * baseW -> 0.96f
                    else -> 0.12f
                }
                val flaredFit = if (topW > midW * 1.05f || peaks >= 3) 1.0f else 0.10f
                val taperedWaistFit = if (midW < 0.65f * baseW) 1.0f else 0.48f
                val symFit = if (asym < 0.12f) 0.95f else if (asym < 0.22f && (peaks >= 3 || top25 >= 0.50f * baseW)) 0.72f else 0.15f
                val raw = heightFit * 0.28f + coronetFit * 0.30f + flaredFit * 0.18f + taperedWaistFit * 0.14f + symFit * 0.10f
                if (passesUncalibratedGeometricGate(PieceKind.QUEEN, a, isSparseEndgame)) raw else (raw * 0.25f).coerceAtMost(0.18f)
            }
            PieceKind.KING -> {
                val heightFit = if (h >= 0.74f) 1.0f else if (h >= 0.70f) 0.65f else 0.10f
                val crossFinialFit = if (top15 < 0.28f && top35 >= 0.45f) {
                    1.0f
                } else if (topW < 0.44f && crownW >= 0.55f && !isSparseEndgame) {
                    0.85f
                } else {
                    0.12f
                }
                val symFit = if (asym < 0.12f) 0.95f else 0.15f
                val raw = heightFit * 0.38f + crossFinialFit * 0.46f + symFit * 0.16f
                if (passesUncalibratedGeometricGate(PieceKind.KING, a, isSparseEndgame)) raw else (raw * 0.30f).coerceAtMost(0.22f)
            }
        }
    }
}
