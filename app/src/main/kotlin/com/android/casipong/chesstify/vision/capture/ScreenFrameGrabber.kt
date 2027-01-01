package com.android.casipong.chesstify.vision.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * In-memory `MediaProjection` + `VirtualDisplay` + `ImageReader` frame grabber.
 *
 * Evaluates a lightweight 24x24 `boardRoi` pixel-grid check in-place inside [PingPongBitmapPool]
 * (throttled to max once per `25ms`), signals downstream via `Channel.CONFLATED`, and copies the
 * RGBA frame into an exclusive consumer-owned buffer only after `isProcessingFrame` is acquired.
 */
class ScreenFrameGrabber(
    private val context: Context,
    private val onProjectionStopped: (CaptureTelemetry) -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val changeDetector = FrameChangeDetector()
    private val framePool = PingPongBitmapPool()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleLock = Any()
    private val sessionCounter = AtomicLong(0L)
    private val isProcessingFrame = AtomicBoolean(false)
    private val recheckOnRelease = AtomicBoolean(false)

    private val _telemetry = MutableStateFlow(CaptureTelemetry())
    val telemetry: StateFlow<CaptureTelemetry> = _telemetry.asStateFlow()

    private val _frameSignals = Channel<FrameChangeSignal>(Channel.CONFLATED)
    val frameSignals: Flow<FrameChangeSignal> = _frameSignals.receiveAsFlow()

    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var registeredProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var captureWakeLock: PowerManager.WakeLock? = null

    // Owned exclusively by whichever coroutine currently holds `isProcessingFrame == true`.
    private var consumerScratch: ByteArray? = null

    @Volatile
    private var lastConsumedSequence: Long = -1L

    // Accessed strictly on ChesstifyCaptureThread (captureHandler).
    private var lastSampleElapsedMs = 0L
    private var lastStaticTelemetryPublishMs = 0L
    private var pendingDroppedStaticCount = 0L
    private var settleCheckScheduled = false
    private var scheduledSettleAtElapsedMs = Long.MAX_VALUE
    private var settleCheckRunnable: Runnable? = null
    private var fpsWindowStartMs = 0L
    private var fpsWindowFrames = 0
    private var consecutiveBlankFrames = 0

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var isRunning = false

    @Volatile
    private var isSyncLocked = false

    val isCapturingActive: Boolean
        get() = isRunning

    @Volatile
    private var currentBoardRoi: ManualBoardRoi? = null

    fun updateBoardRoi(roi: ManualBoardRoi?) {
        currentBoardRoi = roi
    }

    fun setSynced(synced: Boolean) {
        isSyncLocked = synced
    }

    fun tryAcquireProcessingSlot(recheckWhenBusy: Boolean = false): Boolean {
        val acquired = isProcessingFrame.compareAndSet(false, true)
        if (!acquired && recheckWhenBusy) {
            recheckOnRelease.set(true)
        }
        return acquired
    }

    fun invalidateConsumedBaseline() {
        changeDetector.clearCommittedBaseline()
        recheckOnRelease.set(true)
    }

    fun releaseProcessingSlot() {
        isProcessingFrame.set(false)
        val shouldRecheck = recheckOnRelease.getAndSet(false) ||
            framePool.latestSequence != lastConsumedSequence ||
            changeDetector.hasPendingChange ||
            !isSyncLocked
        if (shouldRecheck && isRunning) {
            changeDetector.clearUnconsumedDispatch()
            requestSettleCheckFromAnyThread(SAMPLE_INTERVAL_MS)
        }
    }

    /**
     * Must only be called while the caller holds [tryAcquireProcessingSlot].
     * Snapshots the latest RGBA buffer into [consumerScratch] and commits it to [FrameChangeDetector].
     */
    fun readLatestFrame(
        deltaScore: Float = 1.0f,
        timestampMs: Long = System.currentTimeMillis(),
        isHeartbeat: Boolean = false
    ): CapturedFrame? {
        val snap = framePool.readLatestSnapshot(consumerScratch) ?: return null
        consumerScratch = snap.rgbaBytes
        lastConsumedSequence = snap.sequence
        changeDetector.commitConsumedFrame(
            rgbaBytes = snap.rgbaBytes,
            width = snap.width,
            height = snap.height,
            boardRoi = currentBoardRoi
        )
        return CapturedFrame(
            rgbaBytes = snap.rgbaBytes,
            width = snap.width,
            height = snap.height,
            deltaScore = deltaScore,
            timestampMs = timestampMs,
            isHeartbeat = isHeartbeat
        )
    }

    fun getLatestBitmap(): Bitmap? = framePool.copyLatestBitmap()

    fun start(projection: MediaProjection): Boolean {
        if (isRunning) {
            releaseCaptureResources(stopProjection = false)
        }

        val (screenW, screenH, densityDpi) = FrameBufferUtils.getScreenMetrics(context, windowManager)
        if (screenW <= 0 || screenH <= 0) return false

        val targetW = TARGET_CAPTURE_WIDTH.coerceAtMost(screenW)
        val scale = targetW.toFloat() / screenW.toFloat()
        val targetH = (screenH * scale).roundToInt().coerceAtLeast(2) and 1.inv()
        val alignedW = targetW.coerceAtLeast(2) and 1.inv()
        val scaledDpi = (densityDpi * scale).roundToInt().coerceAtLeast(72)

        val mySessionId = sessionCounter.incrementAndGet()
        changeDetector.reset()
        _frameSignals.tryReceive()
        isProcessingFrame.set(false)
        recheckOnRelease.set(false)
        lastConsumedSequence = -1L
        lastSampleElapsedMs = 0L
        lastStaticTelemetryPublishMs = 0L
        pendingDroppedStaticCount = 0L
        settleCheckScheduled = false
        scheduledSettleAtElapsedMs = Long.MAX_VALUE
        settleCheckRunnable = null
        fpsWindowStartMs = SystemClock.elapsedRealtime()
        fpsWindowFrames = 0
        consecutiveBlankFrames = 0
        framePool.prepare(alignedW, targetH)

        val expectedBytes = alignedW * targetH * 4
        if (consumerScratch?.size != expectedBytes) {
            consumerScratch = ByteArray(expectedBytes)
        }

        val thread = HandlerThread("ChesstifyCaptureThread").apply { start() }
        val localHandler = Handler(thread.looper)
        val reader = ImageReader.newInstance(
            alignedW,
            targetH,
            PixelFormat.RGBA_8888,
            MAX_READER_IMAGES
        )
        reader.setOnImageAvailableListener({ r ->
            try {
                handleImageAvailable(r, localHandler, mySessionId)
            } catch (t: Throwable) {
                Log.w(TAG, "Capture listener caught transient error; skipping frame", t)
            }
        }, localHandler)

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (activeSessionId != mySessionId) return
                isRunning = false
                val nowMs = System.currentTimeMillis()
                val stopTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(nowMs))
                val last = _telemetry.value
                val stopMsg = "capture projectionStop at=$stopTime frames=${last.framesProcessed} " +
                    "dropped=${last.framesDroppedStatic} fps=${String.format(Locale.US, "%.2f", last.fps)} " +
                    "size=${last.frameWidth}x${last.frameHeight} lastDelta=${last.lastDeltaScore} synced=$isSyncLocked"
                Log.w(PROJECTION_LOG_TAG, stopMsg)
                PerfLog.d(PERF_TAG, stopMsg)
                val stoppedTelemetry = last.copy(isCapturing = false, statusLabel = "PAUSED")
                releaseCaptureResources(
                    stopProjection = false,
                    expectedSessionId = mySessionId,
                    finalTelemetry = stoppedTelemetry
                )
                MediaProjectionHolder.clear()
                mainHandler.post { onProjectionStopped(stoppedTelemetry) }
            }
        }

        val displayCallback = object : VirtualDisplay.Callback() {
            override fun onStopped() {
                if (activeSessionId != mySessionId || !isRunning) return
                Log.w(PROJECTION_LOG_TAG, "VirtualDisplay stopped independently for session $mySessionId")
            }
        }

        synchronized(lifecycleLock) {
            activeSessionId = mySessionId
            handlerThread = thread
            captureHandler = localHandler
            imageReader = reader
            projectionCallback = callback
            registeredProjection = projection
            captureWakeLock = FrameBufferUtils.acquireCaptureWakeLock(context, WAKE_LOCK_TAG)
            isRunning = true
        }

        _telemetry.value = CaptureTelemetry(
            isCapturing = true,
            statusLabel = "LIVE",
            frameWidth = alignedW,
            frameHeight = targetH,
            stopReason = null
        )
        PerfLog.d(
            PERF_TAG,
            "capture start ${alignedW}x${targetH} dpi=$scaledDpi screen=${screenW}x${screenH}"
        )

        return try {
            projection.registerCallback(callback, mainHandler)
            val display = projection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                alignedW,
                targetH,
                scaledDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                displayCallback,
                mainHandler
            )
            synchronized(lifecycleLock) {
                if (activeSessionId != mySessionId) {
                    runCatching { display?.release() }
                    return false
                }
                virtualDisplay = display
            }
            scheduleSettleCheck(localHandler, mySessionId, SAMPLE_INTERVAL_MS)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to start MediaProjection virtual display", t)
            PerfLog.d(PERF_TAG, "capture startFailed err=${t.message}")
            releaseCaptureResources(stopProjection = false, expectedSessionId = mySessionId)
            false
        }
    }

    fun stop() {
        releaseCaptureResources(stopProjection = true)
    }

    fun shutdown() {
        stop()
    }

    private fun requestSettleCheckFromAnyThread(delayMs: Long) {
        val localHandler: Handler
        val sessionId: Long
        synchronized(lifecycleLock) {
            if (!isRunning) return
            localHandler = captureHandler ?: return
            sessionId = activeSessionId
        }
        localHandler.post {
            if (!isRunning || activeSessionId != sessionId) return@post
            scheduleSettleCheck(localHandler, sessionId, delayMs)
        }
    }

    private fun handleImageAvailable(
        reader: ImageReader,
        handler: Handler,
        sessionId: Long
    ) {
        val image: Image = try {
            reader.acquireLatestImage() ?: return
        } catch (t: Throwable) {
            Log.w(TAG, "ImageReader acquireLatestImage failed; skipping frame", t)
            PerfLog.d(PERF_TAG, "capture acquireFailed err=${t.message}")
            return
        }

        val wroteFrame = try {
            if (!isRunning || activeSessionId != sessionId) return
            val plane = image.planes.firstOrNull() ?: return
            framePool.writeFrame(
                buffer = plane.buffer,
                frameWidth = image.width,
                frameHeight = image.height,
                pixelStride = plane.pixelStride,
                rowStride = plane.rowStride
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Frame copy failed; skipping frame", t)
            PerfLog.d(PERF_TAG, "capture copyFailed err=${t.message}")
            false
        } finally {
            runCatching { image.close() }
        }

        if (!wroteFrame || !isRunning || activeSessionId != sessionId) return

        // Defer baseline advancement while the vision pipeline is busy; releaseProcessingSlot()
        // will automatically re-check the latest pool frame against the last consumed baseline.
        if (isProcessingFrame.get()) {
            recheckOnRelease.set(true)
            return
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        val elapsedSinceSample = nowElapsed - lastSampleElapsedMs
        if (elapsedSinceSample >= SAMPLE_INTERVAL_MS) {
            evaluateLatestAndMaybeDispatch(handler, sessionId, fromTimer = false)
        } else {
            val remaining = (SAMPLE_INTERVAL_MS - elapsedSinceSample).coerceIn(8L, SAMPLE_INTERVAL_MS)
            scheduleSettleCheck(handler, sessionId, remaining)
        }
    }

    private fun scheduleSettleCheck(handler: Handler, sessionId: Long, delayMs: Long) {
        if (!isRunning || activeSessionId != sessionId) return
        val dueAt = SystemClock.elapsedRealtime() + delayMs
        if (settleCheckScheduled) {
            if (dueAt + 4L >= scheduledSettleAtElapsedMs) return
            settleCheckRunnable?.let { handler.removeCallbacks(it) }
            settleCheckScheduled = false
        }
        val task = Runnable {
            settleCheckScheduled = false
            scheduledSettleAtElapsedMs = Long.MAX_VALUE
            settleCheckRunnable = null
            if (!isRunning || activeSessionId != sessionId) return@Runnable
            evaluateLatestAndMaybeDispatch(handler, sessionId, fromTimer = true)
        }
        settleCheckScheduled = true
        scheduledSettleAtElapsedMs = dueAt
        settleCheckRunnable = task
        handler.postDelayed(task, delayMs)
    }

    private data class InPlaceEvalSummary(
        val delta: FrameChangeDetector.DeltaResult,
        val width: Int,
        val height: Int,
        val isBlank: Boolean
    )

    private fun evaluateLatestAndMaybeDispatch(
        handler: Handler,
        sessionId: Long,
        fromTimer: Boolean
    ) {
        if (isProcessingFrame.get()) {
            recheckOnRelease.set(true)
            return
        }
        val processNow = SystemClock.elapsedRealtime()
        val evalSummary = framePool.withLatestRgba { rgbaBytes, width, height, _ ->
            val delta = changeDetector.evaluate(
                rgbaBytes = rgbaBytes,
                width = width,
                height = height,
                boardRoi = currentBoardRoi,
                elapsedMs = processNow,
                heartbeatIntervalMs = HEARTBEAT_SEARCHING_MS,
                isSynced = isSyncLocked,
                syncedHeartbeatIntervalMs = HEARTBEAT_SYNCED_SAFETY_MS
            )
            val blank = if (delta.changed && !delta.isHeartbeat && !isSyncLocked) {
                isLikelyBlankFrame(rgbaBytes)
            } else {
                false
            }
            InPlaceEvalSummary(delta, width, height, blank)
        } ?: run {
            if (!isSyncLocked) scheduleSettleCheck(handler, sessionId, HEARTBEAT_SEARCHING_MS)
            return
        }

        lastSampleElapsedMs = processNow
        val delta = evalSummary.delta

        fpsWindowFrames++
        val elapsedWindow = (processNow - fpsWindowStartMs).coerceAtLeast(1L)
        val measuredFps = (fpsWindowFrames * 1000f / elapsedWindow.toFloat()).coerceIn(0.5f, MAX_FPS)
        if (elapsedWindow >= 1_000L) {
            fpsWindowStartMs = processNow
            fpsWindowFrames = 0
        }

        if (!isRunning || activeSessionId != sessionId) return
        val isSilentSyncedHeartbeat = delta.changed && delta.isHeartbeat && isSyncLocked
        if (!delta.changed || isSilentSyncedHeartbeat) {
            pendingDroppedStaticCount++
        }
        val shouldPublishTelemetry = (delta.changed && !isSilentSyncedHeartbeat) ||
            (processNow - lastStaticTelemetryPublishMs) >= STATIC_TELEMETRY_PUBLISH_MS
        if (shouldPublishTelemetry) {
            val droppedBatch = pendingDroppedStaticCount
            pendingDroppedStaticCount = 0L
            lastStaticTelemetryPublishMs = processNow
            _telemetry.update { prev ->
                if (!isRunning || activeSessionId != sessionId) return@update prev
                prev.copy(
                    isCapturing = true,
                    statusLabel = "LIVE",
                    fps = measuredFps,
                    lastDeltaScore = delta.deltaScore,
                    frameWidth = evalSummary.width,
                    frameHeight = evalSummary.height,
                    framesProcessed = if (delta.changed && !isSilentSyncedHeartbeat) {
                        prev.framesProcessed + 1
                    } else {
                        prev.framesProcessed
                    },
                    framesDroppedStatic = prev.framesDroppedStatic + droppedBatch,
                    stopReason = null
                )
            }
        }

        if (delta.changed) {
            if (!delta.isHeartbeat && !isSyncLocked) {
                consecutiveBlankFrames = if (evalSummary.isBlank) consecutiveBlankFrames + 1 else 0
                PerfLog.d(
                    PERF_TAG,
                    "frame d=${delta.deltaScore} hb=${delta.isHeartbeat} timer=$fromTimer " +
                        "blank=${evalSummary.isBlank} blankN=$consecutiveBlankFrames " +
                        "size=${evalSummary.width}x${evalSummary.height}"
                )
            }
            _frameSignals.trySend(
                FrameChangeSignal(
                    deltaScore = delta.deltaScore,
                    timestampMs = System.currentTimeMillis(),
                    isHeartbeat = delta.isHeartbeat || (fromTimer && !isSyncLocked)
                )
            )
        }

        // Keep 25ms settle/heartbeat polling armed while searching or settling an active change;
        // once synced and idle, arm a 550ms safety check in case a subtle move or recapture after
        // tap-selection had minimal outer-pixel delta.
        val nextPollMs = if (!isSyncLocked || changeDetector.hasPendingChange) {
            SAMPLE_INTERVAL_MS
        } else {
            HEARTBEAT_SYNCED_SAFETY_MS
        }
        scheduleSettleCheck(handler, sessionId, nextPollMs)
    }

    private fun isLikelyBlankFrame(rgbaBytes: ByteArray): Boolean {
        if (rgbaBytes.isEmpty()) return true
        var maxChannel = 0
        var sumLuma = 0L
        val samplePixels = 512.coerceAtMost(rgbaBytes.size / 4)
        val step = (rgbaBytes.size / 4 / samplePixels).coerceAtLeast(1)
        var sampled = 0
        var i = 0
        while (i < rgbaBytes.size - 3 && sampled < samplePixels) {
            val r = rgbaBytes[i].toInt() and 0xFF
            val g = rgbaBytes[i + 1].toInt() and 0xFF
            val b = rgbaBytes[i + 2].toInt() and 0xFF
            val luma = (r * 30 + g * 59 + b * 11) / 100
            if (luma > maxChannel) maxChannel = luma
            sumLuma += luma
            sampled++
            i += step * 4
        }
        if (sampled == 0) return true
        val meanLuma = (sumLuma / sampled).toInt()
        return maxChannel < 8 && meanLuma < 4
    }

    private fun releaseCaptureResources(
        stopProjection: Boolean,
        expectedSessionId: Long? = null,
        finalTelemetry: CaptureTelemetry = CaptureTelemetry(isCapturing = false, statusLabel = "STOPPED")
    ) {
        val proj: MediaProjection?
        val cb: MediaProjection.Callback?
        val display: VirtualDisplay?
        val reader: ImageReader?
        val localHandler: Handler?
        val thread: HandlerThread?
        val wakeLock: PowerManager.WakeLock?

        synchronized(lifecycleLock) {
            if (expectedSessionId != null && activeSessionId != expectedSessionId) return
            activeSessionId = sessionCounter.incrementAndGet()
            isRunning = false

            proj = registeredProjection
            cb = projectionCallback
            display = virtualDisplay
            reader = imageReader
            localHandler = captureHandler
            thread = handlerThread
            wakeLock = captureWakeLock

            registeredProjection = null
            projectionCallback = null
            virtualDisplay = null
            imageReader = null
            captureHandler = null
            handlerThread = null
            captureWakeLock = null
        }

        runCatching { proj?.takeIf { cb != null }?.unregisterCallback(cb!!) }
        runCatching { display?.release() }
        runCatching {
            reader?.setOnImageAvailableListener(null, null)
            reader?.close()
        }
        runCatching { localHandler?.removeCallbacksAndMessages(null) }
        thread?.quitSafely()
        FrameBufferUtils.releaseCaptureWakeLock(wakeLock)

        framePool.release()
        if (!isProcessingFrame.get()) {
            consumerScratch = null
        }

        if (stopProjection) {
            MediaProjectionHolder.clearAndStop()
        }
        changeDetector.reset()
        _frameSignals.tryReceive()
        PerfLog.d(
            PERF_TAG,
            "capture release status=${finalTelemetry.statusLabel} stopProjection=$stopProjection " +
                "reason=${finalTelemetry.stopReason ?: "-"}"
        )
        _telemetry.value = finalTelemetry
    }

    companion object {
        private const val TAG = "ScreenFrameGrabber"
        private const val PERF_TAG = "ChesstifyPerf"
        private const val PROJECTION_LOG_TAG = "ChesstifyProjection"
        private const val WAKE_LOCK_TAG = "Chesstify:MediaProjectionLock"
        private const val VIRTUAL_DISPLAY_NAME = "ChesstifyCaptureDisplay"
        private const val TARGET_CAPTURE_WIDTH = 540
        private const val MAX_READER_IMAGES = 4
        private const val MAX_FPS = 40f
        private const val SAMPLE_INTERVAL_MS = 25L
        private const val STATIC_TELEMETRY_PUBLISH_MS = 400L
        private const val HEARTBEAT_SEARCHING_MS = 600L
        private const val HEARTBEAT_SYNCED_SAFETY_MS = 550L
    }
}
