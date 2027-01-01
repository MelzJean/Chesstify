package com.android.casipong.chesstify.vision.recognition

import android.graphics.Rect
import kotlin.math.roundToInt

/**
 * Cropped inner 92% RGBA patch of a single board square, retaining full piece
 * crowns, finials, and bases while trimming outer grid border lines.
 */
class SquareCrop(
    val row: Int,
    val col: Int,
    val cellBounds: Rect,
    val innerBounds: Rect,
    val width: Int,
    val height: Int,
    val rgbaBytes: ByteArray
)

/**
 * Slices a detected square chessboard [Rect] into 64 inner 92% crops, stripping
 * outer grid borders without clipping tall King/Queen/Bishop tops or bases.
 */
class GridSlicer {

    fun slice(
        frameRgba: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        boardRect: Rect
    ): List<List<SquareCrop>> {
        val cellW = boardRect.width() / 8f
        val cellH = boardRect.height() / 8f

        return List(8) { row ->
            List(8) { col ->
                val cellLeft = (boardRect.left + col * cellW).roundToInt().coerceIn(0, frameWidth - 1)
                val cellTop = (boardRect.top + row * cellH).roundToInt().coerceIn(0, frameHeight - 1)
                val cellRight = (boardRect.left + (col + 1) * cellW).roundToInt().coerceIn(cellLeft + 1, frameWidth)
                val cellBottom = (boardRect.top + (row + 1) * cellH).roundToInt().coerceIn(cellTop + 1, frameHeight)

                val marginX = (cellRight - cellLeft) * INNER_MARGIN_RATIO
                val marginY = (cellBottom - cellTop) * INNER_MARGIN_RATIO
                val innerLeft = (cellLeft + marginX).roundToInt().coerceIn(cellLeft, cellRight - 1)
                val innerTop = (cellTop + marginY).roundToInt().coerceIn(cellTop, cellBottom - 1)
                val innerRight = (cellRight - marginX).roundToInt().coerceIn(innerLeft + 1, cellRight)
                val innerBottom = (cellBottom - marginY).roundToInt().coerceIn(innerTop + 1, cellBottom)

                val cropW = innerRight - innerLeft
                val cropH = innerBottom - innerTop
                val cropBytes = extractPatch(
                    frameRgba = frameRgba,
                    frameWidth = frameWidth,
                    left = innerLeft,
                    top = innerTop,
                    cropW = cropW,
                    cropH = cropH
                )

                SquareCrop(
                    row = row,
                    col = col,
                    cellBounds = Rect(cellLeft, cellTop, cellRight, cellBottom),
                    innerBounds = Rect(innerLeft, innerTop, innerRight, innerBottom),
                    width = cropW,
                    height = cropH,
                    rgbaBytes = cropBytes
                )
            }
        }
    }

    private fun extractPatch(
        frameRgba: ByteArray,
        frameWidth: Int,
        left: Int,
        top: Int,
        cropW: Int,
        cropH: Int
    ): ByteArray {
        val output = ByteArray(cropW * cropH * 4)
        val rowBytes = cropW * 4
        for (y in 0 until cropH) {
            val srcOffset = ((top + y) * frameWidth + left) * 4
            val dstOffset = y * rowBytes
            if (srcOffset + rowBytes <= frameRgba.size) {
                System.arraycopy(frameRgba, srcOffset, output, dstOffset, rowBytes)
            }
        }
        return output
    }

    companion object {
        // 4% margin on each edge trims outer grid dividers while keeping tall King/Queen crowns intact.
        private const val INNER_MARGIN_RATIO = 0.04f
    }
}
