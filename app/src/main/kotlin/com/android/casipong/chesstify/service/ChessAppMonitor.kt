package com.android.casipong.chesstify.service

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import com.android.casipong.chesstify.ui.capture.ScreenCapturePermissionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Polls [UsageStatsManager] every 1500ms while armed to detect foreground chess apps
 * and automatically show or hide the floating overlay.
 */
class ChessAppMonitor(
    private val context: Context,
    private val onChessAppForegroundChanged: (isChessAppActive: Boolean, foregroundPackage: String?) -> Unit
) {
    private val usageStatsManager =
        context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _foregroundPackage = MutableStateFlow<String?>(null)
    val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

    @Volatile
    private var monitoredPackages: Set<String> = DEFAULT_CHESS_PACKAGES

    @Volatile
    private var lastKnownActivity: Pair<String, String?>? = null

    private var lastDispatchedChessActive: Boolean? = null
    private var pollJob: Job? = null

    fun setIncludeBrowsers(includeBrowsers: Boolean) {
        monitoredPackages = if (includeBrowsers) {
            DEFAULT_CHESS_PACKAGES + BROWSER_PACKAGES
        } else {
            DEFAULT_CHESS_PACKAGES
        }
    }

    fun start() {
        if (pollJob?.isActive == true) return
        lastDispatchedChessActive = null
        pollJob = scope.launch {
            while (isActive) {
                pollOnce()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        lastDispatchedChessActive = null
    }

    fun shutdown() {
        stop()
        scope.cancel()
    }

    private fun pollOnce() {
        if (!hasUsageStatsPermission(context)) return
        val (pkg, className) = queryCurrentForegroundActivity() ?: return

        // Never treat Chesstify, its capture consent trampoline, or Android's capture prompt as leaving the chess app,
        // and never overwrite _foregroundPackage with Chesstify's own package or SystemUI.
        if (pkg == context.packageName ||
            className == ScreenCapturePermissionActivity::class.java.name ||
            pkg in IGNORED_SYSTEM_PACKAGES
        ) {
            return
        }

        _foregroundPackage.value = pkg
        val isChessApp = pkg in monitoredPackages ||
            pkg.startsWith("org.lichess.") ||
            pkg.contains("chess", ignoreCase = true)
        if (lastDispatchedChessActive != isChessApp) {
            lastDispatchedChessActive = isChessApp
            onChessAppForegroundChanged(isChessApp, pkg)
        }
    }

    private fun queryCurrentForegroundActivity(): Pair<String, String?>? {
        val manager = usageStatsManager ?: return null
        val endTime = System.currentTimeMillis()
        val startTime = endTime - EVENT_LOOKBACK_MS

        val events = try {
            manager.queryEvents(startTime, endTime)
        } catch (_: SecurityException) {
            return null
        } ?: return lastKnownActivity

        val event = UsageEvents.Event()
        var latestPkg: String? = null
        var latestClass: String? = null
        var latestTimestamp = 0L

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED &&
                event.timeStamp >= latestTimestamp &&
                !event.packageName.isNullOrBlank()
            ) {
                latestTimestamp = event.timeStamp
                latestPkg = event.packageName
                latestClass = event.className
            }
        }

        if (latestPkg != null) {
            lastKnownActivity = latestPkg to latestClass
        }
        return lastKnownActivity
    }

    companion object {
        private const val POLL_INTERVAL_MS = 1_500L
        private const val EVENT_LOOKBACK_MS = 15_000L

        val IGNORED_SYSTEM_PACKAGES: Set<String> = setOf(
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller"
        )

        val DEFAULT_CHESS_PACKAGES: Set<String> = setOf(
            "org.lichess.mobileapp",
            "com.chess",
            "com.chess.clock",
            "com.google.android.apps.chromecast"
        )

        val BROWSER_PACKAGES: Set<String> = setOf(
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.sec.android.app.sbrowser",
            "com.brave.browser"
        )

        fun hasUsageStatsPermission(context: Context): Boolean {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }
}
