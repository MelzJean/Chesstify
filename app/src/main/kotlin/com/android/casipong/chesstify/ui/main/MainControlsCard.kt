package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.MissionControlColors
import kotlin.math.roundToInt

@Composable
fun PlayStyleMovetimeCard(
    moveTimeMs: Int,
    playStyle: PlayStyle,
    onMoveTimeChanged: (Int) -> Unit,
    onPlayStyleSelected: (PlayStyle) -> Unit,
    modifier: Modifier = Modifier
) {
    CockpitCard(
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Play Style",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = playStyle.label,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MissionControlColors.Primary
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
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PlayStyle.entries.forEach { style ->
                        val selected = style == playStyle
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (selected) {
                                        MissionControlColors.SurfaceContainerHigh
                                    } else {
                                        Color.Transparent
                                    }
                                )
                                .clickable { onPlayStyleSelected(style) }
                                .padding(vertical = 8.dp)
                        ) {
                            Text(
                                text = style.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selected) {
                                    MissionControlColors.Primary
                                } else {
                                    MissionControlColors.OnSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = MissionControlColors.OutlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Engine Movetime",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "$moveTimeMs ms",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = MissionControlColors.Secondary
                    )
                }

                Slider(
                    value = moveTimeMs.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(
                            MainUiState.MIN_MOVETIME_MS,
                            MainUiState.MAX_MOVETIME_MS
                        )
                        onMoveTimeChanged(snapped)
                    },
                    valueRange = MainUiState.MIN_MOVETIME_MS.toFloat()..MainUiState.MAX_MOVETIME_MS.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = MissionControlColors.Secondary,
                        activeTrackColor = MissionControlColors.Secondary,
                        inactiveTrackColor = MissionControlColors.SurfaceContainerLowest
                    )
                )
            }
        }
    }
}

@Composable
fun FenPositionCard(
    fenInput: String,
    fenError: String?,
    onFenInputChanged: (String) -> Unit,
    onLoadFen: () -> Unit,
    onPasteFen: () -> Unit,
    onCopyFen: () -> Unit,
    onReanalyze: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val borderColor = when {
        fenError != null -> MissionControlColors.Tertiary
        isFocused -> MissionControlColors.Secondary
        else -> MissionControlColors.OutlineVariant
    }

    CockpitCard(
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "FEN Position",
                style = MaterialTheme.typography.titleMedium
            )

            BasicTextField(
                value = fenInput,
                onValueChange = onFenInputChanged,
                singleLine = true,
                interactionSource = interactionSource,
                cursorBrush = SolidColor(MissionControlColors.Secondary),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MissionControlColors.OnSurface
                ),
                decorationBox = { innerTextField ->
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MissionControlColors.SurfaceContainerLowest)
                            .border(BorderStroke(1.dp, borderColor), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 10.dp)
                    ) {
                        if (fenInput.isEmpty()) {
                            Text(
                                text = "Paste or type 6-field FEN...",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = MissionControlColors.OnSurfaceVariant
                            )
                        }
                        innerTextField()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (fenError != null) {
                Text(
                    text = fenError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MissionControlColors.Tertiary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MissionControlColors.Secondary)
                        .clickable(onClick = onLoadFen)
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = "Load FEN",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MissionControlColors.OnSecondary
                    )
                }

                GlassIconAction(
                    onClick = onPasteFen,
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = "Paste FEN",
                            tint = MissionControlColors.OnSurface,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                GlassIconAction(
                    onClick = onCopyFen,
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy FEN",
                            tint = MissionControlColors.OnSurface,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                GlassIconAction(
                    onClick = onReanalyze,
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Evaluate FEN",
                            tint = MissionControlColors.Primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
            }
        }
    }
}
