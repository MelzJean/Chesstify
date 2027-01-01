package com.android.casipong.chesstify.core.model

/**
 * Synchronization status of the live computer-vision game tracker.
 */
enum class SyncStatus {
    IDLE,
    SEARCHING,
    SYNCED,
    PAUSED
}
