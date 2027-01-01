package com.android.casipong.chesstify.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import com.android.casipong.chesstify.service.OverlayMarginPlacer.PipCorner
import com.android.casipong.chesstify.vision.recognition.OverlayBoundsTracker
import kotlin.math.roundToInt

/**
 * Owns corner selection, damped drag preview, and eased corner-to-corner motion for the PiP
 * window. The PiP always rests in one of the four far screen corners; dragging can only choose
 * another corner, never leave the window mid-screen.
 */
internal class BoardPipMotionController(
    private val windowManager: WindowManager,
    private val getScreenDimensions: () -> Pair<Int, Int>,
    private val density: Float,
    private val currentWidthPx: () -> Int,
    private val onBounds: (Int, Int, Int, Int, Int, Int) -> Unit =
        OverlayBoundsTracker::updatePipBounds
) {
    var corner: PipCorner = PipCorner.TOP_RIGHT
        private set
    var userPickedCorner: Boolean = false

    private var cornerAnimator: ValueAnimator? = null
    private var dragX: Float = 0f
    private var dragY: Float = 0f

    val isAnimating: Boolean
        get() = cornerAnimator?.isRunning == true

    fun setInitialCorner(target: PipCorner) {
        corner = target
    }

    fun cancel() {
        cornerAnimator?.cancel()
        cornerAnimator = null
        dragX = 0f
        dragY = 0f
        userPickedCorner = false
    }

    fun cornerPositionPx(
        target: PipCorner,
        view: View,
        screenW: Int,
        screenH: Int
    ): Pair<Int, Int> = OverlayMarginPlacer.cornerPosition(
        corner = target,
        cardW = cardWidthPx(view),
        cardH = view.height.coerceAtLeast(1),
        screenW = screenW,
        screenH = screenH,
        density = density
    )

    /** Follows the drag with a damped corner-local preview so it feels responsive. */
    fun previewDrag(deltaX: Float, deltaY: Float, view: View, params: WindowManager.LayoutParams) {
        dragX += deltaX
        dragY += deltaY
        cornerAnimator?.cancel()
        cornerAnimator = null

        val (screenW, screenH) = getScreenDimensions()
        val (originX, originY) = cornerPositionPx(corner, view, screenW, screenH)
        val target = nearestCornerForDrag(originX, originY, view, screenW, screenH)
        val (targetX, targetY) = cornerPositionPx(target, view, screenW, screenH)

        val scale = 0.18f
        val maxSlideX = (targetX - originX) * scale
        val maxSlideY = (targetY - originY) * scale
        val slideX = (dragX * scale).coerceIn(minOf(0f, maxSlideX), maxOf(0f, maxSlideX))
        val slideY = (dragY * scale).coerceIn(minOf(0f, maxSlideY), maxOf(0f, maxSlideY))
        params.x = (originX + slideX).roundToInt()
        params.y = (originY + slideY).roundToInt()
        runCatching { windowManager.updateViewLayout(view, params) }
        publishBounds(params, view, screenW, screenH)
    }

    /** Selects the corner nearest to the drag end and eases the PiP smoothly into it. */
    fun snapToNearestCorner(view: View, params: WindowManager.LayoutParams) {
        val (screenW, screenH) = getScreenDimensions()
        val (originX, originY) = cornerPositionPx(corner, view, screenW, screenH)
        val nearest = nearestCornerForDrag(originX, originY, view, screenW, screenH)
        dragX = 0f
        dragY = 0f
        userPickedCorner = true
        animateToCorner(nearest, view, params)
    }

    /** Smoothly eases the PiP from its current position to the exact target corner. */
    fun animateToCorner(target: PipCorner, view: View, params: WindowManager.LayoutParams) {
        corner = target
        val (screenW, screenH) = getScreenDimensions()
        val (endX, endY) = cornerPositionPx(target, view, screenW, screenH)
        if (params.x == endX && params.y == endY) {
            publishBounds(params, view, screenW, screenH)
            return
        }
        cornerAnimator?.cancel()
        val startX = params.x
        val startY = params.y
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                params.x = (startX + (endX - startX) * t).roundToInt()
                params.y = (startY + (endY - startY) * t).roundToInt()
                runCatching { windowManager.updateViewLayout(view, params) }
                publishBounds(params, view, screenW, screenH)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    cornerAnimator = null
                }

                override fun onAnimationCancel(animation: Animator) {
                    cornerAnimator = null
                }
            })
            cornerAnimator = this
            start()
        }
    }

    /** Immediate corner re-anchor used when window size or layout changes. */
    fun snapToCorner(target: PipCorner, view: View, params: WindowManager.LayoutParams) {
        cornerAnimator?.cancel()
        cornerAnimator = null
        corner = target
        val (screenW, screenH) = getScreenDimensions()
        val (x, y) = cornerPositionPx(target, view, screenW, screenH)
        if (params.x != x || params.y != y) {
            params.x = x
            params.y = y
            runCatching { windowManager.updateViewLayout(view, params) }
        }
        publishBounds(params, view, screenW, screenH)
    }

    private fun nearestCornerForDrag(
        originX: Int,
        originY: Int,
        view: View,
        screenW: Int,
        screenH: Int
    ): PipCorner {
        val widthPx = cardWidthPx(view)
        val heightPx = view.height.coerceAtLeast(1)
        val virtualX = originX + dragX + widthPx / 2f
        val virtualY = originY + dragY + heightPx / 2f
        return PipCorner.entries.minBy { candidate ->
            val (cx, cy) = cornerPositionPx(candidate, view, screenW, screenH)
            val dx = (cx + widthPx / 2f) - virtualX
            val dy = (cy + heightPx / 2f) - virtualY
            dx * dx + dy * dy
        }
    }

    private fun cardWidthPx(view: View): Int = view.width.coerceAtLeast(currentWidthPx())

    private fun publishBounds(
        params: WindowManager.LayoutParams,
        view: View,
        screenW: Int,
        screenH: Int
    ) {
        onBounds(
            params.x,
            params.y,
            cardWidthPx(view),
            view.height.coerceAtLeast(1),
            screenW,
            screenH
        )
    }
}
