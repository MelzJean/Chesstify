package com.android.casipong.chesstify

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.ui.capture.ScreenCapturePermissionActivity
import com.android.casipong.chesstify.vision.recognition.YoloChessDetector
import com.android.casipong.chesstify.vision.sync.OpeningReachabilitySolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Application entry point initializing the shared Stockfish UCI engine session,
 * pre-warming TFLite YOLOv8 + opening reachability tables in the background,
 * and tracking whether Chesstify's own full-screen UI is occluding the display.
 */
class ChesstifyApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val foregroundLock = Any()
    private val resumedFullScreenActivityIds = HashSet<Int>(4)

    override fun onCreate() {
        super.onCreate()
        PerfLog.initialize(this)
        val previousCrashHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                PerfLog.d(
                    "ChesstifyPerf",
                    "crash thread=${thread.name} err=${throwable::class.java.simpleName}: ${throwable.message}"
                )
                PerfLog.flushNow()
            }
            previousCrashHandler?.uncaughtException(thread, throwable)
        }
        EngineSessionHolder.warmUpEngineOnly()
        val prefs = AssistantPreferences(this@ChesstifyApp)
        appScope.launch(Dispatchers.IO) {
            prefs.moveTimeMsFlow.collect { savedMs ->
                EngineSessionHolder.updateMoveTimeOnly(savedMs)
            }
        }
        appScope.launch(Dispatchers.IO) {
            prefs.playStyleFlow.collect { savedStyle ->
                EngineSessionHolder.setPlayStyle(savedStyle)
            }
        }
        appScope.launch(Dispatchers.IO) {
            // Stagger heavy 50 MB TFLite delegate warm-up slightly past initial Activity/Service
            // startup so cold-start MediaProjection consent never contends with GPU compilation.
            delay(1_200L)
            YoloChessDetector.warmUpShared(this@ChesstifyApp)
        }
        appScope.launch(Dispatchers.Default) {
            delay(600L)
            OpeningReachabilitySolver.warmUp()
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is ScreenCapturePermissionActivity) return
                synchronized(foregroundLock) {
                    if (activity.isInMultiWindowMode) {
                        resumedFullScreenActivityIds.remove(System.identityHashCode(activity))
                    } else {
                        resumedFullScreenActivityIds.add(System.identityHashCode(activity))
                    }
                    isSelfInForeground = resumedFullScreenActivityIds.isNotEmpty()
                }
            }

            override fun onActivityPaused(activity: Activity) {
                if (activity is ScreenCapturePermissionActivity) return
                synchronized(foregroundLock) {
                    resumedFullScreenActivityIds.remove(System.identityHashCode(activity))
                    isSelfInForeground = resumedFullScreenActivityIds.isNotEmpty()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is ScreenCapturePermissionActivity) return
                synchronized(foregroundLock) {
                    resumedFullScreenActivityIds.remove(System.identityHashCode(activity))
                    isSelfInForeground = resumedFullScreenActivityIds.isNotEmpty()
                }
            }

            override fun onActivityDestroyed(activity: Activity) {
                synchronized(foregroundLock) {
                    resumedFullScreenActivityIds.remove(System.identityHashCode(activity))
                    isSelfInForeground = resumedFullScreenActivityIds.isNotEmpty()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        PerfLog.d("ChesstifyPerf", "trimMemory level=$level")
    }

    companion object {
        @Volatile
        var isSelfInForeground: Boolean = false
            private set
    }
}
