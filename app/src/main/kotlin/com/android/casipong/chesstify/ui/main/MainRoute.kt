package com.android.casipong.chesstify.ui.main

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.service.ChessAppMonitor
import com.android.casipong.chesstify.service.ChessAssistantService
import com.android.casipong.chesstify.vision.capture.MediaProjectionHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PendingNotificationAction {
    NONE,
    START_OVERLAY,
    START_CAPTURE,
    ADJUST_BOARD_BOX,
    ARM_AUTO_POPUP
}

@Composable
fun MainRoute(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val preferences = remember(context) { AssistantPreferences(context) }
    val diagnosticsLogPath = remember(context) { PerfLog.describeLogPath(context) }
    var pendingAction by remember { mutableStateOf(PendingNotificationAction.NONE) }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshOverlayPermission(Settings.canDrawOverlays(context))
    }

    val usageAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshUsageStatsPermission(ChessAppMonitor.hasUsageStatsPermission(context))
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ChessAssistantService.startCapture(context, result.resultCode, data)
        } else {
            ChessAssistantService.cancelPreparedCapture(context)
        }
    }

    val launchCaptureConsent = {
        // Pre-create ChessAssistantService while MainActivity is in TOP foreground state so
        // cold-start service initialization finishes while the user grants MediaProjection consent.
        runCatching { ChessAssistantService.prepareForCapture(context) }
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(MediaProjectionHolder.createScreenCaptureIntent(manager))
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        when (pendingAction) {
            PendingNotificationAction.START_OVERLAY -> {
                if (Settings.canDrawOverlays(context)) ChessAssistantService.start(context)
            }
            PendingNotificationAction.START_CAPTURE -> launchCaptureConsent()
            PendingNotificationAction.ADJUST_BOARD_BOX -> {
                if (Settings.canDrawOverlays(context)) ChessAssistantService.showBoardCalibrationBox(context)
            }
            PendingNotificationAction.ARM_AUTO_POPUP -> ChessAssistantService.armAutoPopup(context)
            PendingNotificationAction.NONE -> Unit
        }
        pendingAction = PendingNotificationAction.NONE
    }

    val needsNotificationPermission = {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(preferences) {
        viewModel.refreshOverlayPermission(Settings.canDrawOverlays(context))
        viewModel.refreshUsageStatsPermission(ChessAppMonitor.hasUsageStatsPermission(context))
        launch {
            preferences.moveTimeMsFlow.collect { savedMs ->
                EngineSessionHolder.updateMoveTimeOnly(savedMs)
            }
        }
        launch {
            preferences.playStyleFlow.collect { savedStyle ->
                EngineSessionHolder.setPlayStyle(savedStyle)
            }
        }
        combine(
            preferences.autoPopupEnabledFlow,
            preferences.includeBrowserPopupFlow
        ) { enabled, includeBrowser -> enabled to includeBrowser }.collect { (enabled, includeBrowser) ->
            viewModel.syncAutoPopupPrefs(enabled, includeBrowser)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshOverlayPermission(Settings.canDrawOverlays(context))
        viewModel.refreshUsageStatsPermission(ChessAppMonitor.hasUsageStatsPermission(context))
    }

    MainScreen(
        state = state,
        onSquareTapped = viewModel::onSquareTapped,
        onPromotionSelected = viewModel::onPromotionSelected,
        onDismissPromotion = viewModel::onDismissPromotion,
        onFlipOrientation = viewModel::onFlipOrientation,
        onResetBoard = viewModel::onResetBoard,
        onMoveTimeChanged = { newMs ->
            viewModel.onMoveTimeChanged(newMs)
            coroutineScope.launch { preferences.saveMoveTimeMs(newMs) }
        },
        onPlayStyleSelected = { style ->
            viewModel.onPlayStyleSelected(style)
            coroutineScope.launch { preferences.savePlayStyle(style) }
        },
        onFenInputChanged = viewModel::onFenInputChanged,
        onLoadFen = { viewModel.onLoadFen() },
        onPasteFen = {
            coroutineScope.launch {
                val clipData = clipboard.getClipEntry()?.clipData
                val clipText = clipData
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
                    ?.trim()
                if (!clipText.isNullOrEmpty()) viewModel.onLoadFen(clipText)
            }
        },
        onCopyFen = {
            coroutineScope.launch {
                val clipData = ClipData.newPlainText("FEN", state.snapshot.fen)
                clipboard.setClipEntry(ClipEntry(clipData))
            }
        },
        onReanalyze = viewModel::onReanalyze,
        onToggleOverlay = {
            val canDraw = Settings.canDrawOverlays(context)
            viewModel.refreshOverlayPermission(canDraw)
            when {
                !canDraw -> overlayPermissionLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
                state.isOverlayActive -> ChessAssistantService.stop(context)
                needsNotificationPermission() -> {
                    pendingAction = PendingNotificationAction.START_OVERLAY
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                else -> ChessAssistantService.start(context)
            }
        },
        onSelectOverlayMode = viewModel::onSelectOverlayMode,
        onToggleCapture = {
            if (state.captureTelemetry.isCapturing) {
                ChessAssistantService.stopCapture(context)
            } else if (needsNotificationPermission()) {
                pendingAction = PendingNotificationAction.START_CAPTURE
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                launchCaptureConsent()
            }
        },
        onToggleVisionDebug = viewModel::onToggleVisionDebug,
        onAdjustBoardBox = {
            val canDraw = Settings.canDrawOverlays(context)
            viewModel.refreshOverlayPermission(canDraw)
            when {
                !canDraw -> overlayPermissionLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
                needsNotificationPermission() -> {
                    pendingAction = PendingNotificationAction.ADJUST_BOARD_BOX
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                else -> ChessAssistantService.showBoardCalibrationBox(context)
            }
        },
        onAutoDetectBoard = {
            coroutineScope.launch {
                preferences.clearLockedRoi(ChessAssistantService.foregroundPackage.value)
            }
            if (state.isOverlayActive || state.captureTelemetry.isCapturing) {
                ChessAssistantService.autoDetectBoard(context)
            }
        },
        onResetBoardLock = {
            coroutineScope.launch {
                preferences.clearLockedRoi(ChessAssistantService.foregroundPackage.value)
            }
            if (state.isOverlayActive || state.captureTelemetry.isCapturing) {
                ChessAssistantService.resetBoardLock(context)
            }
        },
        onRequestUsageAccess = {
            usageAccessLauncher.launch(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        },
        onToggleAutoPopup = { enabled ->
            coroutineScope.launch { preferences.setAutoPopupEnabled(enabled) }
            if (enabled) {
                if (needsNotificationPermission()) {
                    pendingAction = PendingNotificationAction.ARM_AUTO_POPUP
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    ChessAssistantService.armAutoPopup(context)
                }
            }
        },
        onToggleIncludeBrowser = { include ->
            coroutineScope.launch { preferences.setIncludeBrowserPopup(include) }
        },
        diagnosticsLogPath = diagnosticsLogPath,
        onShareDiagnosticsLog = {
            coroutineScope.launch {
                withContext(Dispatchers.IO) { PerfLog.flushNow() }
                val file = PerfLog.resolveLogFile(context)
                if (!file.exists() || file.length() == 0L) {
                    Toast.makeText(context, "Diagnostics log is empty yet", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "Chesstify diagnostics log")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(sendIntent, "Share diagnostics log"))
                }.onFailure { error ->
                    Toast.makeText(
                        context,
                        "Could not share log: ${error.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        },
        onCopyDiagnosticsLog = {
            coroutineScope.launch {
                val text = withContext(Dispatchers.IO) {
                    PerfLog.flushNow()
                    val raw = PerfLog.readLogText(context)
                    val maxChars = 200_000
                    if (raw.length <= maxChars) raw else raw.takeLast(maxChars)
                }
                if (text.isBlank()) {
                    Toast.makeText(context, "Diagnostics log is empty yet", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                runCatching {
                    val clipData = ClipData.newPlainText("Chesstify diagnostics", text)
                    clipboard.setClipEntry(ClipEntry(clipData))
                    Toast.makeText(context, "Diagnostics log copied", Toast.LENGTH_SHORT).show()
                }.onFailure { error ->
                    Toast.makeText(
                        context,
                        "Could not copy log: ${error.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        },
        modifier = modifier
    )
}
