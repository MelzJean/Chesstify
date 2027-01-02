package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.vision.capture.CapturedFrame

/**
 * Prevents back-to-back multi-second YOLOv8 CPU burn and thermal throttling when no chessboard is
 * visible on screen, while immediately waking on major scene transitions, fast-path mismatches,
 * or checkerboard hits.
 */
internal class YoloScanGate {

    @Volatile
    private var lastYoloFinishedAtMs = 0L

    @Volatile
    private var lastYoloAdvancedBoard = false

    @Volatile
    private var consecutiveUnsyncedMisses = 0

    @Volatile
    private var consecutiveSyncedNoAdvance = 0

    fun reset() {
        lastYoloFinishedAtMs = 0L
        lastYoloAdvancedBoard = false
        consecutiveUnsyncedMisses = 0
        consecutiveSyncedNoAdvance = 0
    }

    fun shouldRunYolo(
        nowMs: Long,
        frame: CapturedFrame,
        isSynced: Boolean,
        forceImmediateSync: Boolean,
        urgentRecovery: Boolean = false,
        hasActiveMismatch: Boolean = false,
        hasCheckerboardCandidate: () -> Boolean
    ): Boolean {
        if (forceImmediateSync) return true

        val elapsedSinceLast = nowMs - lastYoloFinishedAtMs
        if (isSynced && consecutiveSyncedNoAdvance > 0) {
            val backoff = when (consecutiveSyncedNoAdvance) {
                1 -> SYNCED_COOLDOWN_AFTER_MISS_MS
                2 -> SYNCED_NO_ADVANCE_BACKOFF_2_MS
                else -> SYNCED_NO_ADVANCE_BACKOFF_MAX_MS
            }
            return elapsedSinceLast >= backoff
        }

        if (urgentRecovery) {
            return elapsedSinceLast >= URGENT_RECOVERY_MIN_COOLDOWN_MS
        }

        if (isSynced) {
            val cooldown = if (lastYoloAdvancedBoard || hasActiveMismatch) {
                SYNCED_COOLDOWN_AFTER_APPLY_MS
            } else {
                SYNCED_COOLDOWN_AFTER_MISS_MS
            }
            return elapsedSinceLast >= cooldown
        }

        // Unsynced searching mode: reset backoff immediately on major app/screen transitions.
        if (frame.deltaScore >= MAJOR_SCENE_CHANGE_DELTA) {
            consecutiveUnsyncedMisses = 0
            return true
        }

        if (consecutiveUnsyncedMisses == 0) {
            return true
        }

        val missBackoffMs = when (consecutiveUnsyncedMisses) {
            1 -> UNSYNCED_MISS_1_BACKOFF_MS
            2 -> UNSYNCED_MISS_2_BACKOFF_MS
            else -> UNSYNCED_MISS_MAX_BACKOFF_MS
        }

        if (elapsedSinceLast >= missBackoffMs) {
            return true
        }

        // Below CHECKERBOARD_PRESENT_RETRY_MS, neither branch can pass — skip the expensive
        // full-screen comb search completely.
        if (elapsedSinceLast < CHECKERBOARD_PRESENT_RETRY_MS) {
            return false
        }

        return hasCheckerboardCandidate()
    }

    fun recordOutcome(
        finishedAtMs: Long,
        yoloSucceeded: Boolean,
        advancedBoard: Boolean,
        isSyncedNow: Boolean
    ) {
        lastYoloFinishedAtMs = finishedAtMs
        lastYoloAdvancedBoard = advancedBoard
        if (isSyncedNow) {
            consecutiveUnsyncedMisses = 0
            consecutiveSyncedNoAdvance = if (advancedBoard) {
                0
            } else {
                (consecutiveSyncedNoAdvance + 1).coerceAtMost(5)
            }
        } else {
            consecutiveSyncedNoAdvance = 0
            consecutiveUnsyncedMisses = if (yoloSucceeded) {
                0
            } else {
                (consecutiveUnsyncedMisses + 1).coerceAtMost(10)
            }
        }
    }

    companion object {
        private const val URGENT_RECOVERY_MIN_COOLDOWN_MS = 40L
        private const val SYNCED_COOLDOWN_AFTER_APPLY_MS = 120L
        private const val SYNCED_COOLDOWN_AFTER_MISS_MS = 350L
        private const val SYNCED_NO_ADVANCE_BACKOFF_2_MS = 750L
        private const val SYNCED_NO_ADVANCE_BACKOFF_MAX_MS = 1_500L
        private const val CHECKERBOARD_PRESENT_RETRY_MS = 650L
        private const val UNSYNCED_MISS_1_BACKOFF_MS = 1_800L
        private const val UNSYNCED_MISS_2_BACKOFF_MS = 3_600L
        private const val UNSYNCED_MISS_MAX_BACKOFF_MS = 4_000L
        private const val MAJOR_SCENE_CHANGE_DELTA = 0.12f
    }
}
