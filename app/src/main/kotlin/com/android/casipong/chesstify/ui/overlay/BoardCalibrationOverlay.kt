package com.android.casipong.chesstify.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.ui.theme.LiquidGlassColors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Full-display (`MATCH_PARENT`) calibration overlay loading any saved [ManualBoardRoi],
 * supporting vertical/horizontal drag, -2px/+2px Up/Down nudges, 100% screen-width
 * resizing, and 1-tap Full-Width snapping.
 */
@Composable
fun BoardCalibrationBoxContent(
    initialRoi: ManualBoardRoi?,
    displayWidthPx: Int,
    displayHeightPx: Int,
    onConfirmLock: (ManualBoardRoi) -> Unit,
    onAutoDetect: () -> Unit,
    onCancel: () -> Unit
) {
    val hostView = LocalView.current
    var windowOffsetX by remember { mutableIntStateOf(0) }
    var windowOffsetY by remember { mutableIntStateOf(0) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x33020617))
            .onGloballyPositioned {
                val loc = IntArray(2)
                hostView.getLocationOnScreen(loc)
                windowOffsetX = loc[0]
                windowOffsetY = loc[1]
            }
    ) {
        val density = LocalDensity.current
        val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val dispW = displayWidthPx.toFloat().coerceAtLeast(containerW)
        val dispH = displayHeightPx.toFloat().coerceAtLeast(containerH)

        val maxSquarePx = minOf(containerW, containerH)
        val minSquarePx = (containerW * 0.35f).coerceIn(140f, maxSquarePx)

        var boxSizePx by remember(containerW, containerH, initialRoi) {
            val restoredSize = if (initialRoi != null && initialRoi.isValid()) {
                ((initialRoi.right - initialRoi.left) * dispW).coerceIn(minSquarePx, maxSquarePx)
            } else {
                maxSquarePx
            }
            mutableFloatStateOf(restoredSize)
        }
        var boxLeftPx by remember(containerW, containerH, initialRoi, windowOffsetX) {
            val restoredLeft = if (initialRoi != null && initialRoi.isValid()) {
                (initialRoi.left * dispW - windowOffsetX).coerceIn(0f, (containerW - boxSizePx).coerceAtLeast(0f))
            } else {
                ((containerW - boxSizePx) / 2f).coerceAtLeast(0f)
            }
            mutableFloatStateOf(restoredLeft)
        }
        var boxTopPx by remember(containerW, containerH, initialRoi, windowOffsetY) {
            val restoredTop = if (initialRoi != null && initialRoi.isValid()) {
                (initialRoi.top * dispH - windowOffsetY).coerceIn(0f, (containerH - boxSizePx).coerceAtLeast(0f))
            } else {
                ((containerH - boxSizePx) / 2f).coerceAtLeast(0f)
            }
            mutableFloatStateOf(restoredTop)
        }

        val boxSizeDp = with(density) { boxSizePx.toDp() }
        val pillMarginPx = with(density) { 12.dp.toPx() }
        val pillHeightPx = with(density) { 92.dp.toPx() }
        val preferredPillTop = boxTopPx + boxSizePx + pillMarginPx
        val pillTopPx = if (preferredPillTop + pillHeightPx <= containerH - pillMarginPx) {
            preferredPillTop
        } else {
            (containerH - pillHeightPx - pillMarginPx * 2f).coerceAtLeast(pillMarginPx)
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(boxLeftPx.roundToInt(), boxTopPx.roundToInt()) }
                .size(boxSizeDp)
                .border(BorderStroke(2.dp, LiquidGlassColors.CyanAccent))
                .background(Color(0x1838BDF8))
                .pointerInput(containerW, containerH) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        boxLeftPx = (boxLeftPx + dragAmount.x).coerceIn(0f, (containerW - boxSizePx).coerceAtLeast(0f))
                        boxTopPx = (boxTopPx + dragAmount.y).coerceIn(0f, (containerH - boxSizePx).coerceAtLeast(0f))
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stepX = size.width / 8f
                val stepY = size.height / 8f
                for (i in 1..7) {
                    drawLine(
                        color = LiquidGlassColors.CyanAccent.copy(alpha = 0.7f),
                        start = Offset(i * stepX, 0f),
                        end = Offset(i * stepX, size.height),
                        strokeWidth = 1.5f
                    )
                    drawLine(
                        color = LiquidGlassColors.CyanAccent.copy(alpha = 0.7f),
                        start = Offset(0f, i * stepY),
                        end = Offset(size.width, i * stepY),
                        strokeWidth = 1.5f
                    )
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(36.dp)
                    .clip(RoundedCornerShape(topStart = 10.dp))
                    .background(LiquidGlassColors.GlassSurfaceElevated)
                    .border(BorderStroke(1.dp, LiquidGlassColors.CyanAccent), RoundedCornerShape(topStart = 10.dp))
                    .pointerInput(containerW, containerH) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            val delta = if (abs(dragAmount.x) >= abs(dragAmount.y)) dragAmount.x else dragAmount.y
                            val nextSize = (boxSizePx + delta).coerceIn(minSquarePx, maxSquarePx)
                            boxSizePx = nextSize
                            boxLeftPx = boxLeftPx.coerceIn(0f, (containerW - nextSize).coerceAtLeast(0f))
                            boxTopPx = boxTopPx.coerceIn(0f, (containerH - nextSize).coerceAtLeast(0f))
                        }
                    }
            ) {
                Icon(
                    imageVector = Icons.Rounded.OpenInFull,
                    contentDescription = "Resize board box",
                    tint = LiquidGlassColors.CyanAccent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        CalibrationControlToolbar(
            onNudgeUp = {
                boxTopPx = (boxTopPx - 2f).coerceIn(0f, (containerH - boxSizePx).coerceAtLeast(0f))
            },
            onNudgeDown = {
                boxTopPx = (boxTopPx + 2f).coerceIn(0f, (containerH - boxSizePx).coerceAtLeast(0f))
            },
            onSnapFullWidth = {
                val snapSize = minOf(dispW, containerW, containerH)
                boxSizePx = snapSize
                boxLeftPx = (0f - windowOffsetX).coerceIn(0f, (containerW - snapSize).coerceAtLeast(0f))
                boxTopPx = (((dispH - snapSize) / 2f) - windowOffsetY)
                    .coerceIn(0f, (containerH - snapSize).coerceAtLeast(0f))
            },
            onConfirmLock = {
                val absLeft = (windowOffsetX + boxLeftPx).coerceIn(0f, dispW)
                val absTop = (windowOffsetY + boxTopPx).coerceIn(0f, dispH)
                onConfirmLock(
                    ManualBoardRoi(
                        left = (absLeft / dispW).coerceIn(0f, 1f),
                        top = (absTop / dispH).coerceIn(0f, 1f),
                        right = ((absLeft + boxSizePx) / dispW).coerceIn(0f, 1f),
                        bottom = ((absTop + boxSizePx) / dispH).coerceIn(0f, 1f),
                        isManual = true
                    )
                )
            },
            onAutoDetect = onAutoDetect,
            onCancel = onCancel,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, pillTopPx.roundToInt()) }
        )
    }
}
