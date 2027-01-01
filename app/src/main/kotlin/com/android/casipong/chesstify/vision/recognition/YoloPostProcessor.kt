package com.android.casipong.chesstify.vision.recognition

import android.graphics.Rect
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class YoloBoxDetection(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val classId: Int,
    val confidence: Float,
    val alternatePiece: ChessPiece? = null,
    val alternateConfidence: Float = 0f,
    val nonKingFallbackPiece: ChessPiece? = null,
    val nonKingFallbackConfidence: Float = 0f,
    val whiteKingScore: Float = 0f,
    val blackKingScore: Float = 0f
)

data class YoloBoardDetectionResult(
    val boardRect: Rect,
    val screenGrid: List<List<ChessPiece?>>,
    val highlightGrid: List<List<Boolean>>,
    val confidence: Float,
    val bottomSide: PlayerSide,
    val isManualRoi: Boolean,
    val isStartingFormation: Boolean
)

/**
 * Decodes pre-allocated YOLOv8 output tensors, runs confidence filtering and NMS,
 * un-pads letterboxed crop boxes back to full-frame coordinates, and assembles an 8x8 board state.
 */
internal object YoloPostProcessor {

    const val MODEL_INPUT_SIZE = 640
    const val CONFIDENCE_THRESHOLD = 0.45f
    const val NMS_IOU_THRESHOLD = 0.45f
    private const val MAX_OVERLAY_OVERLAP = 0.45f
    private const val MIN_BOARD_PX = 112
    private const val MIN_BACK_RANK_ALTERNATE_CONFIDENCE = 0.20f
    private const val MIN_KING_DEMOTION_ALTERNATE_CONFIDENCE = 0.12f

    fun decodeAndNms(
        output: Array<FloatArray>,
        channelsFirst: Boolean,
        channelCount: Int,
        anchorCount: Int,
        classToPiece: Map<Int, ChessPiece>,
        boardClassId: Int,
        scale: Float,
        padX: Float,
        padY: Float,
        frameWidth: Int,
        frameHeight: Int,
        inputSize: Int = MODEL_INPUT_SIZE,
        offsetX: Float = 0f,
        offsetY: Float = 0f
    ): Pair<List<YoloBoxDetection>, List<YoloBoxDetection>> {
        val boardBoxes = ArrayList<YoloBoxDetection>(8)
        val pieceBoxes = ArrayList<YoloBoxDetection>(64)

        val sampleLimit = min(anchorCount, 64)
        var maxSampleCoord = 0f
        for (i in 0 until sampleLimit) {
            val cx = readTensorValue(output, channelsFirst, 0, i)
            val cy = readTensorValue(output, channelsFirst, 1, i)
            if (cx > maxSampleCoord) maxSampleCoord = cx
            if (cy > maxSampleCoord) maxSampleCoord = cy
        }
        val coordScale = if (maxSampleCoord <= 2.0f) inputSize.toFloat() else 1f

        val whiteKingClassId = classToPiece.entries.firstOrNull { it.value == ChessPiece.WHITE_KING }?.key ?: -1
        val blackKingClassId = classToPiece.entries.firstOrNull { it.value == ChessPiece.BLACK_KING }?.key ?: -1

        for (i in 0 until anchorCount) {
            var bestClass = -1
            var bestScore = 0f
            var alternatePiece: ChessPiece? = null
            var alternateScore = 0f
            var nonKingFallbackPiece: ChessPiece? = null
            var nonKingFallbackScore = 0f

            for (c in 0 until (channelCount - 4)) {
                val score = readTensorValue(output, channelsFirst, 4 + c, i)
                if (score > bestScore) {
                    bestScore = score
                    bestClass = c
                }
                val mapped = classToPiece[c]
                if (mapped != null && mapped.kind != PieceKind.KING) {
                    if (score > nonKingFallbackScore) {
                        nonKingFallbackScore = score
                        nonKingFallbackPiece = mapped
                    }
                    if (mapped.kind != PieceKind.PAWN && score > alternateScore) {
                        alternateScore = score
                        alternatePiece = mapped
                    }
                }
            }
            if (bestScore < CONFIDENCE_THRESHOLD || bestClass < 0) continue

            val cx = readTensorValue(output, channelsFirst, 0, i) * coordScale
            val cy = readTensorValue(output, channelsFirst, 1, i) * coordScale
            val bw = readTensorValue(output, channelsFirst, 2, i) * coordScale
            val bh = readTensorValue(output, channelsFirst, 3, i) * coordScale
            if (bw <= 1f || bh <= 1f) continue

            val x1 = (((cx - bw * 0.5f) - padX) / scale + offsetX).coerceIn(0f, frameWidth.toFloat())
            val y1 = (((cy - bh * 0.5f) - padY) / scale + offsetY).coerceIn(0f, frameHeight.toFloat())
            val x2 = (((cx + bw * 0.5f) - padX) / scale + offsetX).coerceIn(0f, frameWidth.toFloat())
            val y2 = (((cy + bh * 0.5f) - padY) / scale + offsetY).coerceIn(0f, frameHeight.toFloat())
            if (x2 - x1 < 4f || y2 - y1 < 4f) continue

            val wkScore = if (whiteKingClassId >= 0) {
                readTensorValue(output, channelsFirst, 4 + whiteKingClassId, i)
            } else 0f
            val bkScore = if (blackKingClassId >= 0) {
                readTensorValue(output, channelsFirst, 4 + blackKingClassId, i)
            } else 0f

            val box = YoloBoxDetection(
                x1 = x1,
                y1 = y1,
                x2 = x2,
                y2 = y2,
                classId = bestClass,
                confidence = bestScore,
                alternatePiece = alternatePiece,
                alternateConfidence = alternateScore,
                nonKingFallbackPiece = nonKingFallbackPiece,
                nonKingFallbackConfidence = nonKingFallbackScore,
                whiteKingScore = wkScore,
                blackKingScore = bkScore
            )
            if (bestClass == boardClassId) {
                boardBoxes.add(box)
            } else if (classToPiece.containsKey(bestClass)) {
                pieceBoxes.add(box)
            }
        }

        return applyNms(boardBoxes) to applyNms(pieceBoxes)
    }

