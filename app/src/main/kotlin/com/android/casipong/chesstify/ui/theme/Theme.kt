package com.android.casipong.chesstify.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ChesstifyDarkColorScheme = darkColorScheme(
    primary = MissionControlColors.Primary,
    onPrimary = MissionControlColors.OnPrimary,
    primaryContainer = MissionControlColors.PrimaryContainer,
    onPrimaryContainer = MissionControlColors.OnPrimaryContainer,
    secondary = MissionControlColors.Secondary,
    onSecondary = MissionControlColors.OnSecondary,
    secondaryContainer = MissionControlColors.SecondaryContainer,
    onSecondaryContainer = MissionControlColors.OnSecondaryContainer,
    tertiary = MissionControlColors.Tertiary,
    onTertiary = MissionControlColors.OnTertiary,
    tertiaryContainer = MissionControlColors.TertiaryContainer,
    onTertiaryContainer = MissionControlColors.OnTertiaryContainer,
    background = MissionControlColors.Background,
    onBackground = MissionControlColors.OnBackground,
    surface = MissionControlColors.Surface,
    onSurface = MissionControlColors.OnSurface,
    surfaceVariant = MissionControlColors.SurfaceVariant,
    onSurfaceVariant = MissionControlColors.OnSurfaceVariant,
    outline = MissionControlColors.Outline,
    outlineVariant = MissionControlColors.OutlineVariant,
    error = MissionControlColors.Error
)

@Composable
fun ChesstifyTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = ChesstifyDarkColorScheme,
        typography = ChesstifyTypography,
        content = content
    )
}

/**
 * Floating WindowManager overlay surface (Dark Liquid Glass: `0xCC0F172A` + `1.dp` `0x4D38BDF8`).
 */
fun Modifier.liquidGlassSurface(
    shape: Shape = RoundedCornerShape(18.dp),
    borderWidth: Dp = 1.dp
): Modifier = this
    .clip(shape)
    .background(
        brush = Brush.verticalGradient(
            colors = listOf(
                LiquidGlassColors.GlassSurfaceElevated,
                LiquidGlassColors.GlassSurface
            )
        ),
        shape = shape
    )
    .border(
        border = BorderStroke(borderWidth, LiquidGlassColors.GlassBorderCyan),
        shape = shape
    )

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .liquidGlassSurface(shape = shape)
            .padding(contentPadding),
        content = content
    )
}

/**
 * Flat instrumentation card container used across the main 3-tab Mission Control UI.
 */
@Composable
fun CockpitCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MissionControlColors.SurfaceContainer,
    borderColor: Color = MissionControlColors.OutlineVariant,
    shape: Shape = RoundedCornerShape(8.dp),
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(color = containerColor, shape = shape)
            .border(BorderStroke(1.dp, borderColor), shape)
            .padding(contentPadding),
        content = content
    )
}

/**
 * Compact `44x24.dp` cockpit switch matching the Stitch HTML `.cockpit-toggle` component.
 */
@Composable
fun CockpitToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    activeTrackColor: Color = MissionControlColors.Primary,
    activeThumbColor: Color = MissionControlColors.OnPrimary,
    enabled: Boolean = true
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) activeTrackColor else MissionControlColors.SurfaceContainerHighest,
        animationSpec = tween(durationMillis = 120),
        label = "CockpitToggleTrack"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) activeThumbColor else MissionControlColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = 120),
        label = "CockpitToggleThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 0.dp,
        animationSpec = tween(durationMillis = 120),
        label = "CockpitToggleOffset"
    )

    val pillShape = RoundedCornerShape(999.dp)
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .width(44.dp)
            .height(24.dp)
            .clip(pillShape)
            .background(trackColor)
            .then(
                if (!checked) {
                    Modifier.border(BorderStroke(1.dp, MissionControlColors.OutlineVariant), pillShape)
                } else {
                    Modifier
                }
            )
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = 3.dp)
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}

/**
 * Compact filled evaluation readout badge (`+0.30`, `M3`, `-1.25`).
 */
@Composable
fun CockpitScoreBadge(
    formattedScore: String,
    mateIn: Int?,
    centipawns: Int?,
    modifier: Modifier = Modifier
) {
    val isMate = mateIn != null
    val isPositive = (mateIn ?: centipawns ?: 0) >= 0
    val (bgColor, fgColor) = when {
        isMate && isPositive -> MissionControlColors.Primary to MissionControlColors.OnPrimary
        isMate -> MissionControlColors.Tertiary to MissionControlColors.OnTertiary
        else -> MissionControlColors.Secondary to MissionControlColors.OnSecondary
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = formattedScore,
            color = fgColor,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            maxLines = 1
        )
    }
}
