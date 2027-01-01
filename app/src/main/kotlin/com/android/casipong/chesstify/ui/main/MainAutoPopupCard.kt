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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.android.casipong.chesstify.ui.theme.CockpitCard
import com.android.casipong.chesstify.ui.theme.CockpitToggle
import com.android.casipong.chesstify.ui.theme.MissionControlColors

/**
 * Embedded Auto-Popup & Web-Chess toggle section inside Module 3 (`FloatingOverlayLauncherCard`).
 */
@Composable
internal fun AutoPopupSection(
    hasUsageStatsPermission: Boolean,
    autoPopupEnabled: Boolean,
    includeBrowserPopup: Boolean,
    foregroundPackage: String?,
    onRequestUsageAccess: () -> Unit,
    onToggleAutoPopup: (Boolean) -> Unit,
    onToggleIncludeBrowser: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeArmed = hasUsageStatsPermission && autoPopupEnabled
    val descriptionText = when {
        !hasUsageStatsPermission -> "Usage Access permission required to detect chess apps"
        activeArmed && !foregroundPackage.isNullOrBlank() -> "Armed • Last: $foregroundPackage"
        else -> "Armed for Lichess, Chess.com & Chess Clock"
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "Auto-Popup on Chess Apps",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = descriptionText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (!hasUsageStatsPermission) {
                        MissionControlColors.Tertiary
                    } else {
                        MissionControlColors.OnSurfaceVariant
                    }
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            if (hasUsageStatsPermission) {
                CockpitToggle(
                    checked = autoPopupEnabled,
                    onCheckedChange = onToggleAutoPopup,
                    activeTrackColor = MissionControlColors.Primary,
                    activeThumbColor = MissionControlColors.OnPrimary
                )
            } else {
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
                        text = "LOCKED",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MissionControlColors.Tertiary
                    )
                }
            }
        }

        if (!hasUsageStatsPermission) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MissionControlColors.SurfaceContainerLow)
                    .border(
                        BorderStroke(1.dp, MissionControlColors.OutlineVariant),
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(onClick = onRequestUsageAccess)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    text = "Grant Usage Access",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MissionControlColors.Primary
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Include Chrome / Web Chess Tabs",
                    style = MaterialTheme.typography.bodySmall,
                    color = MissionControlColors.OnSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                CockpitToggle(
                    checked = includeBrowserPopup,
                    onCheckedChange = onToggleIncludeBrowser,
                    activeTrackColor = MissionControlColors.Secondary,
                    activeThumbColor = MissionControlColors.OnSecondary
                )
            }
        }
    }
}

@Composable
fun AutoPopupMonitorCard(
    hasUsageStatsPermission: Boolean,
    autoPopupEnabled: Boolean,
    includeBrowserPopup: Boolean,
    foregroundPackage: String?,
    onRequestUsageAccess: () -> Unit,
    onToggleAutoPopup: (Boolean) -> Unit,
    onToggleIncludeBrowser: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    CockpitCard(
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth()
    ) {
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