    fun assembleBoardResult(
        boardDetections: List<YoloBoxDetection>,
        pieceDetections: List<YoloBoxDetection>,
        classToPiece: Map<Int, ChessPiece>,
        lockedBoardRect: Rect?,
        isManualRoi: Boolean,
        overlayMask: Rect?,
        rgbaBytes: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        orientationDetector: OrientationDetector
    ): YoloBoardDetectionResult? {
        val chosenBoardBox = if (lockedBoardRect == null) {
            boardDetections.firstOrNull { box ->
                val rect = Rect(box.x1.roundToInt(), box.y1.roundToInt(), box.x2.roundToInt(), box.y2.roundToInt())
                val w = rect.width()
                val h = rect.height()
                val aspect = if (max(w, h) > 0) min(w, h).toFloat() / max(w, h).toFloat() else 0f
                w >= MIN_BOARD_PX &&
                    h >= MIN_BOARD_PX &&
                    aspect >= 0.72f &&
                    OverlayBoundsTracker.overlapRatio(rect, overlayMask) <= MAX_OVERLAY_OVERLAP
            }
        } else null

        val boardRect = lockedBoardRect ?: chosenBoardBox?.let {
            Rect(
                it.x1.roundToInt().coerceIn(0, frameWidth - 8),
                it.y1.roundToInt().coerceIn(0, frameHeight - 8),
                it.x2.roundToInt().coerceIn(8, frameWidth),
                it.y2.roundToInt().coerceIn(8, frameHeight)
            )
        } ?: return null

        val cellW = boardRect.width() / 8f
        val cellH = boardRect.height() / 8f
        if (cellW < 8f || cellH < 8f) return null

        val grid = MutableList(8) { MutableList<ChessPiece?>(8) { null } }
        val cellConfidence = Array(8) { FloatArray(8) }
        val whiteKingScores = Array(8) { FloatArray(8) }
        val blackKingScores = Array(8) { FloatArray(8) }
        val nonKingFallbacks = Array(8) { Array<ChessPiece?>(8) { null } }
        val tolX = cellW * 0.15f
        val tolY = cellH * 0.15f

        for (det in pieceDetections) {
            val cx = (det.x1 + det.x2) * 0.5f
            val cy = (det.y1 + det.y2) * 0.5f
            if (cx < boardRect.left - tolX || cx > boardRect.right + tolX ||
                cy < boardRect.top - tolY || cy > boardRect.bottom + tolY
            ) continue

            val col = ((cx - boardRect.left) / cellW).toInt().coerceIn(0, 7)
            val row = ((cy - boardRect.top) / cellH).toInt().coerceIn(0, 7)
            if (det.confidence <= cellConfidence[row][col]) continue

            val rawPiece = classToPiece[det.classId] ?: continue
            val isBackRank = row == 0 || row == 7
            if (isBackRank && rawPiece.kind == PieceKind.PAWN) {
                val alternate = det.alternatePiece?.takeIf {
                    it.side == rawPiece.side &&
                        det.alternateConfidence >= MIN_BACK_RANK_ALTERNATE_CONFIDENCE
                } ?: continue
                grid[row][col] = alternate
            } else {
                grid[row][col] = rawPiece
            }
            cellConfidence[row][col] = det.confidence
            whiteKingScores[row][col] = det.whiteKingScore
            blackKingScores[row][col] = det.blackKingScore
            nonKingFallbacks[row][col] = det.nonKingFallbackPiece?.takeIf {
                it.side == rawPiece.side &&
                    (!isBackRank || it.kind != PieceKind.PAWN) &&
                    det.nonKingFallbackConfidence >= MIN_KING_DEMOTION_ALTERNATE_CONFIDENCE
            }
        }

        YoloKingReconciler.enforceSingleKingPerSide(
            grid = grid,
            cellConfidence = cellConfidence,
            whiteKingScores = whiteKingScores,
            blackKingScores = blackKingScores,
            nonKingFallbacks = nonKingFallbacks
        )

        val finalGrid = grid.map { it.toList() }
        val highlightGrid = YoloKingReconciler.extractAdaptiveHighlights(
            rgbaBytes = rgbaBytes,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            boardRect = boardRect,
            overlayMask = overlayMask
        )
        val bottomSide = orientationDetector.detectBottomSide(finalGrid)
        val isStarting = isStartingGrid(finalGrid)

        var occupiedCount = 0
        var confSum = 0f
        for (r in 0..7) {
            for (c in 0..7) {
                if (finalGrid[r][c] != null) {
                    occupiedCount++
                    confSum += cellConfidence[r][c]
                }
            }
        }
        val pieceConf = if (occupiedCount > 0) confSum / occupiedCount else 0f
        val boardConf = chosenBoardBox?.confidence ?: 1.0f
        val combinedConf = (boardConf * 0.45f + pieceConf * 0.55f).coerceIn(0f, 1f)

        return YoloBoardDetectionResult(
            boardRect = boardRect,
            screenGrid = finalGrid,
            highlightGrid = highlightGrid,
            confidence = combinedConf,
            bottomSide = bottomSide,
            isManualRoi = isManualRoi,
            isStartingFormation = isStarting
        )
    }

