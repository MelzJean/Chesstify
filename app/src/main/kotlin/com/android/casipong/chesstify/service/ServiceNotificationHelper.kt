package com.android.casipong.chesstify.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import com.android.casipong.chesstify.MainActivity
import com.android.casipong.chesstify.R
import com.android.casipong.chesstify.ui.capture.ScreenCapturePermissionActivity

internal object ServiceNotificationHelper {

    const val CHANNEL_ID = "chesstify_overlay_channel"
    const val NOTIFICATION_ID = 4102

    fun foregroundServiceTypes(isCapturing: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0
        return if (isCapturing) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        }
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Chesstify Assistant",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the floating Stockfish overlay and screen capture active."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun notifyStatus(
        context: Context,
        isCapturing: Boolean,
        castingStopped: Boolean = false
    ) {
        notifyWithNotification(
            context = context,
            notification = buildNotification(
                context = context,
                isCapturing = isCapturing,
                castingStopped = castingStopped
            )
        )
    }

    fun notifyWithNotification(context: Context, notification: Notification) {
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    fun buildNotification(
        context: Context,
        isCapturing: Boolean,
        castingStopped: Boolean = false
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            context,
            1,
            Intent(context, ChessAssistantService::class.java).apply {
                action = ChessAssistantService.ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val reCastIntent = PendingIntent.getActivity(
            context,
            2,
            ScreenCapturePermissionActivity.createLaunchIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val contentText = when {
            isCapturing -> "Live Sync Active • Casting"
            castingStopped -> "Casting Stopped — Tap to Re-enable"
            else -> "Floating Stockfish board analysis is running."
        }

        val primaryTapIntent = if (!isCapturing && castingStopped) reCastIntent else openAppIntent

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Chesstify Assistant Active")
            .setContentText(contentText)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(primaryTapIntent)
            .apply {
                if (!isCapturing) {
                    addAction(0, "Re-Cast", reCastIntent)
                }
            }
            .addAction(0, "Stop", stopIntent)
            .build()
    }
}
