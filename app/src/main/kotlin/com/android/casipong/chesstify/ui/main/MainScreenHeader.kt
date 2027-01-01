package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.MissionControlColors

@Composable
internal fun MainHeaderBar(
    isEngineReady: Boolean,
    onFlipOrientation: () -> Unit,
    onResetBoard: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MissionControlColors.SurfaceContainerLowest)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MissionControlColors.SurfaceContainer)
                        .border(
                            BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                            RoundedCornerShape(8.dp)
                        )
                ) {
                    ChessKnightGlyph(
                        tint = MissionControlColors.Primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column {
                    Text(
                        text = "Chesstify",
                        style = MaterialTheme.typography.headlineMedium,
                        lineHeight = 20.sp
                    )
                    Text(
                        text = "Stockfish UCI",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = MissionControlColors.OnSurfaceVariant
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EngineReadyPill(isReady = isEngineReady)
                HeaderSquareButton(
                    icon = Icons.Rounded.SwapVert,
                    contentDescription = "Flip chessboard",
                    onClick = onFlipOrientation
                )
                HeaderSquareButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Reset position",
                    onClick = onResetBoard
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = MissionControlColors.OutlineVariant)
    }
}

@Composable
private fun HeaderSquareButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MissionControlColors.SurfaceContainer)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = MissionControlColors.OnSurface,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun EngineReadyPill(isReady: Boolean) {
    val dotColor = if (isReady) MissionControlColors.Primary else MissionControlColors.Tertiary
    val label = if (isReady) "UCI READY" else "STARTING"

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MissionControlColors.SurfaceContainer)
            .border(
                BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                RoundedCornerShape(999.dp)
            )
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = dotColor,
            maxLines = 1
        )
    }
}

@Composable
private fun ChessKnightGlyph(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val s = minOf(size.width, size.height)
        val path = Path().apply {
            moveTo(0.18f * s, 0.88f * s)
            lineTo(0.82f * s, 0.88f * s)
            lineTo(0.78f * s, 0.76f * s)
            quadraticTo(0.77f * s, 0.42f * s, 0.64f * s, 0.22f * s)
            lineTo(0.57f * s, 0.10f * s)
            lineTo(0.49f * s, 0.19f * s)
            lineTo(0.42f * s, 0.12f * s)
            lineTo(0.39f * s, 0.22f * s)
            quadraticTo(0.23f * s, 0.32f * s, 0.18f * s, 0.47f * s)
            lineTo(0.26f * s, 0.55f * s)
            lineTo(0.42f * s, 0.46f * s)
            quadraticTo(0.49f * s, 0.57f * s, 0.35f * s, 0.74f * s)
            lineTo(0.22f * s, 0.78f * s)
            close()
        }
        drawPath(path = path, color = tint)
        drawCircle(
            color = MissionControlColors.SurfaceContainer,
            radius = 0.045f * s,
            center = Offset(0.37f * s, 0.33f * s)
        )
    }
}

@Composable
internal fun PromotionPickerDialog(
    onSelectPiece: (Char) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf('q' to "Queen", 'r' to "Rook", 'b' to "Bishop", 'n' to "Knight")
    Dialog(onDismissRequest = onDismiss) {
        CockpitCard(
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Promote Pawn",
                    style = MaterialTheme.typography.titleMedium
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for ((code, name) in options) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MissionControlColors.SurfaceContainerLow)
                                .border(
                                    BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { onSelectPiece(code) }
                                .padding(vertical = 12.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = code.uppercase(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MissionControlColors.Primary
                                )
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