    private fun isStartingGrid(grid: List<List<ChessPiece?>>): Boolean {
        for (r in 0..7) {
            val shouldOccupy = r == 0 || r == 1 || r == 6 || r == 7
            for (c in 0..7) {
                if ((grid[r][c] != null) != shouldOccupy) return false
            }
        }
        return true
    }

    private fun applyNms(boxes: List<YoloBoxDetection>): List<YoloBoxDetection> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = ArrayList<YoloBoxDetection>(sorted.size)
        val suppressed = BooleanArray(sorted.size)
        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            for (j in i + 1 until sorted.size) {
                if (!suppressed[j] && iou(a, sorted[j]) > NMS_IOU_THRESHOLD) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    private fun iou(a: YoloBoxDetection, b: YoloBoxDetection): Float {
        val ix1 = max(a.x1, b.x1)
        val iy1 = max(a.y1, b.y1)
        val ix2 = min(a.x2, b.x2)
        val iy2 = min(a.y2, b.y2)
        val inter = max(0f, ix2 - ix1) * max(0f, iy2 - iy1)
        if (inter <= 0f) return 0f
        val areaA = (a.x2 - a.x1) * (a.y2 - a.y1)
        val areaB = (b.x2 - b.x1) * (b.y2 - b.y1)
        val union = areaA + areaB - inter
        return if (union > 0f) inter / union else 0f
    }

    private fun readTensorValue(
        output: Array<FloatArray>,
        channelsFirst: Boolean,
        channel: Int,
        anchor: Int
    ): Float = if (channelsFirst) output[channel][anchor] else output[anchor][channel]
}
