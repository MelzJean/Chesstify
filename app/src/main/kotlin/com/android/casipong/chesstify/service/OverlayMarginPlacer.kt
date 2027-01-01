package com.android.casipong.chesstify.service

import android.graphics.Rect
import com.android.casipong.chesstify.core.model.OverlayMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Computes clear-margin screen coordinates so neither `COMPACT_PILL` nor `EXPANDED`
 * obscures squares on the active chessboard unless dragged there by the user.
 */
internal object OverlayMarginPlacer {

    fun defaultInitialPosition(density: Float): Pair<Int, Int> {
        val x = (12f * density).roundToInt()
        val y = (44f * density).roundToInt()
        return x to y
    }

    fun overlapsBoard(
        overlayX: Int,
        overlayY: Int,
        overlayW: Int,
        overlayH: Int,
        boardRect: Rect,
        padPx: Int
    ): Boolean {
        val left = overlayX - padPx
        val top = overlayY - padPx
        val right = overlayX + overlayW + padPx
        val bottom = overlayY + overlayH + padPx
        return left < boardRect.right &&
            right > boardRect.left &&
            top < boardRect.bottom &&
            bottom > boardRect.top
    }

    fun computeClearPosition(
        mode: OverlayMode,
        cardW: Int,
        cardH: Int,
        boardRect: Rect,
        screenW: Int,
        screenH: Int,
        density: Float
    ): Pair<Int, Int> {
        val topSafe = (36f * density).roundToInt()
        val bottomSafe = (24f * density).roundToInt()
        val sideSafe = (12f * density).roundToInt()
        val gap = (8f * density).roundToInt()

        val spaceAbove = boardRect.top - topSafe - gap
        val spaceBelow = (screenH - bottomSafe) - (boardRect.bottom + gap)
        val spaceLeft = boardRect.left - sideSafe - gap
        val spaceRight = (screenW - sideSafe) - (boardRect.right + gap)

        val (targetX, targetY) = if (mode == OverlayMode.COMPACT_PILL) {
            when {
                spaceAbove >= cardH -> sideSafe to (boardRect.top - cardH - gap).coerceAtLeast(topSafe)
                spaceBelow >= cardH -> sideSafe to (boardRect.bottom + gap)
                spaceRight >= cardW -> (boardRect.right + gap) to topSafe
                spaceLeft >= cardW -> (boardRect.left - cardW - gap).coerceAtLeast(sideSafe) to topSafe
                else -> sideSafe to topSafe
            }
        } else {
            when {
                spaceAbove >= cardH -> sideSafe to (boardRect.top - cardH - gap).coerceAtLeast(topSafe)
                spaceBelow >= cardH -> sideSafe to (boardRect.bottom + gap)
                spaceRight >= cardW -> (boardRect.right + gap) to topSafe
                spaceLeft >= cardW -> (boardRect.left - cardW - gap).coerceAtLeast(sideSafe) to topSafe
                spaceAbove >= spaceBelow -> sideSafe to (boardRect.top - cardH - gap).coerceAtLeast(0)
                else -> sideSafe to (boardRect.bottom + gap).coerceAtMost((screenH - cardH).coerceAtLeast(0))
            }
        }

        val clampedX = targetX.coerceIn(0, (screenW - cardW).coerceAtLeast(0))
        val clampedY = targetY.coerceIn(0, (screenH - cardH).coerceAtLeast(0))
        return clampedX to clampedY
    }

    enum class PipCorner {
        TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
    }

    /** Returns the exact screen coordinates of a corner-snapped PiP window. */
    fun cornerPosition(
        corner: PipCorner,
        cardW: Int,
        cardH: Int,
        screenW: Int,
        screenH: Int,
        density: Float
    ): Pair<Int, Int> {
        val sideSafe = (8f * density).roundToInt()
        val topSafe = (36f * density).roundToInt()
        val bottomSafe = (16f * density).roundToInt()
        val x = if (corner == PipCorner.TOP_LEFT || corner == PipCorner.BOTTOM_LEFT) {
            sideSafe
        } else {
            (screenW - cardW - sideSafe).coerceAtLeast(0)
        }
        val y = if (corner == PipCorner.TOP_LEFT || corner == PipCorner.TOP_RIGHT) {
            topSafe
        } else {
            (screenH - cardH - bottomSafe).coerceAtLeast(0)
        }
        return x to y
    }

    /** Picks the corner with the least overlap with the detected chessboard. */
    fun bestCornerForBoard(
        boardRect: Rect,
        cardW: Int,
        cardH: Int,
        screenW: Int,
        screenH: Int,
        density: Float
    ): PipCorner {
        val pad = (8f * density).roundToInt()
        return PipCorner.entries.minByOrNull { corner ->
            val (x, y) = cornerPosition(corner, cardW, cardH, screenW, screenH, density)
            val overlapW = max(0, min(x + cardW + pad, boardRect.right) - max(x - pad, boardRect.left))
            val overlapH = max(0, min(y + cardH + pad, boardRect.bottom) - max(y - pad, boardRect.top))
            overlapW * overlapH
        } ?: PipCorner.TOP_RIGHT
    }
}
