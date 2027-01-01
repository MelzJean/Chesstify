package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.components.EvalBar
import com.android.casipong.chesstify.ui.components.MiniChessBoardCanvas
import com.android.casipong.chesstify.ui.components.formatMoveWithPromotion
import com.android.casipong.chesstify.ui.components.userSideBestMoveArrow
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.CockpitScoreBadge
import com.android.casipong.chesstify.ui.theme.MissionControlColors

@Composable
internal fun LiveTacticalBoardCard(
    snapshot: BoardSnapshot,
    orientation: PlayerSide,
    userSide: PlayerSide,
    selectedSquare: String?,
    legalTargetSquares: Set<String>,
    lastMoveUci: String?,
    kingInCheckSquare: String?,
    evaluation: EngineEvaluation,
    isUserTurn: Boolean,
    onSquareTapped: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    // User-side only: best-move arrow on the user's turn; never an opponent/ponder arrow.
    val userBestMove = evaluation.bestMove
        .takeIf { isUserTurn && snapshot.sideToMove == userSide }
        ?.let { userSideBestMoveArrow(it, snapshot, userSide) }
    CockpitCard(
        containerColor = MissionControlColors.SurfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(8.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EvalBar(
                centipawns = evaluation.centipawns,
                mateIn = evaluation.mateIn,
                orientation = orientation,
                barWidth = 32.dp,
                cornerRadius = 4.dp,
                borderColor = MissionControlColors.OutlineVariant,
                modifier = Modifier.fillMaxHeight()
            )

            MiniChessBoardCanvas(
                snapshot = snapshot,
                orientation = orientation,
                selectedSquare = selectedSquare,
                legalTargetSquares = legalTargetSquares,
                lastMoveUci = lastMoveUci,
                kingInCheckSquare = kingInCheckSquare,
                bestMove = userBestMove,
                userSide = userSide,
                cornerRadius = 4.dp,
                borderColor = MissionControlColors.OutlineVariant,
                onSquareTapped = onSquareTapped,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun EngineTelemetryCard(
    evaluation: EngineEvaluation,
    gameStatusLabel: String,
    isEngineReady: Boolean,
    engineError: String?,
    modifier: Modifier = Modifier
) {
    val depthReadout = when {
        !isEngineReady -> engineError ?: "Initializing..."
        evaluation.isSearching ->
            "Depth ${evaluation.depth} • ${evaluation.formattedNps}"
        else ->
            "Depth ${evaluation.depth}/${evaluation.selectiveDepth} • ${evaluation.formattedNps}"
    }

    val pvText = if (evaluation.pvLine.isNotEmpty()) {
        evaluation.pvLine.take(12).joinToString(" ")
    } else {
        "Waiting for principal variation..."
    }

    CockpitCard(
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    CockpitScoreBadge(
                        formattedScore = evaluation.formattedScore,
                        mateIn = evaluation.mateIn,
                        centipawns = evaluation.centipawns
                    )
                    Text(
                        text = gameStatusLabel,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = depthReadout,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MissionControlColors.OnSurfaceVariant,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryMoveCell(
                    label = "BEST",
                    move = evaluation.bestMove?.let(::formatMoveWithPromotion) ?: "--",
                    labelColor = MissionControlColors.Secondary,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMoveCell(
                    label = "PONDER",
                    move = evaluation.ponderMove?.let(::formatMoveWithPromotion) ?: "--",
                    labelColor = MissionControlColors.Tertiary,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MissionControlColors.SurfaceContainerLowest)
                    .border(
                        BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Principal Variation",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MissionControlColors.OnSurfaceVariant
                )
                Text(
                    text = pvText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MissionControlColors.OnSurface
                )
            }
        }
    }
}

@Composable
private fun TelemetryMoveCell(
    label: String,
    move: String,
    labelColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MissionControlColors.SurfaceContainerLow)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = labelColor
        )
        Text(
            text = move,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            color = MissionControlColors.OnSurface,
            maxLines = 1
        )
    }
}

@Composable
fun GlassIconAction(
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MissionControlColors.SurfaceContainerLow)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
    ) {
        icon()
    }
}
