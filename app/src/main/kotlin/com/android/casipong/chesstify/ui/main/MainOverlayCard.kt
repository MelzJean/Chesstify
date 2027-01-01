package com.android.casipong.chesstify.ui.main

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material3.HorizontalDivider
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
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.MissionControlColors

@Composable
fun FloatingOverlayLauncherCard(
    hasOverlayPermission: Boolean,
    isOverlayActive: Boolean,
    overlayMode: OverlayMode,
    onToggleOverlay: () -> Unit,
    onSelectOverlayMode: (OverlayMode) -> Unit,
    hasUsageStatsPermission: Boolean = true,
    autoPopupEnabled: Boolean = false,
    includeBrowserPopup: Boolean = false,
    foregroundPackage: String? = null,
    onRequestUsageAccess: () -> Unit = {},
    onToggleAutoPopup: (Boolean) -> Unit = {},
    onToggleIncludeBrowser: (Boolean) -> Unit = {},
    includeAutoPopupSection: Boolean = true,
    modifier: Modifier = Modifier
) {
    val (chipLabel, chipBg, chipFg) = when {
        !hasOverlayPermission -> Triple(
            "LOCKED",
            MissionControlColors.SurfaceContainerHigh,
            MissionControlColors.Tertiary
        )
        isOverlayActive -> Triple(
            "ACTIVE",
            MissionControlColors.SurfaceVariant,
            MissionControlColors.Primary
        )
        else -> Triple(
            "READY",
            MissionControlColors.SurfaceVariant,
            MissionControlColors.Secondary
        )
    }

    val (btnBg, btnFg) = when {
        !hasOverlayPermission -> MissionControlColors.Primary to MissionControlColors.OnPrimary
        isOverlayActive -> MissionControlColors.TertiaryContainer to MissionControlColors.OnTertiaryContainer
        else -> MissionControlColors.Secondary to MissionControlColors.OnSecondary
    }
    val btnIcon = if (isOverlayActive) Icons.Rounded.Close else Icons.Rounded.PictureInPictureAlt
    val btnLabel = when {
        !hasOverlayPermission -> "Grant Overlay Permission"
        isOverlayActive -> "Stop Floating Overlay"
        else -> "Launch Floating Overlay"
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
                        imageVector = Icons.Rounded.Layers,
                        contentDescription = null,
                        tint = MissionControlColors.Secondary,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(22.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Floating Overlay",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = when {
                                !hasOverlayPermission -> "Display over other apps permission required"
                                isOverlayActive -> "Overlay running over active chess apps"
                                else -> "Ready to float over any chess app"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(chipBg)
                        .border(
                            BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                            RoundedCornerShape(999.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = chipLabel,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = chipFg,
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
                    .clickable(onClick = onToggleOverlay)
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

            if (isOverlayActive) {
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
                    OverlayModeTab(
                        label = "Collapsed HUD",
                        selected = overlayMode == OverlayMode.COMPACT_PILL,
                        onClick = { onSelectOverlayMode(OverlayMode.COMPACT_PILL) },
                        modifier = Modifier.weight(1f)
                    )
                    OverlayModeTab(
                        label = "Expanded HUD",
                        selected = overlayMode == OverlayMode.EXPANDED,
                        onClick = { onSelectOverlayMode(OverlayMode.EXPANDED) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (includeAutoPopupSection) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MissionControlColors.OutlineVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
                AutoPopupSection(
                    hasUsageStatsPermission = hasUsageStatsPermission,
                    autoPopupEnabled = autoPopupEnabled,
                    includeBrowserPopup = includeBrowserPopup,
                    foregroundPackage = foregroundPackage,
                    onRequestUsageAccess = onRequestUsageAccess,
                    onToggleAutoPopup = onToggleAutoPopup,
                    onToggleIncludeBrowser = onToggleIncludeBrowser
                )
            }
        }
    }
}

@Composable
private fun OverlayModeTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) MissionControlColors.SurfaceContainerHigh else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MissionControlColors.Secondary else MissionControlColors.OnSurfaceVariant
        )
    }
}
