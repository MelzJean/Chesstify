package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors

@Composable
internal fun CalibrationControlToolbar(
    onNudgeUp: () -> Unit,
    onNudgeDown: () -> Unit,
    onSnapFullWidth: () -> Unit,
    onConfirmLock: () -> Unit,
    onAutoDetect: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(LiquidGlassColors.GlassSurfaceElevated)
                .border(BorderStroke(1.dp, LiquidGlassColors.GlassBorderCyan), RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            CalibrationPillButton(
                icon = Icons.Rounded.ArrowUpward,
                label = "-2px",
                containerColor = Color(0x881E293B),
                contentColor = LiquidGlassColors.TextPrimary,
                onClick = onNudgeUp
            )
            CalibrationPillButton(
                icon = Icons.Rounded.ArrowDownward,
                label = "+2px",
                containerColor = Color(0x881E293B),
                contentColor = LiquidGlassColors.TextPrimary,
                onClick = onNudgeDown
            )
            CalibrationPillButton(
                icon = Icons.Rounded.FitScreen,
                label = "Full Width",
                containerColor = Color(0x881E293B),
                contentColor = LiquidGlassColors.CyanAccent,
                onClick = onSnapFullWidth
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(LiquidGlassColors.GlassSurfaceElevated)
                .border(BorderStroke(1.dp, LiquidGlassColors.GlassBorderCyan), RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            CalibrationPillButton(
                icon = Icons.Rounded.Check,
                label = "Lock Grid",
                containerColor = LiquidGlassColors.CyanAccent,
                contentColor = LiquidGlassColors.BackgroundDeep,
                bold = true,
                onClick = onConfirmLock
            )
            CalibrationPillButton(
                icon = Icons.Rounded.AutoAwesome,
                label = "Auto-Detect",
                containerColor = Color(0x881E293B),
                contentColor = LiquidGlassColors.EmeraldAccent,
                onClick = onAutoDetect
            )
            CalibrationPillButton(
                icon = Icons.Rounded.Close,
                label = "Cancel",
                containerColor = Color(0x881E293B),
                contentColor = LiquidGlassColors.RoseDanger,
                onClick = onCancel
            )
        }
    }
}

@Composable
private fun CalibrationPillButton(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    bold: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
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
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            fontSize = 11.sp,
            maxLines = 1
        )
    }
}
