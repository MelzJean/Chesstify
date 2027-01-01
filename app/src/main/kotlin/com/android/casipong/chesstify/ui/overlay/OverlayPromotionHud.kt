package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.theme.MissionControlColors
import java.util.Locale
import kotlin.math.abs

@Immutable
internal data class PromotionChoiceScore(
    val code: Char,
    val unicodePiece: String,
    val fullScoreLabel: String,
    val compactScoreLabel: String,
    val moveLabel: String,
    val uciMove: String,
    val hasEngineEval: Boolean
)

@Immutable
internal data class ActivePromotionHudModel(
    val baseMove4: String,
    val activeChoice: PromotionChoiceScore,
    val choices: List<PromotionChoiceScore>
)

internal object PromotionHudResolver {

    private val PROMO_ORDER = listOf(
        'q' to "♕",
        'r' to "♖",
        'b' to "♗",
        'n' to "♘"
    )

    fun resolve(
        evaluation: EngineEvaluation?,
        sideToMove: PlayerSide,
        selectedOverride: Char?
    ): ActivePromotionHudModel? {
        val rawBest = evaluation?.bestMove?.trim()?.lowercase() ?: return null
        if (rawBest.length < 5) return null
        val bestPromoChar = rawBest[4]
        if (bestPromoChar !in charArrayOf('q', 'r', 'b', 'n')) return null

        val base4 = rawBest.substring(0, 4)
        val sign = if (sideToMove == PlayerSide.BLACK) -1 else 1

        val choices = PROMO_ORDER.map { (code, glyph) ->
            val uci = "$base4$code"
            val moveEquals = "$base4=${code.uppercaseChar()}"
            val matchedLine = evaluation.candidateLines.firstOrNull { line ->
                line.pvMoves.firstOrNull()?.trim()?.lowercase() == uci
            }
            val whiteMate = when {
                matchedLine?.mate != null -> matchedLine.mate * sign
                code == bestPromoChar && evaluation.mateIn != null -> evaluation.mateIn
                else -> null
            }
            val whiteCp = when {
                whiteMate != null -> null
                matchedLine?.cp != null -> matchedLine.cp * sign
                code == bestPromoChar && evaluation.centipawns != null -> evaluation.centipawns
                else -> null
            }
            val hasEval = whiteMate != null || whiteCp != null
            val fullScore = formatFullScore(whiteCp, whiteMate, fallback = "=${code.uppercaseChar()}")
            val compactScore = formatCompactScore(whiteCp, whiteMate, fallback = code.uppercase())
            PromotionChoiceScore(
                code = code,
                unicodePiece = glyph,
                fullScoreLabel = fullScore,
                compactScoreLabel = compactScore,
                moveLabel = moveEquals,
                uciMove = uci,
                hasEngineEval = hasEval
            )
        }

        val effectiveCode = selectedOverride?.lowercaseChar()
            ?.takeIf { c -> choices.any { it.code == c } }
            ?: bestPromoChar
        val active = choices.firstOrNull { it.code == effectiveCode } ?: choices.first()
        return ActivePromotionHudModel(
            baseMove4 = base4,
            activeChoice = active,
            choices = choices
        )
    }

    private fun formatFullScore(cp: Int?, mate: Int?, fallback: String): String {
        if (mate != null) {
            return if (mate > 0) "+M$mate" else "-M${abs(mate)}"
        }
        if (cp == null) return fallback
        return String.format(Locale.US, "%+.2f", cp / 100.0)
    }

    private fun formatCompactScore(cp: Int?, mate: Int?, fallback: String): String {
        if (mate != null) {
            return if (mate > 0) "M$mate" else "-M${abs(mate)}"
        }
        if (cp == null) return fallback
        val pawns = cp / 100.0
        return if (abs(pawns) >= 10.0) {
            String.format(Locale.US, "%+.0f", pawns)
        } else {
            String.format(Locale.US, "%+.1f", pawns)
        }
    }
}

@Composable
internal fun PromotionHudSection(
    model: ActivePromotionHudModel,
    onSelectChoice: (Char) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MissionControlColors.Primary)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text(
                    text = model.activeChoice.fullScoreLabel,
                    color = MissionControlColors.OnPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MissionControlColors.SurfaceContainerLowest)
                    .border(
                        BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "BEST MOVE",
                    color = MissionControlColors.Secondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
                Text(
                    text = model.activeChoice.moveLabel,
                    color = MissionControlColors.OnSurface,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    maxLines = 1
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            model.choices.forEach { choice ->
                val isSelected = choice.code == model.activeChoice.code
                val bg = if (isSelected) {
                    MissionControlColors.Primary
                } else {
                    MissionControlColors.SurfaceContainerLow
                }
                val fg = if (isSelected) {
                    MissionControlColors.OnPrimary
                } else {
                    MissionControlColors.OnSurfaceVariant
                }
                val border = if (isSelected) {
                    MissionControlColors.Primary
                } else {
                    MissionControlColors.OutlineVariant
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(bg)
                        .border(BorderStroke(1.dp, border), RoundedCornerShape(6.dp))
                        .clickable { onSelectChoice(choice.code) }
                        .padding(vertical = 4.dp, horizontal = 2.dp)
                ) {
                    Text(
                        text = choice.unicodePiece,
                        color = fg,
                        fontSize = 16.sp,
                        lineHeight = 18.sp
                    )
                    Text(
                        text = choice.compactScoreLabel,
                        color = fg,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
