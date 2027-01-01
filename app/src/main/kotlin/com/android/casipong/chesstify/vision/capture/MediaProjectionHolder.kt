package com.android.casipong.chesstify.vision.capture

import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build

/**
 * Thread-safe holder for the active single-use [MediaProjection] instance.
 *
 * Consent `Intent` tokens are never cached or reused across sessions.
 */
object MediaProjectionHolder {

    private val lock = Any()

    @Volatile
    private var activeProjection: MediaProjection? = null

    fun createScreenCaptureIntent(manager: MediaProjectionManager): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
    }

    fun set(projection: MediaProjection) {
        val previous: MediaProjection?
        synchronized(lock) {
            previous = activeProjection
            activeProjection = projection
        }
        if (previous != null && previous !== projection) {
            try {
                previous.stop()
            } catch (_: Exception) {
                // Previous projection was already torn down.
            }
        }
    }

    fun get(): MediaProjection? = activeProjection

    fun clear() {
        synchronized(lock) {
            activeProjection = null
        }
    }

    fun clearAndStop() {
        val toStop: MediaProjection?
        synchronized(lock) {
            toStop = activeProjection
            activeProjection = null
        }
        if (toStop != null) {
            try {
                toStop.stop()
            } catch (_: Exception) {
                // Projection already stopped.
            }
        }
    }
}
