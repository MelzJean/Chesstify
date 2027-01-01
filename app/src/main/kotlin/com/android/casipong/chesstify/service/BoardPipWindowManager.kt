package com.android.casipong.chesstify.service

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.android.casipong.chesstify.ui.overlay.BoardPipOverlay
import com.android.casipong.chesstify.ui.theme.ChesstifyTheme
import com.android.casipong.chesstify.vision.recognition.OverlayBoundsTracker
import kotlin.math.roundToInt

/**
 * Manages the floating picture-in-picture board replica window.
 *
 * The window mirrors the synchronized board state and renders the recommended move inside itself,
 * leaving the actual chess app's board untouched. The PiP always snaps to one of the four far
 * screen corners — dragging it selects the nearest corner instead of leaving it mid-screen.
 * Supports free resize via the bottom grip and a one-tap Small/Large toggle.
 */
internal class BoardPipWindowManager(
    private val context: Context,
    private val windowManager: WindowManager,
    private val getScreenDimensions: () -> Pair<Int, Int>,
    private val onClose: () -> Unit
) {
    companion object {
        const val MIN_WIDTH_DP = 88f
        const val SMALL_WIDTH_DP = MIN_WIDTH_DP
        const val LARGE_WIDTH_DP = 196f
        const val MAX_WIDTH_DP = 280f
    }

    private val density: Float
        get() = context.resources.displayMetrics.density

    private val widthDpState = mutableFloatStateOf(SMALL_WIDTH_DP)
    private val compactState = mutableStateOf(true)

    private var view: ComposeView? = null
    private var owner: OverlayLifecycleOwner? = null
    private var params: WindowManager.LayoutParams? = null
    private var layoutListener: View.OnLayoutChangeListener? = null
    private var lastBoardRect: Rect? = null

    private val motion = BoardPipMotionController(
        windowManager = windowManager,
        getScreenDimensions = getScreenDimensions,
        density = density,
        currentWidthPx = ::currentWidthPx
    )

    val isAttached: Boolean
        get() = view != null

    fun show(boardRect: Rect?) {
        if (!Settings.canDrawOverlays(context)) return
        lastBoardRect = boardRect?.let(::Rect)
        if (view == null) attach()
    }

    /** Updates the detected board bounds without ever detaching or re-creating the PiP window. */
    fun updateBoardRect(boardRect: Rect?) {
        if (boardRect == null) return
        lastBoardRect = Rect(boardRect)
        val currentView = view ?: return
        val currentParams = params ?: return
        if (motion.userPickedCorner) return
        val (screenW, screenH) = getScreenDimensions()
        val widthPx = currentWidthPx()
        val heightPx = currentView.height.coerceAtLeast(1)
        val best = OverlayMarginPlacer.bestCornerForBoard(
            boardRect = boardRect,
            cardW = widthPx,
            cardH = heightPx,
            screenW = screenW,
            screenH = screenH,
            density = density
        )
        if (best != motion.corner) motion.animateToCorner(best, currentView, currentParams)
    }

    fun resetUserDragged() {
        motion.userPickedCorner = false
        lastBoardRect?.let(::updateBoardRect)
    }

    fun hide() {
        motion.cancel()
        val currentView = view ?: return
        layoutListener?.let { currentView.removeOnLayoutChangeListener(it) }
        runCatching { windowManager.removeViewImmediate(currentView) }
        owner?.onDetach()
        view = null
        owner = null
        params = null
        layoutListener = null
        OverlayBoundsTracker.clearPipBounds()
    }

    fun detach() = hide()

    private fun attach() {
        val (screenW, screenH) = getScreenDimensions()
        val widthPx = currentWidthPx()
        val heightPx = estimatedHeightPx(widthPx)
        val boardRect = lastBoardRect
        if (!motion.userPickedCorner && boardRect != null) {
            motion.setInitialCorner(
                OverlayMarginPlacer.bestCornerForBoard(
                    boardRect = boardRect,
                    cardW = widthPx,
                    cardH = heightPx,
                    screenW = screenW,
                    screenH = screenH,
                    density = density
                )
            )
        }
        val (x, y) = OverlayMarginPlacer.cornerPosition(
            corner = motion.corner,
            cardW = widthPx,
            cardH = heightPx,
            screenW = screenW,
            screenH = screenH,
            density = density
        )
        val initialParams = createParams().apply {
            this.x = x
            this.y = y
        }

        val lifecycleOwner = OverlayLifecycleOwner()
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycleOwner))
            lifecycleOwner.attachToView(this)
            setContent {
                ChesstifyTheme {
                    BoardPipOverlay(
                        widthDp = widthDpState.floatValue,
                        isCompact = compactState.value,
                        onToggleCompact = ::toggleCompact,
                        onClose = onClose,
                        onDrag = ::accumulateDrag,
                        onDragEnd = ::snapToNearestCorner,
                        onResize = ::resizeBy
                    )
                }
            }
        }
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val currentView = view
            val currentParams = params
            if (currentView != null && currentParams != null && !motion.isAnimating) {
                motion.snapToCorner(motion.corner, currentView, currentParams)
            }
        }
        composeView.addOnLayoutChangeListener(listener)

        lifecycleOwner.onAttach()
        windowManager.addView(composeView, initialParams)
        view = composeView
        owner = lifecycleOwner
        params = initialParams
        layoutListener = listener

        composeView.post {
            val currentView = view
            val currentParams = params
            if (currentView != null && currentParams != null) {
                motion.snapToCorner(motion.corner, currentView, currentParams)
            }
        }
    }

    private fun createParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    private fun toggleCompact() {
        val nextCompact = !compactState.value
        compactState.value = nextCompact
        widthDpState.floatValue = if (nextCompact) SMALL_WIDTH_DP else LARGE_WIDTH_DP
        view?.post {
            val currentView = view ?: return@post
            val currentParams = params ?: return@post
            runCatching { windowManager.updateViewLayout(currentView, currentParams) }
            motion.snapToCorner(motion.corner, currentView, currentParams)
        }
    }

    private fun resizeBy(deltaX: Float, @Suppress("UNUSED_PARAMETER") deltaY: Float) {
        val nextWidth = (widthDpState.floatValue + deltaX / density).coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP)
        widthDpState.floatValue = nextWidth
        compactState.value = nextWidth <= (SMALL_WIDTH_DP + LARGE_WIDTH_DP) * 0.5f
        view?.post {
            val currentView = view ?: return@post
            val currentParams = params ?: return@post
            runCatching { windowManager.updateViewLayout(currentView, currentParams) }
            motion.snapToCorner(motion.corner, currentView, currentParams)
        }
    }

    private fun accumulateDrag(deltaX: Float, deltaY: Float) {
        val currentView = view ?: return
        val currentParams = params ?: return
        motion.previewDrag(deltaX, deltaY, currentView, currentParams)
    }

    private fun snapToNearestCorner() {
        val currentView = view ?: return
        val currentParams = params ?: return
        motion.snapToNearestCorner(currentView, currentParams)
    }

    private fun currentWidthPx(): Int = (widthDpState.floatValue * density).roundToInt()

    private fun estimatedHeightPx(widthPx: Int): Int = widthPx + (32f * density).roundToInt()
}
