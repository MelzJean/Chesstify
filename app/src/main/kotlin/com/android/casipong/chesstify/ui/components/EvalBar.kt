package com.android.casipong.chesstify.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * Animated vertical centipawn / mate advantage bar.
 *
 * [centipawns] and [mateIn] are expected in White's perspective (+ favors White).
 */
@Composable
fun EvalBar(
    centipawns: Int?,
    mateIn: Int?,
    orientation: PlayerSide,
    modifier: Modifier = Modifier,
    barWidth: Dp = 32.dp,
    cornerRadius: Dp = if (barWidth < 20.dp) 6.dp else 4.dp,
    borderColor: Color = LiquidGlassColors.GlassBorderCyan,
    showLabel: Boolean = true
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
        label = "EvalBarWhiteFraction"
    )

    val scoreLabel = remember(displayCp, displayMate) {
        formatCompactScore(displayCp, displayMate)
    }

    val whiteLeading = targetWhiteFraction >= 0.5f
    val labelAtBottom = (orientation == PlayerSide.WHITE) == whiteLeading
    val labelColor = if (whiteLeading) {
        LiquidGlassColors.EvalBarBlack
    } else {
        LiquidGlassColors.TextPrimary
    }

    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .width(barWidth)
            .clip(shape)
            .border(BorderStroke(1.dp, borderColor), shape)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = LiquidGlassColors.EvalBarBlack)

            val whiteHeight = size.height * animatedWhiteFraction
            val whiteTop = if (orientation == PlayerSide.WHITE) {
                size.height - whiteHeight
            } else {
                0f
            }

            drawRect(
                color = LiquidGlassColors.EvalBarWhite,
                topLeft = Offset(0f, whiteTop),
                size = Size(size.width, whiteHeight)
            )

            // 50% equilibrium tick line
            val midY = size.height / 2f
            drawLine(
                color = borderColor.copy(alpha = 0.7f),
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 1.5f
            )
        }

        if (showLabel) {
            Text(
                text = scoreLabel,
                color = labelColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier
                    .align(if (labelAtBottom) Alignment.BottomCenter else Alignment.TopCenter)
                    .padding(vertical = 4.dp, horizontal = 1.dp)
            )
        }
    }
}

internal fun computeWhiteFraction(centipawns: Int?, mateIn: Int?): Float {
    if (mateIn != null) {
        return when {
            mateIn > 0 -> 1.0f
            mateIn < 0 -> 0.0f
            else -> 0.5f
        }
    }
    if (centipawns == null) return 0.5f
    val cp = centipawns.toDouble()
    val winChance = 2.0 / (1.0 + exp(-0.00368208 * cp)) - 1.0
    return (0.5 + 0.5 * winChance).toFloat().coerceIn(0.02f, 0.98f)
}

internal fun formatCompactScore(centipawns: Int?, mateIn: Int?): String {
    if (mateIn != null) {
        return if (mateIn > 0) "M$mateIn" else "-M${abs(mateIn)}"
    }
    if (centipawns == null) return "0.0"
    val pawns = centipawns / 100.0
    return if (abs(pawns) >= 10.0) {
        String.format(Locale.US, "%+.0f", pawns)
    } else {
        String.format(Locale.US, "%+.1f", pawns)
    }
}
