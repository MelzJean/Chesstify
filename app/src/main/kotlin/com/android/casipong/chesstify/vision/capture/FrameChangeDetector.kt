package com.android.casipong.chesstify.vision.capture

import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.vision.recognition.OverlayBoundsTracker
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fast 24x24 pixel-grid delta & settle detector inside the locked [ManualBoardRoi].
 *
 * Uses two-phase baseline commit (`dispatchedRgb` -> `committedRgb`): `committedRgb` only advances
 * when the downstream recognition pipeline actually acquires a frame for processing, guaranteeing
 * that dropped or conflated channel signals never lose a settled chess move.
 */
class FrameChangeDetector(
    private val sampleCols: Int = DEFAULT_SAMPLE_GRID,
    private val sampleRows: Int = DEFAULT_SAMPLE_GRID,
    private val changeThreshold: Float = DEFAULT_CHANGE_THRESHOLD
) {
    data class DeltaResult(
        val changed: Boolean,
        val deltaScore: Float,
        val isHeartbeat: Boolean
    )

    private val stateLock = Any()
    private val sampleCount = sampleCols * sampleRows
    private var committedRgb: IntArray? = null
    private var dispatchedRgb: IntArray? = null
    private var pendingRgb: IntArray? = null
    private var committedMask: BooleanArray? = null
    private var dispatchedMask: BooleanArray? = null
    private var pendingMask: BooleanArray? = null
    private var settledTickStreak = 0
    private val currentRgb = IntArray(sampleCount * 3)
    private val currentMask = BooleanArray(sampleCount)
    private val commitScratchRgb = IntArray(sampleCount * 3)
    private val commitScratchMask = BooleanArray(sampleCount)
    private var lastEmitElapsedMs = 0L
    private var lastRoiKey: String = ""

    val hasPendingChange: Boolean
        get() = synchronized(stateLock) { pendingRgb != null || dispatchedRgb != null }

    fun evaluate(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        boardRoi: ManualBoardRoi?,
        elapsedMs: Long,
        heartbeatIntervalMs: Long = HEARTBEAT_INTERVAL_MS,
        isSynced: Boolean = false,
        syncedHeartbeatIntervalMs: Long = SYNCED_HEARTBEAT_INTERVAL_MS
    ): DeltaResult = synchronized(stateLock) {
        if (width <= 0 || height <= 0 || rgbaBytes.size < width * height * 4) {
            return DeltaResult(changed = false, deltaScore = 0f, isHeartbeat = false)
        }

        val roiKey = buildRoiKey(boardRoi)
        if (roiKey != lastRoiKey) {
            lastRoiKey = roiKey
            committedRgb = null
            dispatchedRgb = null
            pendingRgb = null
            committedMask = null
            dispatchedMask = null
            pendingMask = null
            settledTickStreak = 0
        }

        sampleGridInto(rgbaBytes, width, height, boardRoi, currentRgb, currentMask)

        val baseline = dispatchedRgb ?: committedRgb
        val baselineMask = if (dispatchedRgb != null) dispatchedMask else committedMask
        if (baseline == null) {
            dispatchedRgb = currentRgb.copyOf()
            dispatchedMask = currentMask.copyOf()
            pendingRgb = null
            pendingMask = null
            settledTickStreak = 0
            lastEmitElapsedMs = elapsedMs
            return DeltaResult(changed = true, deltaScore = 1.0f, isHeartbeat = false)
        }

        val (differsFromBaseline, baselineDelta) = compareGrids(
            a = currentRgb,
            b = baseline,
            maskA = currentMask,
            maskB = baselineMask
        )

        if (!differsFromBaseline) {
            pendingRgb = null
            pendingMask = null
            settledTickStreak = 0
            val activeHeartbeatMs = if (isSynced) syncedHeartbeatIntervalMs else heartbeatIntervalMs
            if (activeHeartbeatMs > 0L && (elapsedMs - lastEmitElapsedMs) >= activeHeartbeatMs) {
                lastEmitElapsedMs = elapsedMs
                return DeltaResult(changed = true, deltaScore = baselineDelta, isHeartbeat = true)
            }
            return DeltaResult(changed = false, deltaScore = baselineDelta, isHeartbeat = false)
        }

        val pending = pendingRgb
        if (pending == null) {
            pendingRgb = currentRgb.copyOf()
            pendingMask = currentMask.copyOf()
            settledTickStreak = 0
            return DeltaResult(changed = false, deltaScore = baselineDelta, isHeartbeat = false)
        }

        if (isPieceStillSliding(currentRgb, pending, currentMask, pendingMask)) {
            System.arraycopy(currentRgb, 0, pending, 0, sampleCount * 3)
            pendingMask?.let { System.arraycopy(currentMask, 0, it, 0, sampleCount) }
            settledTickStreak = 0
            return DeltaResult(changed = false, deltaScore = baselineDelta, isHeartbeat = false)
        }

        System.arraycopy(currentRgb, 0, pending, 0, sampleCount * 3)
        pendingMask?.let { System.arraycopy(currentMask, 0, it, 0, sampleCount) }
        settledTickStreak++
        val requiredTicks = if (isSynced) REQUIRED_SYNCED_SETTLED_TICKS else REQUIRED_UNSYNCED_SETTLED_TICKS
        if (settledTickStreak < requiredTicks) {
            return DeltaResult(changed = false, deltaScore = baselineDelta, isHeartbeat = false)
        }

        val staged = dispatchedRgb ?: IntArray(sampleCount * 3).also { dispatchedRgb = it }
        val stagedMask = dispatchedMask ?: BooleanArray(sampleCount).also { dispatchedMask = it }
        System.arraycopy(currentRgb, 0, staged, 0, sampleCount * 3)
        System.arraycopy(currentMask, 0, stagedMask, 0, sampleCount)
        pendingRgb = null
        pendingMask = null
        settledTickStreak = 0
        lastEmitElapsedMs = elapsedMs
        return DeltaResult(changed = true, deltaScore = baselineDelta, isHeartbeat = false)
    }

    /**
     * Records the exact frame snapshot acquired by the recognition consumer as the new settled
     * baseline and clears any staged dispatch marker.
     */
    fun commitConsumedFrame(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        boardRoi: ManualBoardRoi?
    ) = synchronized(stateLock) {
        if (width <= 0 || height <= 0 || rgbaBytes.size < width * height * 4) return
        val roiKey = buildRoiKey(boardRoi)
        if (roiKey != lastRoiKey) {
            lastRoiKey = roiKey
            pendingRgb = null
            settledTickStreak = 0
        }
        sampleGridInto(rgbaBytes, width, height, boardRoi, commitScratchRgb, commitScratchMask)
        val committed = committedRgb ?: IntArray(sampleCount * 3).also { committedRgb = it }
        val committedM = committedMask ?: BooleanArray(sampleCount).also { committedMask = it }
        System.arraycopy(commitScratchRgb, 0, committed, 0, sampleCount * 3)
        System.arraycopy(commitScratchMask, 0, committedM, 0, sampleCount)
        dispatchedRgb = null
        dispatchedMask = null
    }

    /**
     * Reverts any unconsumed staged dispatch back to [committedRgb] so the next settle check
     * re-evaluates the latest screen buffer against the last actually processed frame.
     */
    fun clearUnconsumedDispatch() = synchronized(stateLock) {
        dispatchedRgb = null
        dispatchedMask = null
    }

    /**
     * Clears both committed and staged baselines when a frame was intentionally deferred
     * (e.g., while calibration UI or Chesstify's own Activity was closing) so a static board
     * immediately dispatches once visible.
     */
    fun clearCommittedBaseline() = synchronized(stateLock) {
        committedRgb = null
        dispatchedRgb = null
        pendingRgb = null
        committedMask = null
        dispatchedMask = null
        pendingMask = null
        settledTickStreak = 0
    }

    fun reset() = synchronized(stateLock) {
        committedRgb = null
        dispatchedRgb = null
        pendingRgb = null
        committedMask = null
        dispatchedMask = null
        pendingMask = null
        settledTickStreak = 0
        lastEmitElapsedMs = 0L
        lastRoiKey = ""
    }

    private fun buildRoiKey(boardRoi: ManualBoardRoi?): String =
        if (boardRoi != null && boardRoi.isValid()) {
            "${boardRoi.left},${boardRoi.top},${boardRoi.right},${boardRoi.bottom}"
        } else {
            "FULL"
        }

    private fun sampleGridInto(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        boardRoi: ManualBoardRoi?,
        outRgb: IntArray,
        outMasked: BooleanArray
    ) {
        val roiLeftPx: Int
        val roiTopPx: Int
        val roiWidthPx: Int
        val roiHeightPx: Int
        if (boardRoi != null && boardRoi.isValid()) {
            roiLeftPx = (boardRoi.left * width).roundToInt().coerceIn(0, width - 2)
            roiTopPx = (boardRoi.top * height).roundToInt().coerceIn(0, height - 2)
            val rightPx = (boardRoi.right * width).roundToInt().coerceIn(roiLeftPx + 2, width)
            val bottomPx = (boardRoi.bottom * height).roundToInt().coerceIn(roiTopPx + 2, height)
            roiWidthPx = rightPx - roiLeftPx
            roiHeightPx = bottomPx - roiTopPx
        } else {
            roiLeftPx = 0
            roiTopPx = 0
            roiWidthPx = width
            roiHeightPx = height
        }

        val overlayMask = OverlayBoundsTracker.getFrameRect(width, height)
        val projectedMask = OverlayBoundsTracker.getProjectedFrameMask(width, height)
        val alignToBoardCells = boardRoi != null && boardRoi.isValid() &&
            sampleRows == DEFAULT_SAMPLE_GRID && sampleCols == DEFAULT_SAMPLE_GRID
        var cIdx = 0
        var mIdx = 0
        for (sy in 0 until sampleRows) {
            val yRatio = if (alignToBoardCells) {
                ((sy shr 2) + CELL_INTERIOR_OFFSETS[sy and 3]) * 0.125f
            } else {
                (sy + 0.5f) / sampleRows
            }
            val y = (roiTopPx + yRatio * roiHeightPx).toInt().coerceIn(0, height - 1)
            val rowOffset = y * width * 4
            for (sx in 0 until sampleCols) {
                val xRatio = if (alignToBoardCells) {
                    ((sx shr 2) + CELL_INTERIOR_OFFSETS[sx and 3]) * 0.125f
                } else {
                    (sx + 0.5f) / sampleCols
                }
                val x = (roiLeftPx + xRatio * roiWidthPx).toInt().coerceIn(0, width - 1)
                val masked = OverlayBoundsTracker.isMasked(x, y, overlayMask) ||
                    (projectedMask != null && projectedMask.contains(x, y))
                outMasked[mIdx++] = masked
                if (masked) {
                    outRgb[cIdx++] = 0
                    outRgb[cIdx++] = 0
                    outRgb[cIdx++] = 0
                } else {
                    val px = rowOffset + x * 4
                    outRgb[cIdx++] = rgbaBytes[px].toInt() and 0xFF
                    outRgb[cIdx++] = rgbaBytes[px + 1].toInt() and 0xFF
                    outRgb[cIdx++] = rgbaBytes[px + 2].toInt() and 0xFF
                }
            }
        }
    }

    private fun compareGrids(
        a: IntArray,
        b: IntArray,
        maskA: BooleanArray?,
        maskB: BooleanArray?
    ): Pair<Boolean, Float> {
        var rgbSum = 0L
        var changedSamples = 0
        var activeSamples = 0
        var idx = 0
        for (i in 0 until sampleCount) {
            if ((maskA != null && maskA[i]) || (maskB != null && maskB[i])) {
                idx += 3
                continue
            }
            activeSamples++
            val dr = abs(a[idx] - b[idx])
            val dg = abs(a[idx + 1] - b[idx + 1])
            val db = abs(a[idx + 2] - b[idx + 2])
            idx += 3
            val channelMax = max(dr, max(dg, db))
            rgbSum += channelMax
            if (channelMax >= PIXEL_DIFF_TRIGGER) {
                changedSamples++
            }
        }
        val denom = activeSamples.coerceAtLeast(1) * 255f
        val normalizedDelta = rgbSum.toFloat() / denom
        val differs = normalizedDelta >= changeThreshold || changedSamples >= MIN_CHANGED_SAMPLES
        return differs to normalizedDelta
    }

    private fun isPieceStillSliding(
        a: IntArray,
        b: IntArray,
        maskA: BooleanArray?,
        maskB: BooleanArray?
    ): Boolean {
        var motionSamples = 0
        var idx = 0
        for (i in 0 until sampleCount) {
            if ((maskA != null && maskA[i]) || (maskB != null && maskB[i])) {
                idx += 3
                continue
            }
            val dr = abs(a[idx] - b[idx])
            val dg = abs(a[idx + 1] - b[idx + 1])
            val db = abs(a[idx + 2] - b[idx + 2])
            idx += 3
            val channelMax = max(dr, max(dg, db))
            if (channelMax >= MOTION_DIFF_TRIGGER) {
                motionSamples++
                if (motionSamples >= MIN_MOTION_SAMPLES) return true
            }
        }
        return false
    }

    companion object {
        private const val DEFAULT_SAMPLE_GRID = 32
        private const val DEFAULT_CHANGE_THRESHOLD = 0.0014f
        private const val PIXEL_DIFF_TRIGGER = 14
        private const val MIN_CHANGED_SAMPLES = 2
        private const val MOTION_DIFF_TRIGGER = 24
        private const val MIN_MOTION_SAMPLES = 2
        private const val REQUIRED_UNSYNCED_SETTLED_TICKS = 1
        private const val REQUIRED_SYNCED_SETTLED_TICKS = 1
        private const val HEARTBEAT_INTERVAL_MS = 250L
        private const val SYNCED_HEARTBEAT_INTERVAL_MS = 900L
        private val CELL_INTERIOR_OFFSETS = floatArrayOf(0.22f, 0.41f, 0.59f, 0.78f)
    }
}
