package com.android.casipong.chesstify.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors

/**
 * Compact animated horizontal centipawn / mate advantage bar for the PiP board footer.
 *
 * [centipawns] and [mateIn] are in White's perspective (+ favors White).
 */
@Composable
fun HorizontalEvalBar(
    centipawns: Int?,
    mateIn: Int?,
    orientation: PlayerSide,
    modifier: Modifier = Modifier,
    barHeight: Dp = 5.dp,
    cornerRadius: Dp = 2.dp,
    borderColor: Color = LiquidGlassColors.GlassBorderCyan,
    showLabel: Boolean = false
) {
    var lastKnownCp by remember { mutableStateOf<Int?>(null) }
    var lastKnownMate by remember { mutableStateOf<Int?>(null) }
    if (centipawns != null || mateIn != null) {
        lastKnownCp = centipawns
        lastKnownMate = mateIn
    }
    val displayCp = centipawns ?: lastKnownCp
    val displayMate = mateIn ?: lastKnownMate
    val targetWhiteFraction = remember(displayCp, displayMate) {
        computeWhiteFraction(displayCp, displayMate)
    }
    val animatedWhiteFraction by animateFloatAsState(
        targetValue = targetWhiteFraction,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "HorizontalEvalBarWhiteFraction"
    )
    val scoreLabel = remember(displayCp, displayMate) {
        formatCompactScore(displayCp, displayMate)
    }
    val whiteLeading = targetWhiteFraction >= 0.5f
    val labelColor = if (whiteLeading) LiquidGlassColors.EvalBarBlack else LiquidGlassColors.TextPrimary
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
            .clip(shape)
            .border(BorderStroke(1.dp, borderColor), shape)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = LiquidGlassColors.EvalBarBlack)
            val whiteWidth = size.width * animatedWhiteFraction
            val whiteLeft = if (orientation == PlayerSide.WHITE) 0f else size.width - whiteWidth
            drawRect(
                color = LiquidGlassColors.EvalBarWhite,
                topLeft = Offset(whiteLeft, 0f),
                size = Size(whiteWidth, size.height)
            )
            val midX = size.width / 2f
            drawLine(
                color = borderColor.copy(alpha = 0.7f),
                start = Offset(midX, 0f),
                end = Offset(midX, size.height),
                strokeWidth = 1f
            )
        }
        if (showLabel) {
            Text(
                text = scoreLabel,
                color = labelColor,
                fontSize = 7.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}
