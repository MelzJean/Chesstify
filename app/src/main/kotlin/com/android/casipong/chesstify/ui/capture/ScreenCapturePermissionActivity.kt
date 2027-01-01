package com.android.casipong.chesstify.ui.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.android.casipong.chesstify.service.ChessAssistantService
import com.android.casipong.chesstify.vision.capture.MediaProjectionHolder
import kotlinx.coroutines.launch

/**
 * Transparent trampoline Activity that requests single-use `MediaProjection` consent
 * directly over the active chess app without bringing `MainActivity` to the foreground.
 *
 * Pre-warms [ChessAssistantService] while the system consent dialog is displayed and stays
 * alive in `TOP` process state until `startForeground(..., MEDIA_PROJECTION)` and
 * `createVirtualDisplay(...)` finish attaching on Android 14–16.
 */
class ScreenCapturePermissionActivity : ComponentActivity() {

    private var requestLaunched = false

    private val captureConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ChessAssistantService.startCapture(
                    context = applicationContext,
                    resultCode = result.resultCode,
                    resultData = data
                )
                lifecycleScope.launch {
                    ChessAssistantService.awaitCaptureStartHandled()
                    finishSilently()
                }
            } else {
                ChessAssistantService.cancelPreparedCapture(applicationContext)
                finishSilently()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestLaunched = savedInstanceState?.getBoolean(KEY_REQUEST_LAUNCHED) == true
        if (requestLaunched) return

        requestLaunched = true
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionManager == null) {
            finishSilently()
            return
        }

        // Pre-create ChessAssistantService while this Activity is in TOP foreground state so
        // cold-start service initialization completes before the user taps "Start now".
        runCatching { ChessAssistantService.prepareForCapture(applicationContext) }

        try {
            captureConsentLauncher.launch(MediaProjectionHolder.createScreenCaptureIntent(projectionManager))
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to launch MediaProjection consent dialog", t)
            ChessAssistantService.cancelPreparedCapture(applicationContext)
            finishSilently()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_REQUEST_LAUNCHED, requestLaunched)
    }

    private fun finishSilently() {
        if (isFinishing || isDestroyed) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val TAG = "CapturePermActivity"
        private const val KEY_REQUEST_LAUNCHED = "request_launched"

        fun createLaunchIntent(context: Context): Intent =
            Intent(context, ScreenCapturePermissionActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            }

        fun launch(context: Context) {
            runCatching {
                context.startActivity(createLaunchIntent(context))
            }.onFailure { err ->
                Log.w(TAG, "Failed to start ScreenCapturePermissionActivity", err)
            }
        }
    }
}
