package com.android.casipong.chesstify.vision.capture

import androidx.compose.runtime.Immutable

/**
 * Immutable telemetry snapshot for the in-memory `MediaProjection` capture pipeline.
 */
@Immutable
data class CaptureTelemetry(
    val isCapturing: Boolean = false,
    val statusLabel: String = "STOPPED",
    val fps: Float = 0f,
    val lastDeltaScore: Float = 0f,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val framesProcessed: Long = 0L,
    val framesDroppedStatic: Long = 0L,
    val stopReason: String? = null
)

/**
 * Lightweight wake signal emitted when [FrameChangeDetector] observes a settled ROI change.
 */
data class FrameChangeSignal(
    val deltaScore: Float,
    val timestampMs: Long,
    val isHeartbeat: Boolean = false
)

/**
 * In-memory RGBA frame packet materialized exclusively for the active recognition consumer.
 */
class CapturedFrame(
    val rgbaBytes: ByteArray,
    val width: Int,
    val height: Int,
    val deltaScore: Float,
    val timestampMs: Long,
    val isHeartbeat: Boolean = false
)
