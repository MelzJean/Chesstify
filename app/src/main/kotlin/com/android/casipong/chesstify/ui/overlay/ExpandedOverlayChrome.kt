package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.ui.components.formatMoveWithPromotion
import com.android.casipong.chesstify.ui.theme.CockpitScoreBadge
import com.android.casipong.chesstify.ui.theme.MissionControlColors

@Composable
internal fun HudTelemetryRow(
    isUserTurn: Boolean,
    syncedEval: EngineEvaluation?,
    modifier: Modifier = Modifier
) {
    val bestText = if (isUserTurn) {
        syncedEval?.bestMove?.let(::formatMoveWithPromotion) ?: "..."
    } else {
        "Wait"
    }
    val ponderText = if (isUserTurn) {
        syncedEval?.ponderMove?.let(::formatMoveWithPromotion) ?: "--"
    } else {
        "--"
    }
    val isLockedBest = isUserTurn &&
        syncedEval != null &&
        !syncedEval.isSearching &&
        !syncedEval.bestMove.isNullOrBlank()
    val depthSuffix = syncedEval?.depth?.takeIf { isUserTurn && it > 0 }?.let { " d$it" }.orEmpty()
    val bestCellLabel = when {
        !isUserTurn -> "BEST"
        syncedEval?.isSearching == true -> "CALC$depthSuffix"
        else -> "BEST$depthSuffix"
    }
    val bestLabelColor = if (isLockedBest) {
        MissionControlColors.Primary
    } else {
        MissionControlColors.Secondary
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CockpitScoreBadge(
            formattedScore = syncedEval?.formattedScore ?: "0.00",
            mateIn = syncedEval?.mateIn,
            centipawns = syncedEval?.centipawns,
            modifier = Modifier.padding(vertical = 1.dp)
        )

        HudMoveCell(
            label = bestCellLabel,
            move = bestText,
            labelColor = bestLabelColor,
            modifier = Modifier.weight(1f)
        )

        HudMoveCell(
            label = "PONDER",
            move = ponderText,
            labelColor = MissionControlColors.Tertiary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HudMoveCell(
    label: String,
    move: String,
    labelColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MissionControlColors.SurfaceContainerLowest)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(6.dp)
            )
            .padding(horizontal = 7.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = labelColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = move,
            color = MissionControlColors.OnSurface,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 12.5.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun HudControlRow(
    arrowsVisible: Boolean,
    pipBoardVisible: Boolean,
    isPaused: Boolean,
    isCapturing: Boolean,
    onToggleArrows: () -> Unit,
    onShowPipBoard: () -> Unit,
    onResync: () -> Unit,
    onTogglePauseOrReCast: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (pipBoardVisible) {
            HudActionChip(
                icon = if (arrowsVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                label = if (arrowsVisible) "Arrows On" else "Arrows Off",
                contentColor = if (arrowsVisible) {
                    MissionControlColors.Secondary
                } else {
                    MissionControlColors.OnSurfaceVariant
                },
                onClick = onToggleArrows,
                modifier = Modifier.weight(1f)
            )
        } else {
            HudActionChip(
                icon = Icons.Rounded.PictureInPictureAlt,
                label = "Show PiP",
                contentColor = MissionControlColors.Primary,
                onClick = onShowPipBoard,
                modifier = Modifier.weight(1f)
            )
        }

        HudActionChip(
            icon = Icons.Rounded.MyLocation,
            label = "Re-Sync",
            contentColor = MissionControlColors.Primary,
            onClick = onResync,
            modifier = Modifier.weight(1f)
        )

        val showResume = !isCapturing || isPaused
        HudActionChip(
            icon = if (showResume) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
            label = when {
                !isCapturing -> "Re-Cast"
                isPaused -> "Resume"
                else -> "Pause"
            },
            contentColor = if (showResume) {
                MissionControlColors.Primary
            } else {
                MissionControlColors.OnSurface
            },
            onClick = onTogglePauseOrReCast,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HudActionChip(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MissionControlColors.SurfaceContainerLow)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun HudSquareIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
    buttonSize: Dp = 28.dp,
    iconSize: Dp = 16.dp
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(buttonSize)
            .clip(RoundedCornerShape(6.dp))
            .background(MissionControlColors.SurfaceContainerHigh)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}
