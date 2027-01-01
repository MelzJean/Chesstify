package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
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
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.ui.components.MiniChessBoardCanvas
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.CockpitToggle
import com.android.casipong.chesstify.ui.theme.MissionControlColors
import com.android.casipong.chesstify.vision.recognition.VisionDetectionResult
import kotlin.math.roundToInt

@Composable
fun VisionDebugPreviewCard(
    enabled: Boolean,
    isCapturing: Boolean,
    syncStatus: SyncStatus,
    detection: VisionDetectionResult,
    onToggleEnabled: (Boolean) -> Unit,
    onAdjustBoardBox: () -> Unit,
    onAutoDetectBoard: () -> Unit,
    onResetBoardLock: () -> Unit,
    modifier: Modifier = Modifier
) {
    val locked = detection.isBoardLocked && detection.snapshot != null
    val statusText = when {
        !isCapturing && syncStatus == SyncStatus.PAUSED ->
            "Paused with preserved board state • Tap Re-Cast to resume"
        !isCapturing -> "Start Screen Capture to preview live recognition"
        locked -> {
            val pct = (detection.confidence * 100f).roundToInt()
            val calibTag = when {
                detection.isNeuralModel -> " • YOLOv8"
                detection.isCalibrated -> " • Live 24×24"
                else -> ""
            }
            val roiTag = if (detection.isManualRoi) " (Manual)" else ""
            "Locked$roiTag: ${detection.boardWidth}×${detection.boardHeight} • " +
                "${detection.bottomSide.displayName} bottom • $pct%$calibTag • ${detection.processingTimeMs}ms"
        }
        detection.frameWidth > 0 ->
            "Scanning ${detection.frameWidth}×${detection.frameHeight} frame (${detection.processingTimeMs}ms)..."
        else -> "Waiting for changed screen frame..."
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = null,
                        tint = if (locked) MissionControlColors.Primary else MissionControlColors.Secondary,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(22.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Vision & Live Sync (${syncStatus.name})",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (locked) {
                                MissionControlColors.Primary
                            } else {
                                MissionControlColors.OnSurfaceVariant
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                CockpitToggle(
                    checked = enabled,
                    onCheckedChange = onToggleEnabled,
                    activeTrackColor = MissionControlColors.Primary,
                    activeThumbColor = MissionControlColors.OnPrimary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VisionActionButton(
                    label = "Adjust",
                    textColor = MissionControlColors.Secondary,
                    onClick = onAdjustBoardBox,
                    modifier = Modifier.weight(1f)
                )
                VisionActionButton(
                    label = "Auto-Detect",
                    textColor = MissionControlColors.Primary,
                    onClick = onAutoDetectBoard,
                    modifier = Modifier.weight(1f)
                )
                VisionActionButton(
                    label = "Reset",
                    textColor = MissionControlColors.Tertiary,
                    onClick = onResetBoardLock,
                    modifier = Modifier.weight(1f)
                )
            }

            if (enabled && detection.snapshot != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MiniChessBoardCanvas(
                        snapshot = detection.snapshot,
                        orientation = detection.bottomSide,
                        showCoordinates = true,
                        cornerRadius = 4.dp,
                        borderColor = MissionControlColors.OutlineVariant,
                        modifier = Modifier.fillMaxWidth(0.72f)
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MissionControlColors.SurfaceContainerLowest)
                        .border(
                            BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                            RoundedCornerShape(8.dp)
                        )
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RAW  ",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MissionControlColors.Secondary
                    )
                    Text(
                        text = detection.snapshot.fen.substringBefore(' '),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MissionControlColors.OnSurface,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun VisionActionButton(
    label: String,
    textColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MissionControlColors.SurfaceContainerLow)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1
        )
    }
}
