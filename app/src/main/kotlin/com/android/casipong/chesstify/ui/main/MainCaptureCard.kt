package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.ui.components.formatMoveWithPromotion
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.CockpitScoreBadge
import com.android.casipong.chesstify.ui.theme.MissionControlColors
import com.android.casipong.chesstify.vision.capture.CaptureTelemetry
import java.util.Locale

@Composable
internal fun QuickTelemetryBanner(
    evaluation: EngineEvaluation,
    isEngineReady: Boolean,
    engineError: String?,
    modifier: Modifier = Modifier
) {
    val bestText = evaluation.bestMove?.let(::formatMoveWithPromotion) ?: "--"
    val depthText = when {
        !isEngineReady -> engineError ?: "Starting UCI..."
        evaluation.isSearching -> "Depth ${evaluation.depth} • ${evaluation.formattedNps}"
        else -> "Depth ${evaluation.depth}/${evaluation.selectiveDepth} • ${evaluation.formattedNps}"
    }

    CockpitCard(
        containerColor = MissionControlColors.SurfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CockpitScoreBadge(
                    formattedScore = evaluation.formattedScore,
                    mateIn = evaluation.mateIn,
                    centipawns = evaluation.centipawns
                )
                Text(
                    text = "BEST $bestText",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MissionControlColors.OnSurface,
                    maxLines = 1
                )
            }

            Text(
                text = depthText,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                color = MissionControlColors.OnSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
fun ScreenCaptureCard(
    telemetry: CaptureTelemetry,
    onToggleCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isCapturing = telemetry.isCapturing
    val hasStopReason = !isCapturing && !telemetry.stopReason.isNullOrBlank()
    val statusTextColor = when {
        isCapturing -> MissionControlColors.Primary
        hasStopReason -> MissionControlColors.Tertiary
        else -> MissionControlColors.OnSurfaceVariant
    }
    val statusPillText = when {
        isCapturing -> String.format(Locale.US, "LIVE • %.0f FPS", telemetry.fps.coerceAtLeast(1f))
        else -> telemetry.statusLabel.ifBlank { "STOPPED" }
    }

    val summaryText = when {
        isCapturing -> {
            val dims = if (telemetry.frameWidth > 0 && telemetry.frameHeight > 0) {
                " • ${telemetry.frameWidth}×${telemetry.frameHeight}"
            } else {
                ""
            }
            String.format(
                Locale.US,
                "Capturing • %.1f FPS • Delta %.2f%s",
                telemetry.fps,
                telemetry.lastDeltaScore,
                dims
            )
        }
        hasStopReason -> telemetry.stopReason.orEmpty()
        else -> "Zero-disk MediaProjection capture (max 5 FPS)"
    }

    val btnBg = if (isCapturing) MissionControlColors.TertiaryContainer else MissionControlColors.Primary
    val btnFg = if (isCapturing) MissionControlColors.OnTertiaryContainer else MissionControlColors.OnPrimary
    val btnIcon = if (isCapturing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow
    val btnLabel = when {
        isCapturing -> "Stop Screen Capture"
        hasStopReason || telemetry.statusLabel == "PAUSED" -> "Resume Screen Capture"
        else -> "Start Screen Capture"
    }

    CockpitCard(
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cast,
                        contentDescription = null,
                        tint = MissionControlColors.Primary,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(22.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Screen Capture",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasStopReason) {
                                MissionControlColors.Tertiary
                            } else {
                                MissionControlColors.OnSurfaceVariant
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(MissionControlColors.SurfaceContainerHigh)
                        .border(
                            BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                            RoundedCornerShape(999.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = statusPillText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = statusTextColor,
                        maxLines = 1
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(btnBg)
                    .clickable(onClick = onToggleCapture)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Icon(
                    imageVector = btnIcon,
                    contentDescription = null,
                    tint = btnFg,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = btnLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = btnFg
                )
            }
        }
    }
}
