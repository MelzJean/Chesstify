package com.android.casipong.chesstify.vision.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import java.nio.ByteBuffer

internal class FramePoolSnapshot(
    val rgbaBytes: ByteArray,
    val width: Int,
    val height: Int,
    val sequence: Long
)

internal object FrameBufferUtils {

    fun copyRgbaInto(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
        output: ByteArray,
        rowScratch: ByteArray
    ) {
        val duplicate = buffer.duplicate()
        duplicate.rewind()

        val tightStride = width * pixelStride
        if (rowStride == tightStride && pixelStride == 4) {
            duplicate.get(output, 0, minOf(output.size, width * height * 4))
            return
        }

        var dstOffset = 0
        for (row in 0 until height) {
            val remaining = duplicate.remaining()
            val toRead = minOf(rowStride, remaining)
            if (toRead <= 0) break
            duplicate.get(rowScratch, 0, toRead)

            if (pixelStride == 4) {
                val copyLen = minOf(width * 4, toRead)
                System.arraycopy(rowScratch, 0, output, dstOffset, copyLen)
                dstOffset += width * 4
            } else {
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    if (srcIdx + 3 < toRead && dstOffset + 3 < output.size) {
                        output[dstOffset++] = rowScratch[srcIdx]
                        output[dstOffset++] = rowScratch[srcIdx + 1]
                        output[dstOffset++] = rowScratch[srcIdx + 2]
                        output[dstOffset++] = rowScratch[srcIdx + 3]
                    }
                }
            }
        }
    }

    fun copyRgbaToBitmap(
        rgbaBytes: ByteArray,
        targetBitmap: Bitmap
    ): Bitmap {
        val tightBuffer = ByteBuffer.wrap(rgbaBytes)
        targetBitmap.copyPixelsFromBuffer(tightBuffer)
        return targetBitmap
    }

    fun bitmapToRgbaBytes(bitmap: Bitmap): ByteArray {
        val byteCount = bitmap.byteCount
        val bytes = ByteArray(byteCount)
        val buffer = ByteBuffer.wrap(bytes)
        bitmap.copyPixelsToBuffer(buffer)
        return bytes
    }

    @Suppress("DEPRECATION")
    fun getScreenMetrics(context: Context, windowManager: WindowManager): Triple<Int, Int, Int> {
        val density = context.resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), density)
        } else {
            val metrics = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        }
    }

    fun acquireCaptureWakeLock(context: Context, tag: String): PowerManager.WakeLock? =
        runCatching {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return@runCatching null
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to acquire capture wake lock", err)
        }.getOrNull()

    fun releaseCaptureWakeLock(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        runCatching {
            if (wakeLock.isHeld) wakeLock.release()
        }.onFailure { err ->
            Log.w(TAG, "Failed to release capture wake lock", err)
        }
    }

    private const val TAG = "FrameBufferUtils"
}

/**
 * Fixed 2-buffer ping-pong RGBA pool (`rgbaA` and `rgbaB`) allocated once at capture dimensions
 * so long games never churn native `Bitmap` ashmem allocations inside `onImageAvailable`.
 */
internal class PingPongBitmapPool {
    private val lock = Any()
    private var rgbaA: ByteArray? = null
    private var rgbaB: ByteArray? = null
    private var rowScratch = ByteArray(0)
    private var width: Int = 0
    private var height: Int = 0
    private var readIndex: Int = 0
    private var hasFrame: Boolean = false

    @Volatile
    var latestSequence: Long = 0L
        private set

    fun prepare(targetWidth: Int, targetHeight: Int) {
        if (targetWidth <= 0 || targetHeight <= 0) return
        val expectedBytes = targetWidth * targetHeight * 4
        synchronized(lock) {
            if (width == targetWidth && height == targetHeight &&
                rgbaA?.size == expectedBytes && rgbaB?.size == expectedBytes
            ) {
                hasFrame = false
                readIndex = 0
                latestSequence = 0L
                return
            }
            rgbaA = ByteArray(expectedBytes)
            rgbaB = ByteArray(expectedBytes)
            width = targetWidth
            height = targetHeight
            readIndex = 0
            hasFrame = false
            latestSequence = 0L
        }
    }

    fun writeFrame(
        buffer: ByteBuffer,
        frameWidth: Int,
        frameHeight: Int,
        pixelStride: Int,
        rowStride: Int
    ): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        ensureDimensions(frameWidth, frameHeight)

        val writeIdx: Int
        val targetRgba: ByteArray
        synchronized(lock) {
            writeIdx = readIndex xor 1
            targetRgba = (if (writeIdx == 0) rgbaA else rgbaB) ?: return false
        }

        if (rowScratch.size < rowStride) {
            rowScratch = ByteArray(rowStride)
        }
        FrameBufferUtils.copyRgbaInto(
            buffer = buffer,
            width = frameWidth,
            height = frameHeight,
            pixelStride = pixelStride,
            rowStride = rowStride,
            output = targetRgba,
            rowScratch = rowScratch
        )

        synchronized(lock) {
            readIndex = writeIdx
            hasFrame = true
            latestSequence++
        }
        return true
    }

    fun <T> withLatestRgba(block: (rgba: ByteArray, width: Int, height: Int, sequence: Long) -> T): T? {
        synchronized(lock) {
            if (!hasFrame || width <= 0 || height <= 0) return null
            val src = (if (readIndex == 0) rgbaA else rgbaB) ?: return null
            return block(src, width, height, latestSequence)
        }
    }

    fun readLatestSnapshot(reusableOut: ByteArray?): FramePoolSnapshot? {
        synchronized(lock) {
            if (!hasFrame || width <= 0 || height <= 0) return null
            val src = (if (readIndex == 0) rgbaA else rgbaB) ?: return null
            val out = if (reusableOut != null && reusableOut.size == src.size) {
                reusableOut
            } else {
                ByteArray(src.size)
            }
            System.arraycopy(src, 0, out, 0, src.size)
            return FramePoolSnapshot(out, width, height, latestSequence)
        }
    }

    fun readLatestRgba(reusableOut: ByteArray?): Triple<ByteArray, Int, Int>? {
        val snap = readLatestSnapshot(reusableOut) ?: return null
        return Triple(snap.rgbaBytes, snap.width, snap.height)
    }

    fun copyLatestBitmap(): Bitmap? {
        val latest = readLatestSnapshot(null) ?: return null
        val bmp = Bitmap.createBitmap(latest.width, latest.height, Bitmap.Config.ARGB_8888)
        return FrameBufferUtils.copyRgbaToBitmap(latest.rgbaBytes, bmp)
    }

    fun release() {
        synchronized(lock) {
            rgbaA = null
            rgbaB = null
            width = 0
            height = 0
            readIndex = 0
            hasFrame = false
            latestSequence = 0L
            rowScratch = ByteArray(0)
        }
    }

    private fun ensureDimensions(frameWidth: Int, frameHeight: Int) {
        val needsRealloc = synchronized(lock) {
            width != frameWidth || height != frameHeight || rgbaA == null || rgbaB == null
        }
        if (needsRealloc) {
            prepare(frameWidth, frameHeight)
        }
    }
}
