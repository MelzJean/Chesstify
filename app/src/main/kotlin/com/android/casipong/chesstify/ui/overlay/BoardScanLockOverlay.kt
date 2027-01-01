package com.android.casipong.chesstify.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class ScanLockPhase {
    SCANNING,
    SYNCHRONIZED
}

private val ScanCyan = Color(0xFF00E5FF)
private val ScanEmerald = Color(0xFF10B981)
private val ScanPillBg = Color(0xD90F172A)

/**
 * Non-interactive, full-screen transparent reticle guiding the user cleanly from
 * automatic 8x8 board search (`SCANNING`) into a 380ms snapped wireframe lock,
 * 450ms vertical scan beam sweep, and 1100ms `✓ SYNCHRONIZED` confirmation fade-out.
 */
@Composable
fun BoardScanLockOverlay(
    phase: ScanLockPhase,
    targetBoardRect: android.graphics.Rect?,
    onLockAnimationFinished: () -> Unit
) {
    val hostView = LocalView.current
    var windowOffsetX by remember { mutableIntStateOf(0) }
    var windowOffsetY by remember { mutableIntStateOf(0) }

    val beamProgress = remember { Animatable(0f) }
    val overallAlpha = remember { Animatable(1f) }

    LaunchedEffect(phase, targetBoardRect) {
        if (phase == ScanLockPhase.SYNCHRONIZED && targetBoardRect != null) {
            overallAlpha.snapTo(1f)
            beamProgress.snapTo(0f)
            val snapWait = launch { delay(220L) }
            val beamJob = launch {
                beamProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing)
                )
            }
            snapWait.join()
            beamJob.join()
            delay(1_100L)
            overallAlpha.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)
            )
            onLockAnimationFinished()
        } else {
            overallAlpha.snapTo(1f)
            beamProgress.snapTo(0f)
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "reticlePulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .alpha(overallAlpha.value)
            .onGloballyPositioned {
                val loc = IntArray(2)
                hostView.getLocationOnScreen(loc)
                windowOffsetX = loc[0]
                windowOffsetY = loc[1]
            }
    ) {
        val density = LocalDensity.current
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val idleSize = minOf(w, h) * 0.82f
        val idleRect = remember(w, h) {
            val l = (w - idleSize) / 2f
            val t = ((h - idleSize) / 2f).coerceAtLeast(0f)
            Rect(l, t, l + idleSize, t + idleSize)
        }

        val desiredRect = if (phase == ScanLockPhase.SYNCHRONIZED && targetBoardRect != null) {
            Rect(
                left = (targetBoardRect.left - windowOffsetX).toFloat(),
                top = (targetBoardRect.top - windowOffsetY).toFloat(),
                right = (targetBoardRect.right - windowOffsetX).toFloat(),
                bottom = (targetBoardRect.bottom - windowOffsetY).toFloat()
            )
        } else {
            idleRect
        }

        val animatedRect by animateRectAsState(
            targetValue = desiredRect,
            animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
            label = "snappedBoardRect"
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            if (phase == ScanLockPhase.SCANNING) {
                drawCornerReticle(
                    rect = animatedRect,
                    color = ScanCyan.copy(alpha = pulseAlpha),
                    strokePx = 3.dp.toPx(),
                    cornerLen = 26.dp.toPx()
                )
            } else {
                drawLockedGridAndSweep(
                    rect = animatedRect,
                    beamFraction = beamProgress.value,
                    borderPx = 2.dp.toPx(),
                    cellStrokePx = 0.9.dp.toPx()
                )
            }
        }

        val topMarginPx = with(density) { 42.dp.toPx() }.roundToInt()
        ScanStatusBadge(
            phase = phase,
            pulseAlpha = pulseAlpha,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, topMarginPx) }
        )
    }
}

@Composable
private fun ScanStatusBadge(
    phase: ScanLockPhase,
    pulseAlpha: Float,
    modifier: Modifier = Modifier
) {
    val accent = if (phase == ScanLockPhase.SYNCHRONIZED) ScanEmerald else ScanCyan
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(ScanPillBg)
            .border(BorderStroke(1.dp, accent.copy(alpha = 0.8f)), RoundedCornerShape(999.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        if (phase == ScanLockPhase.SYNCHRONIZED) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = ScanEmerald,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "SYNCHRONIZED",
                color = ScanEmerald,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                maxLines = 1
            )
        } else {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(ScanCyan.copy(alpha = pulseAlpha))
            )
            Text(
                text = "Scanning board...",
                color = ScanCyan,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
    }
}

private fun DrawScope.drawCornerReticle(
    rect: Rect,
    color: Color,
    strokePx: Float,
    cornerLen: Float
) {
    val corners = listOf(
        Offset(rect.left, rect.top) to (1f to 1f),
        Offset(rect.right, rect.top) to (-1f to 1f),
        Offset(rect.left, rect.bottom) to (1f to -1f),
        Offset(rect.right, rect.bottom) to (-1f to -1f)
    )
    for ((origin, dirs) in corners) {
        val (dx, dy) = dirs
        drawLine(color, origin, Offset(origin.x + dx * cornerLen, origin.y), strokeWidth = strokePx)
        drawLine(color, origin, Offset(origin.x, origin.y + dy * cornerLen), strokeWidth = strokePx)
    }
}

private fun DrawScope.drawLockedGridAndSweep(
    rect: Rect,
    beamFraction: Float,
    borderPx: Float,
    cellStrokePx: Float
) {
    val cellW = rect.width / 8f
    val cellH = rect.height / 8f
    val innerColor = ScanCyan.copy(alpha = 0.45f)

    for (i in 1..7) {
        val vx = rect.left + i * cellW
        drawLine(innerColor, Offset(vx, rect.top), Offset(vx, rect.bottom), strokeWidth = cellStrokePx)
        val hy = rect.top + i * cellH
        drawLine(innerColor, Offset(rect.left, hy), Offset(rect.right, hy), strokeWidth = cellStrokePx)
    }

    drawRect(
        color = ScanCyan,
        topLeft = Offset(rect.left, rect.top),
        size = Size(rect.width, rect.height),
        style = Stroke(width = borderPx)
    )

    if (beamFraction in 0.01f..0.99f) {
        val beamY = rect.top + rect.height * beamFraction
        val bandH = (rect.height * 0.14f).coerceAtLeast(16f)
        val bandTop = (beamY - bandH).coerceAtLeast(rect.top)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, ScanCyan.copy(alpha = 0.36f)),
                startY = bandTop,
                endY = beamY
            ),
            topLeft = Offset(rect.left, bandTop),
            size = Size(rect.width, beamY - bandTop)
        )
        drawLine(
            color = ScanCyan,
            start = Offset(rect.left, beamY),
            end = Offset(rect.right, beamY),
            strokeWidth = 2.dp.toPx()
        )
    }
}
