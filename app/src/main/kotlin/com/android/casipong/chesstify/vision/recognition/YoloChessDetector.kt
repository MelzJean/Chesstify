package com.android.casipong.chesstify.vision.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.android.casipong.chesstify.core.preferences.ManualBoardRoi
import com.android.casipong.chesstify.vision.capture.FrameBufferUtils
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-accelerated YOLOv8 (`assets/chess_detector.tflite`) board and 12-class piece detector.
 *
 * Binds interpreter initialization, warm-up, GPU/NNAPI/XNNPACK execution, and teardown to a single
 * dedicated worker thread so TFLite's OpenGL/GPU delegate maintains strict thread affinity without
 * per-frame thread creation or background-cpuset starvation.
 */
class YoloChessDetector(
    private val context: Context,
    private val orientationDetector: OrientationDetector = OrientationDetector()
) {
    private val srcXLookup = IntArray(YoloPostProcessor.MODEL_INPUT_SIZE)
    private val rowFloatScratch = FloatArray(YoloPostProcessor.MODEL_INPUT_SIZE * 3)

    val modelInputSize: Int
        get() = sharedSession?.inputSize ?: YoloPostProcessor.MODEL_INPUT_SIZE

    val isModelAvailable: Boolean
        get() = !permanentlyUnavailable.get() && hasBundledModelAsset(context)

    fun warmUp() {
        warmUpShared(context)
    }

    fun detect(
        bitmap: Bitmap,
        overlayMask: Rect? = null,
        lockedRoi: ManualBoardRoi? = null,
        lockedBoardRect: Rect? = null
    ): YoloBoardDetectionResult? {
        if (bitmap.isRecycled || bitmap.width < 32 || bitmap.height < 32) return null
        val rgba = FrameBufferUtils.bitmapToRgbaBytes(bitmap)
        return detect(rgba, bitmap.width, bitmap.height, overlayMask, lockedRoi, lockedBoardRect)
    }

    fun detect(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        overlayMask: Rect? = null,
        lockedRoi: ManualBoardRoi? = null,
        lockedBoardRect: Rect? = null
    ): YoloBoardDetectionResult? {
        if (!isModelAvailable) return null
        if (width < 32 || height < 32 || rgbaBytes.size < width * height * 4) return null

        val manualRect = lockedRoi
            ?.takeIf { it.isManual && it.isValid() }
            ?.let { roiToFrameRect(it, width, height) }
        val effectiveLockedRect = manualRect ?: lockedBoardRect?.takeIf {
            it.width() >= 32 && it.height() >= 32 && it.right <= width && it.bottom <= height
        }

        waitingLiveDetections.incrementAndGet()
        return try {
            synchronized(inferenceLock) {
                val session = acquireSessionOnWorker(context) ?: return@synchronized null
                val modelSize = session.inputSize
                val crop = effectiveLockedRect?.let { buildInferenceCrop(it, width, height) }
                    ?: Rect(0, 0, width, height)
                val cropWidth = crop.width()
                val cropHeight = crop.height()
                val cropOverlayMask = shiftMaskToCrop(overlayMask, crop)
                val projectedMask = OverlayBoundsTracker.getProjectedFrameMask(width, height)

                val scale = min(
                    modelSize.toFloat() / cropWidth,
                    modelSize.toFloat() / cropHeight
                )
                val scaledW = (cropWidth * scale).roundToInt().coerceIn(1, modelSize)
                val scaledH = (cropHeight * scale).roundToInt().coerceIn(1, modelSize)
                val padX = (modelSize - scaledW) * 0.5f
                val padY = (modelSize - scaledH) * 0.5f

                fillLetterboxedInputBuffer(
                    rgbaBytes = rgbaBytes,
                    srcLeft = crop.left,
                    srcTop = crop.top,
                    srcWidth = cropWidth,
                    srcHeight = cropHeight,
                    srcStride = width,
                    scaledW = scaledW,
                    scaledH = scaledH,
                    padX = padX,
                    padY = padY,
                    overlayMask = cropOverlayMask,
                    projectedMask = projectedMask,
                    inputSize = modelSize,
                    targetBuffer = session.inputBuffer
                )

                session.inputBuffer.rewind()
                val runResult = runInferenceOnDedicatedWorker(session)
                if (!runResult.success) {
                    val failures = consecutiveFailures.incrementAndGet()
                    Log.w(
                        TAG,
                        "YOLO inference failed/timeout (consecutive=$failures, timedOut=${runResult.timedOut}, ms=${runResult.elapsedMs})"
                    )
                    if (runResult.timedOut || failures >= MAX_CONSECUTIVE_FAILURES_BEFORE_CPU_FALLBACK) {
                        if (!acceleratorsDisabled) {
                            acceleratorsDisabled = true
                            Log.w(TAG, "Disabling YOLO accelerators and falling back to CPU XNNPACK")
                        }
                        resetWorkerAndSession(abandonStuckWorker = runResult.timedOut)
                    }
                    return@synchronized null
                }
                consecutiveFailures.set(0)
                hasCompletedAnyInference.set(true)

                val (boardDetections, pieceDetections) = YoloPostProcessor.decodeAndNms(
                    output = session.outputArray[0],
                    channelsFirst = session.channelsFirst,
                    channelCount = session.channelCount,
                    anchorCount = session.anchorCount,
                    classToPiece = session.classToPiece,
                    boardClassId = session.boardClassId,
                    scale = scale,
                    padX = padX,
                    padY = padY,
                    frameWidth = width,
                    frameHeight = height,
                    inputSize = modelSize,
                    offsetX = crop.left.toFloat(),
                    offsetY = crop.top.toFloat()
                )

                YoloPostProcessor.assembleBoardResult(
                    boardDetections = boardDetections,
                    pieceDetections = pieceDetections,
                    classToPiece = session.classToPiece,
                    lockedBoardRect = effectiveLockedRect,
                    isManualRoi = manualRect != null,
                    overlayMask = overlayMask,
                    rgbaBytes = rgbaBytes,
                    frameWidth = width,
                    frameHeight = height,
                    orientationDetector = orientationDetector
                )
            }
        } finally {
            waitingLiveDetections.decrementAndGet()
        }
    }

    fun close() {
        // Shared memory-mapped interpreter and dedicated worker stay warm across capture restarts.
    }

    private fun buildInferenceCrop(rect: Rect, frameWidth: Int, frameHeight: Int): Rect? {
        if (rect.width() < MIN_CROP_SIDE_PX || rect.height() < MIN_CROP_SIDE_PX) return null
        val padX = (rect.width() * CROP_PADDING_RATIO).roundToInt().coerceAtLeast(8)
        val padY = (rect.height() * CROP_PADDING_RATIO).roundToInt().coerceAtLeast(8)
        val left = (rect.left - padX).coerceIn(0, frameWidth - 2)
        val top = (rect.top - padY).coerceIn(0, frameHeight - 2)
        val right = (rect.right + padX).coerceIn(left + 2, frameWidth)
        val bottom = (rect.bottom + padY).coerceIn(top + 2, frameHeight)
        return Rect(left, top, right, bottom).takeIf {
            it.width() >= MIN_CROP_SIDE_PX && it.height() >= MIN_CROP_SIDE_PX
        }
    }

    private fun shiftMaskToCrop(mask: Rect?, crop: Rect): Rect? {
        if (mask == null) return null
        val clipped = Rect(mask)
        if (!clipped.intersect(crop)) return null
        return Rect(
            clipped.left - crop.left,
            clipped.top - crop.top,
            clipped.right - crop.left,
            clipped.bottom - crop.top
        )
    }

    private fun fillLetterboxedInputBuffer(
        rgbaBytes: ByteArray,
        srcLeft: Int,
        srcTop: Int,
        srcWidth: Int,
        srcHeight: Int,
        srcStride: Int,
        scaledW: Int,
        scaledH: Int,
        padX: Float,
        padY: Float,
        overlayMask: Rect?,
        projectedMask: FrameProjectedMask?,
        inputSize: Int,
        targetBuffer: ByteBuffer
    ) {
        targetBuffer.rewind()
        val floatBuf = targetBuffer.asFloatBuffer()
        val padStartX = padX.roundToInt()
        val padEndX = padStartX + scaledW
        val padStartY = padY.roundToInt()
        val padEndY = padStartY + scaledH

        for (x in padStartX until padEndX) {
            srcXLookup[x] = (((x - padStartX) + 0.5f) * srcWidth / scaledW).toInt().coerceIn(0, srcWidth - 1)
        }

        for (y in 0 until inputSize) {
            if (y !in padStartY until padEndY) {
                var outIdx = 0
                for (x in 0 until inputSize) {
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                }
                floatBuf.put(rowFloatScratch, 0, outIdx)
                continue
            }

            val srcY = (((y - padStartY) + 0.5f) * srcHeight / scaledH).toInt().coerceIn(0, srcHeight - 1)
            val srcRowOff = (srcTop + srcY) * srcStride + srcLeft
            val maskRowHits = overlayMask != null && srcY >= overlayMask.top && srcY < overlayMask.bottom
            var outIdx = 0

            for (x in 0 until inputSize) {
                if (x < padStartX || x >= padEndX) {
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    continue
                }
                val srcX = srcXLookup[x]
                val hitHudMask = maskRowHits && srcX >= overlayMask!!.left && srcX < overlayMask.right
                val hitProjectedMask = projectedMask != null &&
                    projectedMask.contains(srcLeft + srcX, srcTop + srcY)
                if (hitHudMask || hitProjectedMask) {
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    rowFloatScratch[outIdx++] = LETTERBOX_PAD_NORM
                    continue
                }
                val px = (srcRowOff + srcX) * 4
                rowFloatScratch[outIdx++] = (rgbaBytes[px].toInt() and 0xFF) * INV_255
                rowFloatScratch[outIdx++] = (rgbaBytes[px + 1].toInt() and 0xFF) * INV_255
                rowFloatScratch[outIdx++] = (rgbaBytes[px + 2].toInt() and 0xFF) * INV_255
            }
            floatBuf.put(rowFloatScratch, 0, outIdx)
        }
    }

    private fun roiToFrameRect(roi: ManualBoardRoi, width: Int, height: Int): Rect {
        val l = (roi.left * width).roundToInt().coerceIn(0, width - 8)
        val t = (roi.top * height).roundToInt().coerceIn(0, height - 8)
        val r = (roi.right * width).roundToInt().coerceIn(l + 8, width)
        val b = (roi.bottom * height).roundToInt().coerceIn(t + 8, height)
        val side = min(r - l, b - t)
        return Rect(l, t, l + side, t + side)
    }

    private data class InferenceRunResult(
        val success: Boolean,
        val timedOut: Boolean,
        val elapsedMs: Long
    )

    private fun runInferenceOnDedicatedWorker(session: LoadedYoloSession): InferenceRunResult {
        val start = SystemClock.elapsedRealtime()
        val executor = yoloExecutor
        val future = try {
            executor.submit(
                Callable {
                    session.interpreter.run(session.inputBuffer, session.outputArray)
                    true
                }
            )
        } catch (t: Throwable) {
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.w(TAG, "Failed to submit YOLO task to dedicated worker", t)
            return InferenceRunResult(success = false, timedOut = false, elapsedMs = elapsed)
        }

        return try {
            future.get(INFERENCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val elapsed = SystemClock.elapsedRealtime() - start
            InferenceRunResult(success = true, timedOut = false, elapsedMs = elapsed)
        } catch (_: TimeoutException) {
            future.cancel(true)
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.w(TAG, "YOLO inference timed out after ${elapsed}ms; rotating worker")
            InferenceRunResult(success = false, timedOut = true, elapsedMs = elapsed)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            val elapsed = SystemClock.elapsedRealtime() - start
            InferenceRunResult(success = false, timedOut = false, elapsedMs = elapsed)
        } catch (t: Throwable) {
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.w(TAG, "TFLite YOLOv8 inference failed after ${elapsed}ms", t)
            InferenceRunResult(success = false, timedOut = false, elapsedMs = elapsed)
        }
    }

    companion object {
        private const val TAG = "YoloChessDetector"
        private const val MODEL_ASSET_NAME = "chess_detector.tflite"
        private const val MIN_CROP_SIDE_PX = 112
        private const val CROP_PADDING_RATIO = 0.05f
        private const val INV_255 = 1f / 255f
        private const val LETTERBOX_PAD_NORM = 114f / 255f
        private const val INFERENCE_TIMEOUT_MS = 6_000L
        private const val INIT_TIMEOUT_MS = 10_000L
        private const val MAX_CONSECUTIVE_FAILURES_BEFORE_CPU_FALLBACK = 2
        // Slight positive nice (+2) yields gently to UI RenderThread while staying inside the
        // foreground cpuset (avoiding Android's 10%-quota background cpuset throttle).
        private const val WORKER_PRIORITY = Process.THREAD_PRIORITY_DEFAULT + 2

        private val workerLock = Any()
        private val inferenceLock = Any()
        private val hasCompletedAnyInference = AtomicBoolean(false)
        private val permanentlyUnavailable = AtomicBoolean(false)
        private val assetChecked = AtomicBoolean(false)
        private val assetPresent = AtomicBoolean(false)
        private val waitingLiveDetections = AtomicInteger(0)
        private val consecutiveFailures = AtomicInteger(0)

        @Volatile
        private var acceleratorsDisabled = false

        @Volatile
        private var sharedSession: LoadedYoloSession? = null

        @Volatile
        private var yoloExecutor: ExecutorService = createWorkerExecutor()

        private fun createWorkerExecutor(): ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(
                    {
                        runCatching { Process.setThreadPriority(WORKER_PRIORITY) }
                        runnable.run()
                    },
                    "ChesstifyYoloWorker"
                ).apply {
                    isDaemon = true
                }
            }

        private fun hasBundledModelAsset(context: Context): Boolean {
            if (assetChecked.get()) return assetPresent.get()
            val exists = runCatching {
                context.applicationContext.assets.openFd(MODEL_ASSET_NAME).use { it.declaredLength > 0 }
            }.getOrElse {
                runCatching {
                    context.applicationContext.assets.open(MODEL_ASSET_NAME).use { it.read() >= 0 }
                }.getOrDefault(false)
            }
            assetPresent.set(exists)
            assetChecked.set(true)
            if (!exists) {
                permanentlyUnavailable.set(true)
            }
            return exists
        }

        fun warmUpShared(context: Context) {
            if (!hasBundledModelAsset(context)) return
            if (hasCompletedAnyInference.get() || waitingLiveDetections.get() > 0) return
            synchronized(inferenceLock) {
                if (hasCompletedAnyInference.get() || waitingLiveDetections.get() > 0) return
                val session = acquireSessionOnWorker(context) ?: return
                if (waitingLiveDetections.get() > 0) return
                runCatching {
                    val future = yoloExecutor.submit(
                        Callable {
                            session.inputBuffer.rewind()
                            val floats = session.inputBuffer.asFloatBuffer()
                            while (floats.hasRemaining()) floats.put(LETTERBOX_PAD_NORM)
                            session.inputBuffer.rewind()
                            session.interpreter.run(session.inputBuffer, session.outputArray)
                            session.inputBuffer.rewind()
                            hasCompletedAnyInference.set(true)
                        }
                    )
                    future.get(INFERENCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                }.onFailure { err ->
                    Log.w(TAG, "YOLO warm-up failed; rotating to CPU XNNPACK", err)
                    acceleratorsDisabled = true
                    resetWorkerAndSession(abandonStuckWorker = err is TimeoutException)
                }
            }
        }

        private fun acquireSessionOnWorker(context: Context): LoadedYoloSession? {
            sharedSession?.let { return it }
            if (permanentlyUnavailable.get()) return null
            val appContext = context.applicationContext
            val executor = yoloExecutor
            return try {
                val future = executor.submit(
                    Callable {
                        sharedSession?.let { return@Callable it }
                        val loaded = YoloModelLoader.load(
                            context = appContext,
                            allowAccelerators = !acceleratorsDisabled
                        )
                        if (loaded == null && acceleratorsDisabled) {
                            permanentlyUnavailable.set(true)
                        }
                        sharedSession = loaded
                        loaded
                    }
                )
                future.get(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (te: TimeoutException) {
                Log.w(TAG, "YOLO session init timed out; falling back to CPU XNNPACK", te)
                if (!acceleratorsDisabled) {
                    acceleratorsDisabled = true
                    resetWorkerAndSession(abandonStuckWorker = true)
                    acquireSessionOnWorker(appContext)
                } else {
                    permanentlyUnavailable.set(true)
                    null
                }
            } catch (t: Throwable) {
                Log.w(TAG, "YOLO session init failed", t)
                if (!acceleratorsDisabled) {
                    acceleratorsDisabled = true
                    resetWorkerAndSession(abandonStuckWorker = false)
                    acquireSessionOnWorker(appContext)
                } else {
                    permanentlyUnavailable.set(true)
                    null
                }
            }
        }

        private fun resetWorkerAndSession(abandonStuckWorker: Boolean) {
            synchronized(workerLock) {
                val oldSession = sharedSession
                val oldExecutor = yoloExecutor
                sharedSession = null
                if (abandonStuckWorker) {
                    yoloExecutor = createWorkerExecutor()
                    runCatching { oldExecutor.shutdownNow() }
                } else if (oldSession != null) {
                    runCatching {
                        oldExecutor.submit {
                            runCatching { oldSession.interpreter.close() }
                            runCatching { oldSession.delegate?.close() }
                        }.get(1_000L, TimeUnit.MILLISECONDS)
                    }
                }
            }
        }
    }
}
