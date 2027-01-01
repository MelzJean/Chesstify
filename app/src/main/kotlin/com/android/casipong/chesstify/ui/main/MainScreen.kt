package com.android.casipong.chesstify.ui.main

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.ui.theme.ChesstifyTheme
import com.android.casipong.chesstify.ui.theme.MissionControlColors

@Composable
fun MainScreen(
    state: MainUiState,
    onSquareTapped: (String) -> Unit,
    onPromotionSelected: (Char) -> Unit,
    onDismissPromotion: () -> Unit,
    onFlipOrientation: () -> Unit,
    onResetBoard: () -> Unit,
    onMoveTimeChanged: (Int) -> Unit,
    onPlayStyleSelected: (PlayStyle) -> Unit,
    onFenInputChanged: (String) -> Unit,
    onLoadFen: () -> Unit,
    onPasteFen: () -> Unit,
    onCopyFen: () -> Unit,
    onReanalyze: () -> Unit,
    onToggleOverlay: () -> Unit,
    onSelectOverlayMode: (OverlayMode) -> Unit,
    onToggleCapture: () -> Unit,
    onToggleVisionDebug: (Boolean) -> Unit,
    onAdjustBoardBox: () -> Unit,
    onAutoDetectBoard: () -> Unit,
    onResetBoardLock: () -> Unit,
    onRequestUsageAccess: () -> Unit,
    onToggleAutoPopup: (Boolean) -> Unit,
    onToggleIncludeBrowser: (Boolean) -> Unit,
    diagnosticsLogPath: String,
    onShareDiagnosticsLog: () -> Unit,
    onCopyDiagnosticsLog: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTabName by rememberSaveable { mutableStateOf(MainTab.CAPTURE.name) }
    val selectedTab = MainTab.entries.firstOrNull { it.name == selectedTabName } ?: MainTab.CAPTURE

    LaunchedEffect(selectedTab) {
        if (selectedTab == MainTab.BOARD || selectedTab == MainTab.ENGINE) {
            EngineSessionHolder.ensureStarted()
        }
    }

    val captureScroll = rememberScrollState()
    val boardScroll = rememberScrollState()
    val engineScroll = rememberScrollState()

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .fillMaxSize()
            .background(MissionControlColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 520.dp)
        ) {
            MainHeaderBar(
                isEngineReady = state.isEngineReady,
                onFlipOrientation = onFlipOrientation,
                onResetBoard = onResetBoard
            )

            Crossfade(
                targetState = selectedTab,
                animationSpec = tween(durationMillis = 180),
                label = "MissionControlTabSwitch",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { tab ->
                when (tab) {
                    MainTab.CAPTURE -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(captureScroll)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            QuickTelemetryBanner(
                                evaluation = state.evaluation,
                                isEngineReady = state.isEngineReady,
                                engineError = state.engineError
                            )

                            ScreenCaptureCard(
                                telemetry = state.captureTelemetry,
                                onToggleCapture = onToggleCapture
                            )

                            VisionDebugPreviewCard(
                                enabled = state.visionDebugEnabled,
                                isCapturing = state.captureTelemetry.isCapturing,
                                syncStatus = state.syncStatus,
                                detection = state.visionDetection,
                                onToggleEnabled = onToggleVisionDebug,
                                onAdjustBoardBox = onAdjustBoardBox,
                                onAutoDetectBoard = onAutoDetectBoard,
                                onResetBoardLock = onResetBoardLock
                            )

                            FloatingOverlayLauncherCard(
                                hasOverlayPermission = state.hasOverlayPermission,
                                isOverlayActive = state.isOverlayActive,
                                overlayMode = state.overlayMode,
                                onToggleOverlay = onToggleOverlay,
                                onSelectOverlayMode = onSelectOverlayMode,
                                hasUsageStatsPermission = state.hasUsageStatsPermission,
                                autoPopupEnabled = state.autoPopupEnabled,
                                includeBrowserPopup = state.includeBrowserPopup,
                                foregroundPackage = state.foregroundPackage,
                                onRequestUsageAccess = onRequestUsageAccess,
                                onToggleAutoPopup = onToggleAutoPopup,
                                onToggleIncludeBrowser = onToggleIncludeBrowser,
                                includeAutoPopupSection = true
                            )
                        }
                    }

                    MainTab.BOARD -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(boardScroll)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            LiveTacticalBoardCard(
                                snapshot = state.snapshot,
                                orientation = state.orientation,
                                userSide = state.userSide,
                                selectedSquare = state.selectedSquare,
                                legalTargetSquares = state.legalTargetSquares,
                                lastMoveUci = state.lastMoveUci,
                                kingInCheckSquare = state.kingInCheckSquare,
                                evaluation = state.evaluation,
                                isUserTurn = state.isUserTurn,
                                onSquareTapped = onSquareTapped
                            )

                            EngineTelemetryCard(
                                evaluation = state.evaluation,
                                gameStatusLabel = state.gameStatusLabel,
                                isEngineReady = state.isEngineReady,
                                engineError = state.engineError
                            )
                        }
                    }

                    MainTab.ENGINE -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(engineScroll)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            PlayStyleMovetimeCard(
                                moveTimeMs = state.moveTimeMs,
                                playStyle = state.playStyle,
                                onMoveTimeChanged = onMoveTimeChanged,
                                onPlayStyleSelected = onPlayStyleSelected
                            )

                            FenPositionCard(
                                fenInput = state.fenInput,
                                fenError = state.fenError,
                                onFenInputChanged = onFenInputChanged,
                                onLoadFen = onLoadFen,
                                onPasteFen = onPasteFen,
                                onCopyFen = onCopyFen,
                                onReanalyze = onReanalyze
                            )

                            DiagnosticsLogCard(
                                logPath = diagnosticsLogPath,
                                onShareLog = onShareDiagnosticsLog,
                                onCopyLog = onCopyDiagnosticsLog
                            )
                        }
                    }
                }
            }

            MainBottomNavBar(
                selectedTab = selectedTab,
                onSelectTab = { nextTab -> selectedTabName = nextTab.name }
            )
        }

        if (state.pendingPromotion != null) {
            PromotionPickerDialog(
                onSelectPiece = onPromotionSelected,
                onDismiss = onDismissPromotion
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun MainScreenPreview() {
    ChesstifyTheme {
        MainScreen(
            state = MainUiState(isEngineReady = true, hasOverlayPermission = true),
            onSquareTapped = {},
            onPromotionSelected = {},
            onDismissPromotion = {},
            onFlipOrientation = {},
            onResetBoard = {},
            onMoveTimeChanged = {},
            onPlayStyleSelected = {},
            onFenInputChanged = {},
            onLoadFen = {},
            onPasteFen = {},
            onCopyFen = {},
            onReanalyze = {},
            onToggleOverlay = {},
            onSelectOverlayMode = {},
            onToggleCapture = {},
            onToggleVisionDebug = {},
            onAdjustBoardBox = {},
            onAutoDetectBoard = {},
            onResetBoardLock = {},
            onRequestUsageAccess = {},
            onToggleAutoPopup = {},
            onToggleIncludeBrowser = {},
            diagnosticsLogPath = "/storage/emulated/0/Android/data/com.android.casipong.chesstify/files/diagnostics/chesstify-perf.txt",
            onShareDiagnosticsLog = {},
            onCopyDiagnosticsLog = {}
        )
    }
}
