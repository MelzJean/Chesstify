package com.android.casipong.chesstify.vision.recognition

import android.graphics.Rect
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class NormalizedOverlayBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun toFrameRect(frameWidth: Int, frameHeight: Int, padPx: Int = 4): Rect {
        val l = ((left * frameWidth).roundToInt() - padPx).coerceIn(0, frameWidth)
        val t = ((top * frameHeight).roundToInt() - padPx).coerceIn(0, frameHeight)
        val r = ((right * frameWidth).roundToInt() + padPx).coerceIn(l, frameWidth)
        val b = ((bottom * frameHeight).roundToInt() + padPx).coerceIn(t, frameHeight)
        return Rect(l, t, r, b)
    }
}

internal data class NormalizedSegmentMask(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val radiusNorm: Float
)

internal class FrameSegmentPx(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val radiusSq: Float
)

internal class FrameProjectedMask(
    private val segments: List<FrameSegmentPx>,
    private val rects: List<Rect>
) {
    fun contains(x: Int, y: Int): Boolean {
        val fx = x.toFloat()
        val fy = y.toFloat()
        for (i in segments.indices) {
            val s = segments[i]
            if (pointToSegmentDistSq(fx, fy, s.x1, s.y1, s.x2, s.y2) <= s.radiusSq) {
                return true
            }
        }
        for (i in rects.indices) {
            val r = rects[i]
            if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) {
                return true
            }
        }
        return false
    }

    private fun pointToSegmentDistSq(
        px: Float,
        py: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float {
        val vx = x2 - x1
        val vy = y2 - y1
        val wx = px - x1
        val wy = py - y1
        val lenSq = vx * vx + vy * vy
        if (lenSq <= 1f) {
            return wx * wx + wy * wy
        }
        val t = ((wx * vx + wy * vy) / lenSq).coerceIn(0f, 1f)
        val dx = px - (x1 + t * vx)
        val dy = py - (y1 + t * vy)
        return dx * dx + dy * dy
    }
}

/**
 * Publishes the live screen-space bounds of the floating HUD card and any click-through projected
 * move arrows / eval bar / promotion badge (plus a 450ms trailing drain mask when arrows change or
 * turn off) so `MediaProjection` vision stages ignore Chesstify's own pixels without self-triggering.
 */
object OverlayBoundsTracker {

    private const val TRAIL_RETENTION_MS = 450L
    private val maskLock = Any()

    @Volatile
    private var currentBounds: NormalizedOverlayBounds? = null

    @Volatile
    private var pipBounds: NormalizedOverlayBounds? = null

    private var projectedBest: NormalizedSegmentMask? = null
    private var projectedPromoBounds: NormalizedOverlayBounds? = null
    private var projectedEvalBarBounds: NormalizedOverlayBounds? = null

    private var trailingBest: NormalizedSegmentMask? = null
    private var trailingPromoBounds: NormalizedOverlayBounds? = null
    private var trailingEvalBarBounds: NormalizedOverlayBounds? = null
    private var trailingExpiresAtMs: Long = 0L

    fun update(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        screenWidth: Int,
        screenHeight: Int
    ) {
        if (width <= 0 || height <= 0 || screenWidth <= 0 || screenHeight <= 0) return
        currentBounds = NormalizedOverlayBounds(
            left = (x.toFloat() / screenWidth).coerceIn(0f, 1f),
            top = (y.toFloat() / screenHeight).coerceIn(0f, 1f),
            right = ((x + width).toFloat() / screenWidth).coerceIn(0f, 1f),
            bottom = ((y + height).toFloat() / screenHeight).coerceIn(0f, 1f)
        )
    }

    internal fun updateProjectedGraphics(
        bestSegment: NormalizedSegmentMask?,
        promoBounds: NormalizedOverlayBounds?,
        evalBarBounds: NormalizedOverlayBounds?
    ) = synchronized(maskLock) {
        val now = SystemClock.elapsedRealtime()
        var changed = false
        if (projectedBest != null && projectedBest != bestSegment) {
            trailingBest = projectedBest
            changed = true
        }
        if (projectedPromoBounds != null && projectedPromoBounds != promoBounds) {
            trailingPromoBounds = projectedPromoBounds
            changed = true
        }
        if (projectedEvalBarBounds != null && projectedEvalBarBounds != evalBarBounds) {
            trailingEvalBarBounds = projectedEvalBarBounds
            changed = true
        }
        if (changed) {
            trailingExpiresAtMs = now + TRAIL_RETENTION_MS
        }
        projectedBest = bestSegment
        projectedPromoBounds = promoBounds
        projectedEvalBarBounds = evalBarBounds
    }

