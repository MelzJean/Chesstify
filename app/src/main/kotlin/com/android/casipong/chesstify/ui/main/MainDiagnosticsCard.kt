package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.MissionControlColors

/**
 * Diagnostics & latency trace card matching Module 3 of the Engine & Logs tab.
 */
@Composable
fun DiagnosticsLogCard(
    logPath: String,
    onShareLog: () -> Unit,
    onCopyLog: () -> Unit,
    modifier: Modifier = Modifier
) {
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
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "Diagnostics Log",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Latency trace from capture → sync → engine → arrow, saved on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MissionControlColors.OnSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                MonitoringGlyph(
                    tint = MissionControlColors.Secondary,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp)
                )
            }

            Box(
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
                    text = logPath,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MissionControlColors.Secondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MissionControlColors.Secondary)
                        .clickable(onClick = onShareLog)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        tint = MissionControlColors.OnSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Share",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MissionControlColors.OnSecondary
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MissionControlColors.SurfaceContainerLow)
                        .border(
                            BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                            RoundedCornerShape(8.dp)
                        )
                        .clickable(onClick = onCopyLog)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = MissionControlColors.OnSurface,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Copy",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MissionControlColors.OnSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun MonitoringGlyph(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (minOf(w, h) * 0.10f).coerceAtLeast(1.8f)

        drawLine(
            color = tint.copy(alpha = 0.45f),
            start = Offset(w * 0.10f, h * 0.86f),
            end = Offset(w * 0.90f, h * 0.86f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )

        val trend = Path().apply {
            moveTo(w * 0.12f, h * 0.68f)
            lineTo(w * 0.36f, h * 0.46f)
            lineTo(w * 0.56f, h * 0.60f)
            lineTo(w * 0.86f, h * 0.22f)
        }
        drawPath(
            path = trend,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawCircle(
            color = tint,
            radius = sw * 1.15f,
            center = Offset(w * 0.86f, h * 0.22f)
        )
    }
}
