package com.android.casipong.chesstify.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.service.ChessAssistantService
import com.android.casipong.chesstify.vision.capture.CaptureTelemetry
import com.android.casipong.chesstify.vision.recognition.VisionDetectionResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainViewModel : ViewModel() {

    private val localUiState = MutableStateFlow(LocalUiState())
    private var sliderDebounceJob: Job? = null

    private val engineFlows = combine(
        EngineSessionHolder.evaluation,
        EngineSessionHolder.isEngineReady,
        EngineSessionHolder.engineError,
        ChessAssistantService.captureTelemetry,
        ChessAssistantService.visionDetection
    ) { eval, ready, error, telemetry, vision ->
        EngineSnapshotBundle(eval, ready, error, telemetry, vision)
    }

    val uiState: StateFlow<MainUiState> = combine(
        localUiState,
        EngineSessionHolder.sessionState,
        engineFlows,
        ChessAssistantService.foregroundPackage
    ) { local, session, engineBundle, fgPackage ->
        val eval = engineBundle.evaluation
        val syncedEval = when {
            session.selectedEvaluation.fen == session.snapshot.fen -> session.selectedEvaluation
            eval.fen == session.snapshot.fen -> eval
            else -> EngineEvaluation(
                fen = session.snapshot.fen,
                sideToMove = session.snapshot.sideToMove,
                isSearching = engineBundle.isReady
            )
        }
        MainUiState(
            snapshot = session.snapshot,
            evaluation = syncedEval,
            isEngineReady = engineBundle.isReady,
            engineError = engineBundle.error,
            orientation = session.orientation,
            userSide = session.userSide,
            isUserTurn = session.isUserTurn,
            selectedSquare = local.selectedSquare,
            legalTargetSquares = local.legalTargetSquares,
            lastMoveUci = session.lastMoveUci,
            moveTimeMs = session.moveTimeMs,
            playStyle = session.playStyle,
            fenInput = local.fenInput,
            fenError = local.fenError,
            gameStatusLabel = session.gameStatusLabel,
            kingInCheckSquare = session.kingInCheckSquare,
            pendingPromotion = local.pendingPromotion,
            overlayMode = session.overlayMode,
            isOverlayActive = session.isOverlayActive,
            hasOverlayPermission = local.hasOverlayPermission,
            captureTelemetry = engineBundle.captureTelemetry,
            syncStatus = session.syncStatus,
            visionDebugEnabled = local.visionDebugEnabled,
            visionDetection = engineBundle.visionDetection,
            hasUsageStatsPermission = local.hasUsageStatsPermission,
            autoPopupEnabled = local.autoPopupEnabled,
            includeBrowserPopup = local.includeBrowserPopup,
            foregroundPackage = fgPackage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = MainUiState()
    )

    private data class EngineSnapshotBundle(
        val evaluation: EngineEvaluation,
        val isReady: Boolean,
        val error: String?,
        val captureTelemetry: CaptureTelemetry,
        val visionDetection: VisionDetectionResult
    )

    init {
        EngineSessionHolder.warmUpEngineOnly()
    }

    fun refreshOverlayPermission(granted: Boolean) {
        localUiState.update { it.copy(hasOverlayPermission = granted) }
    }

    fun onSelectOverlayMode(mode: OverlayMode) {
        EngineSessionHolder.setOverlayMode(mode)
    }

    fun onToggleVisionDebug(enabled: Boolean) {
        localUiState.update { it.copy(visionDebugEnabled = enabled) }
    }

    fun refreshUsageStatsPermission(granted: Boolean) {
        localUiState.update { it.copy(hasUsageStatsPermission = granted) }
    }

    fun syncAutoPopupPrefs(autoPopupEnabled: Boolean, includeBrowser: Boolean) {
        localUiState.update {
            it.copy(autoPopupEnabled = autoPopupEnabled, includeBrowserPopup = includeBrowser)
        }
    }

    fun onSquareTapped(square: String) {
        val session = EngineSessionHolder.sessionState.value
        val local = localUiState.value
        val tappedLower = square.lowercase()

        if (local.pendingPromotion != null) {
            localUiState.update { it.copy(pendingPromotion = null) }
        }

        val currentlySelected = local.selectedSquare
        if (currentlySelected != null) {
            if (currentlySelected == tappedLower) {
                clearSelection()
                return
            }

            if (tappedLower in local.legalTargetSquares) {
                val matchingMoves = LegalPositionValidator.legalMovesFrom(
                    fen = session.snapshot.fen,
                    fromSquare = currentlySelected
                ).filter { it.substring(2, 4) == tappedLower }

                if (matchingMoves.size > 1 || matchingMoves.any { it.length == 5 }) {
                    localUiState.update {
                        it.copy(
                            pendingPromotion = PendingPromotion(
                                fromSquare = currentlySelected,
                                toSquare = tappedLower,
                                side = session.snapshot.sideToMove
                            )
                        )
                    }
                    return
                }

                val uciMove = matchingMoves.firstOrNull()
                if (uciMove != null) {
                    applyValidatedMove(uciMove)
                    return
                }
            }
        }

        selectSquareIfOwnPiece(tappedLower)
    }

    fun onPromotionSelected(promotionChar: Char) {
        val pending = localUiState.value.pendingPromotion ?: return
        applyValidatedMove("${pending.fromSquare}${pending.toSquare}${promotionChar.lowercaseChar()}")
    }

    fun onDismissPromotion() {
        localUiState.update { it.copy(pendingPromotion = null) }
    }

    fun onFlipOrientation() {
        EngineSessionHolder.flipOrientation()
    }

    fun onMoveTimeChanged(newMoveTimeMs: Int) {
        EngineSessionHolder.updateMoveTimeOnly(newMoveTimeMs)
        sliderDebounceJob?.cancel()
        sliderDebounceJob = viewModelScope.launch {
            delay(150L)
            EngineSessionHolder.analyzeCurrentPosition()
        }
    }

    fun onPlayStyleSelected(playStyle: PlayStyle) {
        EngineSessionHolder.setPlayStyle(playStyle)
    }

    fun onFenInputChanged(newFen: String) {
        localUiState.update { it.copy(fenInput = newFen, fenError = null) }
    }

    fun onLoadFen(fenOverride: String? = null) {
        val candidate = (fenOverride ?: localUiState.value.fenInput).trim()
        when (val result = EngineSessionHolder.loadFen(candidate)) {
            is LegalPositionValidator.ValidationResult.Invalid -> {
                localUiState.update {
                    it.copy(fenInput = candidate, fenError = result.reason)
                }
            }
            is LegalPositionValidator.ValidationResult.Valid -> {
                localUiState.update {
                    it.copy(
                        selectedSquare = null,
                        legalTargetSquares = emptySet(),
                        fenInput = result.normalizedFen,
                        fenError = null,
                        pendingPromotion = null
                    )
                }
            }
        }
    }

    fun onResetBoard() {
        onLoadFen(LegalPositionValidator.STANDARD_START_FEN)
    }

    fun onReanalyze() {
        EngineSessionHolder.analyzeCurrentPosition()
    }

    private fun selectSquareIfOwnPiece(square: String) {
        val session = EngineSessionHolder.sessionState.value
        val piece = session.snapshot.pieceAt(square)
        if (piece == null || piece.side != session.snapshot.sideToMove) {
            clearSelection()
            return
        }

        val targets = LegalPositionValidator.legalMovesFrom(session.snapshot.fen, square)
            .map { it.substring(2, 4) }
            .toSet()

        localUiState.update {
            it.copy(selectedSquare = square, legalTargetSquares = targets)
        }
    }

    private fun clearSelection() {
        localUiState.update {
            it.copy(
                selectedSquare = null,
                legalTargetSquares = emptySet(),
                pendingPromotion = null
            )
        }
    }

    private fun applyValidatedMove(uciMove: String) {
        when (val result = EngineSessionHolder.applyUciMove(uciMove)) {
            is LegalPositionValidator.ValidationResult.Invalid -> {
                localUiState.update {
                    it.copy(
                        selectedSquare = null,
                        legalTargetSquares = emptySet(),
                        pendingPromotion = null,
                        fenError = result.reason
                    )
                }
            }
            is LegalPositionValidator.ValidationResult.Valid -> {
                localUiState.update {
                    it.copy(
                        selectedSquare = null,
                        legalTargetSquares = emptySet(),
                        fenInput = result.normalizedFen,
                        fenError = null,
                        pendingPromotion = null
                    )
                }
            }
        }
    }

    override fun onCleared() {
        sliderDebounceJob?.cancel()
        super.onCleared()
    }

    companion object {
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MainViewModel() as T
            }
        }
    }
}