    fun clearProjectedGraphics() = synchronized(maskLock) {
        val hadAny = projectedBest != null ||
            projectedPromoBounds != null ||
            projectedEvalBarBounds != null
        if (hadAny) {
            if (projectedBest != null) trailingBest = projectedBest
            if (projectedPromoBounds != null) trailingPromoBounds = projectedPromoBounds
            if (projectedEvalBarBounds != null) trailingEvalBarBounds = projectedEvalBarBounds
            trailingExpiresAtMs = SystemClock.elapsedRealtime() + TRAIL_RETENTION_MS
        }
        projectedBest = null
        projectedPromoBounds = null
        projectedEvalBarBounds = null
    }

    fun updatePipBounds(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        screenWidth: Int,
        screenHeight: Int
    ) {
        if (width <= 0 || height <= 0 || screenWidth <= 0 || screenHeight <= 0) return
        pipBounds = NormalizedOverlayBounds(
            left = (x.toFloat() / screenWidth).coerceIn(0f, 1f),
            top = (y.toFloat() / screenHeight).coerceIn(0f, 1f),
            right = ((x + width).toFloat() / screenWidth).coerceIn(0f, 1f),
            bottom = ((y + height).toFloat() / screenHeight).coerceIn(0f, 1f)
        )
    }

    fun clearPipBounds() {
        pipBounds = null
    }

    fun getFrameRect(frameWidth: Int, frameHeight: Int): Rect? {
        return currentBounds?.toFrameRect(frameWidth, frameHeight)
    }

    internal fun getProjectedFrameMask(frameWidth: Int, frameHeight: Int): FrameProjectedMask? =
        synchronized(maskLock) {
            val now = SystemClock.elapsedRealtime()
            val includeTrail = now <= trailingExpiresAtMs
            if (!includeTrail && trailingExpiresAtMs > 0L) {
                trailingBest = null
                trailingPromoBounds = null
                trailingEvalBarBounds = null
                trailingExpiresAtMs = 0L
            }

            val maxDim = max(frameWidth, frameHeight).toFloat()
            val segments = ArrayList<FrameSegmentPx>(4)
            val rects = ArrayList<Rect>(4)

            fun addSeg(seg: NormalizedSegmentMask?) {
                if (seg == null) return
                val rad = seg.radiusNorm * maxDim + 3.5f
                segments.add(
                    FrameSegmentPx(
                        x1 = seg.x1 * frameWidth,
                        y1 = seg.y1 * frameHeight,
                        x2 = seg.x2 * frameWidth,
                        y2 = seg.y2 * frameHeight,
                        radiusSq = rad * rad
                    )
                )
            }

            fun addBounds(b: NormalizedOverlayBounds?) {
                if (b != null) rects.add(b.toFrameRect(frameWidth, frameHeight, padPx = 4))
            }

            addSeg(projectedBest)
            addBounds(pipBounds)
            addBounds(projectedPromoBounds)
            addBounds(projectedEvalBarBounds)

            if (includeTrail) {
                if (trailingBest != projectedBest) addSeg(trailingBest)
                if (trailingPromoBounds != projectedPromoBounds) addBounds(trailingPromoBounds)
                if (trailingEvalBarBounds != projectedEvalBarBounds) addBounds(trailingEvalBarBounds)
            }

            if (segments.isEmpty() && rects.isEmpty()) null else FrameProjectedMask(segments, rects)
        }

    fun isMasked(x: Int, y: Int, mask: Rect?): Boolean {
        if (mask == null) return false
        return x >= mask.left - 2 && x <= mask.right + 2 &&
            y >= mask.top - 2 && y <= mask.bottom + 2
    }

    fun cellOverlapRatio(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        mask: Rect?
    ): Float {
        if (mask == null || right <= left || bottom <= top) return 0f
        val interLeft = maxOf(left, mask.left)
        val interTop = maxOf(top, mask.top)
        val interRight = min(right, mask.right)
        val interBottom = min(bottom, mask.bottom)
        if (interRight <= interLeft || interBottom <= interTop) return 0f
        val interArea = (interRight - interLeft).toFloat() * (interBottom - interTop).toFloat()
        val cellArea = (right - left).toFloat() * (bottom - top).toFloat()
        return if (cellArea > 0f) interArea / cellArea else 0f
    }

    fun overlapRatio(candidate: Rect, mask: Rect?): Float =
        cellOverlapRatio(candidate.left, candidate.top, candidate.right, candidate.bottom, mask)

    fun clear() {
        currentBounds = null
        pipBounds = null
        synchronized(maskLock) {
            projectedBest = null
            projectedPromoBounds = null
            projectedEvalBarBounds = null
            trailingBest = null
            trailingPromoBounds = null
            trailingEvalBarBounds = null
            trailingExpiresAtMs = 0L
        }
    }
}
