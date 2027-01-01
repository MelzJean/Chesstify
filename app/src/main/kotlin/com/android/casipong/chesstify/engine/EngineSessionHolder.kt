package com.android.casipong.chesstify.engine

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.EngineCandidateLine
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.OverlayMode
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.core.preferences.AssistantPreferences
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
data class SharedChessState(
    val snapshot: BoardSnapshot = LegalPositionValidator.createStartingSnapshot(),
    val orientation: PlayerSide = PlayerSide.WHITE,
    val userSide: PlayerSide = PlayerSide.WHITE,
    val lastMoveUci: String? = null,
    val moveTimeMs: Int = DEFAULT_MOVETIME_MS,
    val playStyle: PlayStyle = PlayStyle.DEFAULT,
    val kingInCheckSquare: String? = null,
    val gameStatusLabel: String = "White to move",
    val overlayMode: OverlayMode = OverlayMode.EXPANDED,
    val isOverlayActive: Boolean = false,
    val syncStatus: SyncStatus = SyncStatus.IDLE,
    val isCalibratingBoard: Boolean = false,
    val overlayWidthDp: Float = AssistantPreferences.DEFAULT_OVERLAY_WIDTH_DP,
    val showProjectedArrows: Boolean = true,
    val pipBoardVisible: Boolean = true,
    val isAssistantPaused: Boolean = false,
    val selectedPromotionPiece: Char? = null,
    val selectedEvaluation: EngineEvaluation = EngineEvaluation(),
    val stateVersion: Long = 0L
) {
    val isUserTurn: Boolean
        get() = snapshot.sideToMove == userSide

    companion object {
        const val MIN_MOVETIME_MS = 100
        const val MAX_MOVETIME_MS = 5000
        const val DEFAULT_MOVETIME_MS = 1000
    }
}

/**
 * Application-scoped singleton holding the single live [UciEngineController],
 * style-aware `MultiPV` move selection via [AggressiveMoveSelector], and
 * synchronized board/overlay state shared between `MainActivity` and `ChessAssistantService`.
 */
object EngineSessionHolder {

    private val engineController = UciEngineController()
    private val holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _sessionState = MutableStateFlow(SharedChessState())
    val sessionState: StateFlow<SharedChessState> = _sessionState.asStateFlow()

    private val trackedBoardLock = Any()
    private var trackedBoard: Board = Board()
    private var trackedBoardFen: String = LegalPositionValidator.STANDARD_START_FEN

    private data class CachedEvalEntry(
        val evaluation: EngineEvaluation,
        val budgetMs: Int,
        val playStyle: PlayStyle
    )

    private val evalCacheLock = Any()
    private val precomputedEvalCache = object : LinkedHashMap<String, CachedEvalEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEvalEntry>?): Boolean =
            size > MAX_CACHED_EVALUATIONS
    }

    private val placementHistoryLock = Any()
    private val placementVisitCounts = HashMap<String, Int>(64)

    private data class SelectionMemoKey(
        val fen: String,
        val playStyle: PlayStyle,
        val depth: Int,
        val isSearching: Boolean,
        val bestMove: String?,
        val candidates: List<EngineCandidateLine>
    )

    private val selectionMemoLock = Any()
    private var lastSelectionMemoKey: SelectionMemoKey? = null
    private var lastSelectionMemoValue: EngineEvaluation? = null

    private val previewStabilizerLock = Any()
    private var stabilizedFen: String = ""
    private var stabilizedStyle: PlayStyle = PlayStyle.DEFAULT
    private var stabilizedMove: String? = null
    private var stabilizedPonder: String? = null
    private var stabilizedPvLine: List<String> = emptyList()
    private var stabilizedAtElapsedMs: Long = 0L
    private var challengerMove: String? = null
    private var challengerDepthHits: Int = 0
    private var lastChallengerDepth: Int = 0

    @Volatile
    private var lastUserTurnEval: EngineEvaluation? = null

    @Volatile
    private var lastRejectedAnalysisKey: String? = null

    private var ponderPrecomputeJob: Job? = null

    private data class PositionIdentity(
        val fen: String,
        val orientation: PlayerSide,
        val userSide: PlayerSide,
        val syncStatus: SyncStatus,
        val isUserTurn: Boolean,
        val playStyle: PlayStyle,
        val moveTimeMs: Int
    )

    val evaluation: StateFlow<EngineEvaluation> = combine(
        engineController.evaluation,
        _sessionState.map {
            PositionIdentity(
                it.snapshot.fen,
                it.orientation,
                it.userSide,
                it.syncStatus,
                it.isUserTurn,
                it.playStyle,
                it.moveTimeMs
            )
        }.distinctUntilChanged()
    ) { eval, pos ->
        runCatching { sanitizeAndSelectEvaluation(eval, pos) }
            .getOrElse { eval.copy(bestMove = null, ponderMove = null) }
    }.stateIn(
        scope = holderScope,
        started = SharingStarted.Eagerly,
        initialValue = EngineEvaluation()
    )

    val isEngineReady: StateFlow<Boolean> = engineController.isReady
    val engineError: StateFlow<String?> = engineController.engineError

    @Volatile
    private var initialAnalysisDispatched = false

    @Volatile
    private var manualOrientationLocked = false

    @Volatile
    private var manualUserSideLocked = false

    val isManualOrientationLocked: Boolean
        get() = manualOrientationLocked

    val isManualUserSideLocked: Boolean
        get() = manualUserSideLocked

    init {
        holderScope.launch {
            engineController.evaluation.collect { rawEval ->
                if (!rawEval.isSearching && rawEval.fen.isNotBlank() && !rawEval.bestMove.isNullOrBlank()) {
                    val completedBudget = engineController.lastCompletedBudgetMs
                    val wasShortOpponentProbe = engineController.lastCompletedWasSpeculative &&
                        completedBudget <= MAX_OPPONENT_PROBE_MOVETIME_MS
                    if (!wasShortOpponentProbe) {
                        val activeStyle = _sessionState.value.playStyle
                        val selected = runCatching {
                            applyAggressiveSelection(rawEval, rawEval.fen, activeStyle)
                        }.getOrDefault(rawEval)
                        synchronized(evalCacheLock) {
                            precomputedEvalCache[rawEval.fen] = CachedEvalEntry(
                                evaluation = selected,
                                budgetMs = completedBudget,
                                playStyle = activeStyle
                            )
                        }
                    }
                }
            }
        }
        holderScope.launch {
            evaluation.collectLatest { selectedEval ->
                if (!selectedEval.bestMove.isNullOrBlank()) {
                    lastUserTurnEval = selectedEval
                }
                _sessionState.update { state ->
                    if (state.selectedEvaluation == selectedEval) {
                        state
                    } else {
                        state.copy(selectedEvaluation = selectedEval)
                    }
                }
            }
        }
    }

    /**
     * Boots the native Stockfish UCI handshake without running an unsolicited multi-second
     * search during cold app launch, keeping CPU and RAM calm while MediaProjection starts.
     */
    fun warmUpEngineOnly() {
        engineController.start()
    }

    fun ensureStarted() {
        engineController.start()
        if (!initialAnalysisDispatched) {
            initialAnalysisDispatched = true
            val state = _sessionState.value
            recordPlacementVisit(state.snapshot.fen, resetFirst = true)
            engineController.analyzePosition(
                fen = state.snapshot.fen,
                moveTimeMs = state.moveTimeMs,
                playStyle = state.playStyle,
                hasLegalPromotion = hasAnyLegalPromotion(state.snapshot.fen)
            )
        }
    }

    fun loadFen(fen: String): LegalPositionValidator.ValidationResult {
        ensureStarted()
        val result = LegalPositionValidator.validate(fen)
        if (result is LegalPositionValidator.ValidationResult.Valid) {
            val status = LegalPositionValidator.analyzeStatus(result.normalizedFen)
            lastUserTurnEval = null
            if (result.normalizedFen.substringBefore(' ') !=
                LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ')
            ) {
                engineController.resetPositionHistory()
            }
            recordPlacementVisit(result.normalizedFen, resetFirst = true)
            synchronized(evalCacheLock) { precomputedEvalCache.clear() }
            updateTrackedBoard(result.normalizedFen)
            _sessionState.update {
                it.copy(
                    snapshot = result.snapshot,
                    lastMoveUci = null,
                    selectedPromotionPiece = null,
                    gameStatusLabel = status.label,
                    kingInCheckSquare = status.kingInCheckSquare
                )
            }
            val current = _sessionState.value
            engineController.analyzePosition(
                fen = result.normalizedFen,
                moveTimeMs = current.moveTimeMs,
                playStyle = current.playStyle,
                hasLegalPromotion = hasAnyLegalPromotion(result.normalizedFen),
                force = true
            )
        }
        return result
    }

    fun applyUciMove(uciMove: String): LegalPositionValidator.ValidationResult {
        ensureStarted()
        val current = _sessionState.value
        val result = LegalPositionValidator.applyUciMove(current.snapshot.fen, uciMove)
        if (result is LegalPositionValidator.ValidationResult.Valid) {
            val status = LegalPositionValidator.analyzeStatus(result.normalizedFen)
            updateTrackedBoard(result.normalizedFen)
            recordPlacementVisit(result.normalizedFen, resetFirst = false)
            engineController.recordCanonicalPosition(result.normalizedFen)
            _sessionState.update {
                it.copy(
                    snapshot = result.snapshot,
                    lastMoveUci = uciMove,
                    selectedPromotionPiece = null,
                    gameStatusLabel = status.label,
                    kingInCheckSquare = status.kingInCheckSquare
                )
            }
            engineController.analyzePosition(
                fen = result.normalizedFen,
                moveTimeMs = current.moveTimeMs,
                playStyle = current.playStyle,
                hasLegalPromotion = hasAnyLegalPromotion(result.normalizedFen)
            )
        }
        return result
    }

    fun resetBoard() {
        clearManualLocks()
        loadFen(LegalPositionValidator.STANDARD_START_FEN)
    }

    fun flipOrientation() {
        manualOrientationLocked = true
        manualUserSideLocked = true
        var updatedState: SharedChessState? = null
        _sessionState.update { state ->
            val flipped = state.orientation.opposite()
            state.copy(
                orientation = flipped,
                userSide = flipped
            ).also { updatedState = it }
        }
        val state = updatedState ?: return
        if (state.syncStatus != SyncStatus.IDLE) {
            dispatchTurnAwareAnalysis(state)
        } else if (state.isUserTurn) {
            analyzeCurrentPosition()
        }
    }

    fun clearManualOrientationLock() {
        manualOrientationLocked = false
    }

    fun clearManualLocks() {
        manualOrientationLocked = false
        manualUserSideLocked = false
    }

    fun setOverlayWidthDp(widthDp: Float) {
        val clamped = widthDp.coerceIn(
            AssistantPreferences.MIN_OVERLAY_WIDTH_DP,
            AssistantPreferences.MAX_OVERLAY_WIDTH_DP
        )
        _sessionState.update { state ->
            if (state.overlayWidthDp == clamped) state else state.copy(overlayWidthDp = clamped)
        }
    }

    fun toggleProjectedArrows() {
        _sessionState.update { it.copy(showProjectedArrows = !it.showProjectedArrows) }
    }

    fun setPipBoardVisible(visible: Boolean) {
        _sessionState.update { state ->
            if (state.pipBoardVisible == visible) state else state.copy(pipBoardVisible = visible)
        }
    }

    fun setAssistantPaused(paused: Boolean) {
        _sessionState.update { state ->
            if (state.isAssistantPaused == paused) state else state.copy(isAssistantPaused = paused)
        }
        if (paused) {
            ponderPrecomputeJob?.cancel()
            ponderPrecomputeJob = null
            engineController.stopSearch()
        } else {
            val current = _sessionState.value
            if (current.syncStatus == SyncStatus.SYNCED) {
                dispatchTurnAwareAnalysis(current)
            }
        }
    }

    fun toggleAssistantPaused(): Boolean {
        val next = !_sessionState.value.isAssistantPaused
        setAssistantPaused(next)
        return next
    }

    fun selectPromotionPiece(promoChar: Char?) {
        val normalized = promoChar?.lowercaseChar()?.takeIf { it in charArrayOf('q', 'r', 'b', 'n') }
        _sessionState.update { state ->
            if (state.selectedPromotionPiece == normalized) {
                state
            } else {
                state.copy(selectedPromotionPiece = normalized)
            }
        }
    }

    fun updateMoveTimeOnly(moveTimeMs: Int) {
        val clamped = moveTimeMs.coerceIn(
            SharedChessState.MIN_MOVETIME_MS,
            SharedChessState.MAX_MOVETIME_MS
        )
        var increased = false
        _sessionState.update { state ->
            if (clamped > state.moveTimeMs) increased = true
            state.copy(moveTimeMs = clamped)
        }
        if (increased) {
            synchronized(evalCacheLock) {
                val iter = precomputedEvalCache.entries.iterator()
                while (iter.hasNext()) {
                    if (iter.next().value.budgetMs < clamped) iter.remove()
                }
            }
        }
    }

    fun setPlayStyle(playStyle: PlayStyle) {
        var changed = false
        _sessionState.update { state ->
            if (state.playStyle == playStyle) {
                state
            } else {
                changed = true
                state.copy(playStyle = playStyle)
            }
        }
        if (changed) {
            synchronized(evalCacheLock) {
                precomputedEvalCache.clear()
            }
            if (initialAnalysisDispatched) {
                val current = _sessionState.value
                if (!current.isAssistantPaused) {
                    if (current.syncStatus == SyncStatus.SYNCED) {
                        dispatchTurnAwareAnalysis(current)
                    } else if (current.isUserTurn) {
                        analyzeCurrentPosition()
                    }
                }
            }
        }
    }

    fun analyzeCurrentPosition() {
        ensureStarted()
        val current = _sessionState.value
        synchronized(evalCacheLock) {
            precomputedEvalCache.remove(current.snapshot.fen)
        }
        engineController.analyzePosition(
            fen = current.snapshot.fen,
            moveTimeMs = current.moveTimeMs,
            playStyle = current.playStyle,
            hasLegalPromotion = hasAnyLegalPromotion(current.snapshot.fen),
            force = true
        )
    }

    fun playQuickTestMove() {
        val current = _sessionState.value
        val candidate = evaluation.value.bestMove
            ?.takeIf { evaluation.value.fen == current.snapshot.fen }
            ?: LegalPositionValidator.firstLegalMove(current.snapshot.fen)
            ?: return
        applyUciMove(candidate)
    }

    fun setOverlayMode(mode: OverlayMode) {
        _sessionState.update { it.copy(overlayMode = mode) }
    }

    fun setOverlayActive(active: Boolean) {
        _sessionState.update { state ->
            val nextMode = if (active && state.overlayMode == OverlayMode.HIDDEN) {
                OverlayMode.EXPANDED
            } else {
                state.overlayMode
            }
            state.copy(isOverlayActive = active, overlayMode = nextMode)
        }
    }

    fun setSyncStatus(status: SyncStatus) {
        _sessionState.update { it.copy(syncStatus = status) }
    }

    fun setCalibratingBoard(calibrating: Boolean) {
        _sessionState.update { it.copy(isCalibratingBoard = calibrating) }
    }

    fun updateOrientationFromVision(orientation: PlayerSide) {
        if (manualOrientationLocked) return
        val current = _sessionState.value
        val isStartingPlacement = current.snapshot.fen.substringBefore(' ') ==
            LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ')
        _sessionState.update { state ->
            val sideLocked = (state.syncStatus == SyncStatus.SYNCED ||
                state.syncStatus == SyncStatus.PAUSED ||
                manualUserSideLocked) && !isStartingPlacement
            val resolvedOrientation = if (sideLocked) state.orientation else orientation
            val nextUserSide = if (manualUserSideLocked) state.userSide else resolvedOrientation
            if (state.orientation == resolvedOrientation && state.userSide == nextUserSide) state
            else state.copy(orientation = resolvedOrientation, userSide = nextUserSide)
        }
    }

    fun syncFromVision(
        snapshot: BoardSnapshot,
        orientation: PlayerSide,
        lastMoveUci: String?
    ) {
        ensureStarted()
        val current = _sessionState.value
        val isStartingPlacement = snapshot.fen.substringBefore(' ') ==
            LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ')
        val sideLocked = manualOrientationLocked ||
            (!isStartingPlacement &&
                (current.syncStatus == SyncStatus.SYNCED ||
                    current.syncStatus == SyncStatus.PAUSED))
        val effectiveOrientation = if (sideLocked) current.orientation else orientation
        val effectiveUserSide = when {
            manualUserSideLocked -> current.userSide
            sideLocked -> current.userSide
            else -> effectiveOrientation
        }
        PerfLog.d(
            PERF_TAG,
            "syncFromVision incomingOrientation=$orientation isStartingPlacement=$isStartingPlacement effectiveUserSide=$effectiveUserSide"
        )
        if (current.syncStatus == SyncStatus.SYNCED &&
            current.snapshot.fen == snapshot.fen &&
            current.orientation == effectiveOrientation &&
            current.userSide == effectiveUserSide &&
            current.lastMoveUci == lastMoveUci
        ) {
            return
        }

        val fenChanged = current.snapshot.fen != snapshot.fen
        if (isStartingPlacement && fenChanged) {
            synchronized(evalCacheLock) { precomputedEvalCache.clear() }
            recordPlacementVisit(snapshot.fen, resetFirst = true)
        } else if (fenChanged) {
            recordPlacementVisit(snapshot.fen, resetFirst = false)
        }
        // Record every live ply (both user and opponent moves) so Stockfish maintains exact
        // game repetition history across the entire match.
        engineController.recordCanonicalPosition(snapshot.fen)

        val status = LegalPositionValidator.analyzeStatus(snapshot.fen)
        updateTrackedBoard(snapshot.fen)
        var nextState: SharedChessState? = null
        _sessionState.update {
            it.copy(
                snapshot = snapshot,
                orientation = effectiveOrientation,
                userSide = effectiveUserSide,
                lastMoveUci = lastMoveUci,
                selectedPromotionPiece = if (it.snapshot.fen == snapshot.fen) {
                    it.selectedPromotionPiece
                } else {
                    null
                },
                gameStatusLabel = status.label,
                kingInCheckSquare = status.kingInCheckSquare,
                syncStatus = SyncStatus.SYNCED,
                stateVersion = it.stateVersion + 1L
            ).also { updated -> nextState = updated }
        }
        nextState?.let(::dispatchTurnAwareAnalysis)
    }

    private fun recordPlacementVisit(fen: String, resetFirst: Boolean) {
        val placement = fen.substringBefore(' ')
        synchronized(placementHistoryLock) {
            if (resetFirst) placementVisitCounts.clear()
            placementVisitCounts[placement] = (placementVisitCounts[placement] ?: 0) + 1
        }
    }

    private fun isRepeatedPlacement(fen: String): Boolean {
        val placement = fen.substringBefore(' ')
        return synchronized(placementHistoryLock) {
            (placementVisitCounts[placement] ?: 0) > 1
        }
    }

    private fun updateTrackedBoard(fen: String) {
        synchronized(trackedBoardLock) {
            if (trackedBoardFen == fen) return
            runCatching {
                trackedBoard = Board().apply { loadFromFen(fen) }
                trackedBoardFen = fen
            }
        }
    }

    private fun hasAnyLegalPromotion(fen: String): Boolean {
        return synchronized(trackedBoardLock) {
            val board = if (trackedBoardFen == fen) {
                trackedBoard
            } else {
                runCatching { Board().apply { loadFromFen(fen) } }.getOrNull() ?: return@synchronized false
            }
            val side = board.sideToMove
            val promoPawn = if (side == Side.WHITE) Piece.WHITE_PAWN else Piece.BLACK_PAWN
            val seventhRankMask = if (side == Side.WHITE) WHITE_SEVENTH_RANK_MASK else BLACK_SECOND_RANK_MASK
            if ((board.getBitboard(promoPawn) and seventhRankMask) == 0L) {
                false
            } else {
                runCatching {
                    board.legalMoves().any { it.promotion != null && it.promotion != Piece.NONE }
                }.getOrDefault(false)
            }
        }
    }

    private fun sanitizeAndSelectEvaluation(eval: EngineEvaluation, pos: PositionIdentity): EngineEvaluation {
        val enforceUserPiece = true
        if (!pos.isUserTurn) {
            return eval.copy(bestMove = null, ponderMove = null)
        }

        val cachedEntry = synchronized(evalCacheLock) { precomputedEvalCache[pos.fen] }
            ?.takeIf { it.playStyle == pos.playStyle && it.budgetMs >= pos.moveTimeMs && !isRepeatedPlacement(pos.fen) }

        val sourceEval = if (eval.fen == pos.fen && !eval.bestMove.isNullOrBlank()) {
            eval
        } else {
            cachedEntry?.evaluation ?: eval
        }
        if (sourceEval.fen.isNotBlank() && sourceEval.fen != pos.fen) {
            return sourceEval.copy(bestMove = null, ponderMove = null, candidateLines = emptyList())
        }

        val aggressiveEval = applyAggressiveSelection(sourceEval, pos.fen, pos.playStyle)
        val bestMove = aggressiveEval.bestMove?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return aggressiveEval

        val (bestLegal, ponderLegal) = verifyMovesLegalInTrackedBoard(
            bestMoveUci = bestMove,
            ponderMoveUci = aggressiveEval.ponderMove,
            currentFen = pos.fen,
            userSide = pos.userSide,
            enforceUserPiece = enforceUserPiece
        )
        return when {
            !bestLegal -> aggressiveEval.copy(bestMove = null, ponderMove = null)
            !ponderLegal -> aggressiveEval.copy(ponderMove = null)
            else -> aggressiveEval
        }
    }

    private fun applyAggressiveSelection(
        eval: EngineEvaluation,
        currentFen: String,
        playStyle: PlayStyle = _sessionState.value.playStyle
    ): EngineEvaluation {
        val memoKey = SelectionMemoKey(
            fen = currentFen,
            playStyle = playStyle,
            depth = eval.depth,
            isSearching = eval.isSearching,
            bestMove = eval.bestMove,
            candidates = eval.candidateLines
        )
        synchronized(selectionMemoLock) {
            if (lastSelectionMemoKey == memoKey) {
                lastSelectionMemoValue?.let { return it }
            }
        }

        val currentIncumbent = synchronized(previewStabilizerLock) {
            if (stabilizedFen == currentFen && stabilizedStyle == playStyle) {
                stabilizedMove
            } else {
                null
            }
        }

        val rawCandidateEval = if (eval.candidateLines.isEmpty() ||
            (playStyle == PlayStyle.SOLID && eval.candidateLines.size == 1)
        ) {
            eval
        } else {
            val boardSnapshotCopy = synchronized(trackedBoardLock) {
                if (trackedBoardFen != currentFen) {
                    runCatching {
                        trackedBoard = Board().apply { loadFromFen(currentFen) }
                        trackedBoardFen = currentFen
                    }.onFailure { return eval }
                }
                Board().apply { loadFromFen(trackedBoard.fen) }
            }
            val selected = AggressiveMoveSelector.selectBestAttackingLine(
                board = boardSnapshotCopy,
                candidates = eval.candidateLines,
                playStyle = playStyle,
                authoritativeBestMove = eval.bestMove,
                incumbentMove = currentIncumbent,
                isSearching = eval.isSearching
            ) ?: return eval
            val selectedMove = selected.pvMoves.firstOrNull()?.trim()?.lowercase() ?: return eval
            val selectedPonder = selected.pvMoves.getOrNull(1)?.trim()?.lowercase()
            val sign = if (boardSnapshotCopy.sideToMove == Side.BLACK) -1 else 1
            val whiteCp = selected.cp?.let { it * sign }
            val whiteMate = selected.mate?.let { it * sign }

            eval.copy(
                depth = maxOf(eval.depth, selected.depth),
                centipawns = when {
                    whiteMate != null -> null
                    whiteCp != null -> whiteCp
                    else -> eval.centipawns
                },
                mateIn = when {
                    whiteMate != null -> whiteMate
                    whiteCp != null -> null
                    else -> eval.mateIn
                },
                bestMove = selectedMove,
                ponderMove = selectedPonder,
                pvLine = selected.pvMoves
            )
        }

        val stabilized = stabilizeInFlightMoveSwitch(rawCandidateEval, currentFen, playStyle)
        synchronized(selectionMemoLock) {
            lastSelectionMemoKey = memoKey
            lastSelectionMemoValue = stabilized
        }
        return stabilized
    }

    /**
     * Prevents mid-search arrow chatter across all UI surfaces: once an initial move is displayed
     * for [currentFen], a new mid-search challenger only replaces it after confirming across >= 2
     * completed depths and holding past [MID_SEARCH_SWITCH_COOLDOWN_MS] (unless the incumbent was
     * tactically refuted by >= [TACTICAL_REFUTATION_DROP_CP], a forced mate appeared, or final
     * `bestmove` completed the search).
     */
    private fun stabilizeInFlightMoveSwitch(
        candidate: EngineEvaluation,
        currentFen: String,
        playStyle: PlayStyle
    ): EngineEvaluation {
        val candidateMove = candidate.bestMove?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return candidate
        val nowElapsed = SystemClock.elapsedRealtime()

        synchronized(previewStabilizerLock) {
            val sameContext = stabilizedFen == currentFen && stabilizedStyle == playStyle
            val incumbent = if (sameContext) stabilizedMove else null

            if (!candidate.isSearching || incumbent == null || incumbent == candidateMove) {
                stabilizedFen = currentFen
                stabilizedStyle = playStyle
                stabilizedMove = candidateMove
                stabilizedPonder = candidate.ponderMove
                stabilizedPvLine = candidate.pvLine
                if (!sameContext || incumbent == null) {
                    stabilizedAtElapsedMs = nowElapsed
                } else if (!candidate.isSearching && incumbent != candidateMove) {
                    stabilizedAtElapsedMs = nowElapsed
                }
                challengerMove = null
                challengerDepthHits = 0
                lastChallengerDepth = candidate.depth
                return candidate
            }

            if (challengerMove == candidateMove) {
                if (candidate.depth > lastChallengerDepth) {
                    challengerDepthHits++
                    lastChallengerDepth = candidate.depth
                }
            } else {
                challengerMove = candidateMove
                challengerDepthHits = 1
                lastChallengerDepth = candidate.depth
            }

            val sideMate = candidate.mateIn?.let {
                if (candidate.sideToMove == PlayerSide.BLACK) -it else it
            }
            val foundForcedMate = sideMate != null && sideMate > 0
            val incumbentLine = candidate.candidateLines.firstOrNull {
                it.pvMoves.firstOrNull()?.trim()?.lowercase() == incumbent
            }
            val winnerLine = candidate.candidateLines.firstOrNull {
                it.pvMoves.firstOrNull()?.trim()?.lowercase() == candidateMove
            }
            val tacticallyRefuted = when {
                foundForcedMate -> true
                (incumbentLine?.mate ?: 0) < 0 -> true
                incumbentLine?.cp != null && winnerLine?.cp != null ->
                    (winnerLine.cp - incumbentLine.cp) >= TACTICAL_REFUTATION_DROP_CP
                else -> false
            }

            val elapsedSinceLock = nowElapsed - stabilizedAtElapsedMs
            val allowSwitch = (tacticallyRefuted && elapsedSinceLock >= MIN_REFUTATION_SWITCH_MS) ||
                (challengerDepthHits >= 2 && elapsedSinceLock >= MID_SEARCH_SWITCH_COOLDOWN_MS)

            if (allowSwitch) {
                stabilizedMove = candidateMove
                stabilizedPonder = candidate.ponderMove
                stabilizedPvLine = candidate.pvLine
                stabilizedAtElapsedMs = nowElapsed
                challengerMove = null
                challengerDepthHits = 0
                return candidate
            }

            val refreshedPonder = incumbentLine?.pvMoves?.getOrNull(1)?.trim()?.lowercase()
                ?: stabilizedPonder
            val refreshedPv = incumbentLine?.pvMoves?.takeIf { it.isNotEmpty() } ?: stabilizedPvLine
            return candidate.copy(
                bestMove = incumbent,
                ponderMove = refreshedPonder,
                pvLine = refreshedPv
            )
        }
    }

    private fun verifyMovesLegalInTrackedBoard(
        bestMoveUci: String,
        ponderMoveUci: String?,
        currentFen: String,
        userSide: PlayerSide,
        enforceUserPiece: Boolean
    ): Pair<Boolean, Boolean> {
        if (bestMoveUci.length < 4) return false to false
        val fromSquare = runCatching {
            Square.fromValue(bestMoveUci.substring(0, 2).uppercase())
        }.getOrNull() ?: return false to false
        val expectedUserSide = if (userSide == PlayerSide.WHITE) Side.WHITE else Side.BLACK

        return synchronized(trackedBoardLock) {
            if (trackedBoardFen != currentFen) {
                runCatching {
                    trackedBoard = Board().apply { loadFromFen(currentFen) }
                    trackedBoardFen = currentFen
                }.onFailure { return false to false }
            }
            val fromPiece = trackedBoard.getPiece(fromSquare)
            if (fromPiece == Piece.NONE) return@synchronized false to false
            if (enforceUserPiece && fromPiece.pieceSide != expectedUserSide) {
                return@synchronized false to false
            }

            val matchedBest = trackedBoard.legalMoves()
                .firstOrNull { it.toString().lowercase() == bestMoveUci }
                ?: return@synchronized false to false
            val ponder = ponderMoveUci?.trim()?.lowercase()?.takeIf { it.length >= 4 }
                ?: return@synchronized true to true
            trackedBoard.doMove(matchedBest)
            val ponderOk = trackedBoard.legalMoves().any { it.toString().lowercase() == ponder }
            trackedBoard.undoMove()
            true to ponderOk
        }
    }

    private fun dispatchTurnAwareAnalysis(state: SharedChessState) {
        ponderPrecomputeJob?.cancel()
        ponderPrecomputeJob = null

        val currentFen = state.snapshot.fen
        val repeatedBoard = isRepeatedPlacement(currentFen)
        PerfLog.d(
            PERF_TAG,
            "analysis userTurn=${state.isUserTurn} status=${state.syncStatus} rep=$repeatedBoard " +
                "style=${state.playStyle} fen=${currentFen.substringBefore(' ')}"
        )

        if (state.isUserTurn) {
            if (!repeatedBoard) {
                val cached = synchronized(evalCacheLock) { precomputedEvalCache[currentFen] }
                if (cached != null &&
                    cached.playStyle == state.playStyle &&
                    cached.budgetMs >= state.moveTimeMs &&
                    isUsableCachedEvaluation(cached.evaluation, currentFen)
                ) {
                    PerfLog.d(PERF_TAG, "analysis cachedHit budget=${cached.budgetMs}")
                    if (engineController.evaluation.value.fen != currentFen) {
                        engineController.stopSearch()
                    }
                    return
                }
            }

            val rawEval = engineController.evaluation.value
            val fullBudgetMatch = engineController.lastCompletedBudgetMs >= state.moveTimeMs

            if (!repeatedBoard && fullBudgetMatch) {
                val selected = sanitizeAndSelectEvaluation(
                    rawEval,
                    PositionIdentity(
                        fen = currentFen,
                        orientation = state.orientation,
                        userSide = state.userSide,
                        syncStatus = state.syncStatus,
                        isUserTurn = state.isUserTurn,
                        playStyle = state.playStyle,
                        moveTimeMs = state.moveTimeMs
                    )
                )
                if (selected.fen == currentFen && !selected.bestMove.isNullOrBlank()) {
                    PerfLog.d(PERF_TAG, "analysis selectedHit searching=${rawEval.isSearching}")
                    return
                }
            }

            val finishedWithoutMove = rawEval.fen == currentFen &&
                !rawEval.isSearching &&
                rawEval.bestMove.isNullOrBlank()
            val rejectedSameFen = rawEval.fen == currentFen &&
                !rawEval.isSearching &&
                !rawEval.bestMove.isNullOrBlank()
            val staleFen = rawEval.fen.isNotBlank() && rawEval.fen != currentFen
            val underBudgetEval = rawEval.fen == currentFen && !fullBudgetMatch
            val rejectionKey = if (rejectedSameFen) {
                "$currentFen|${rawEval.bestMove}|${rawEval.depth}|${rawEval.pvLine.joinToString(",")}"
            } else {
                null
            }
            val force = when {
                repeatedBoard -> true
                underBudgetEval -> true
                finishedWithoutMove -> true
                staleFen -> true
                rejectionKey != null && rejectionKey != lastRejectedAnalysisKey -> {
                    lastRejectedAnalysisKey = rejectionKey
                    synchronized(evalCacheLock) { precomputedEvalCache.remove(currentFen) }
                    PerfLog.d(
                        PERF_TAG,
                        "analysis rejected best=${rawEval.bestMove} fen=${currentFen.substringBefore(' ')}"
                    )
                    true
                }
                else -> false
            }
            PerfLog.d(PERF_TAG, "analysis search force=$force")
            engineController.analyzePosition(
                fen = currentFen,
                moveTimeMs = state.moveTimeMs,
                playStyle = state.playStyle,
                hasLegalPromotion = hasAnyLegalPromotion(currentFen),
                isSpeculative = false,
                isOpponentProbe = false,
                force = force
            )
        } else if (state.syncStatus == SyncStatus.SYNCED) {
            lastRejectedAnalysisKey = null
            scheduleOpponentTurnPrecompute(state)
        } else {
            lastRejectedAnalysisKey = null
            engineController.stopSearch()
        }
    }

    private fun isUsableCachedEvaluation(cached: EngineEvaluation?, fen: String): Boolean {
        val move = cached?.bestMove?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        return LegalPositionValidator.applyUciMove(fen, move) is LegalPositionValidator.ValidationResult.Valid
    }

    /**
     * Uses opponent thinking time to pre-compute the user's next response with the user's full
     * [PlayStyle] (`MultiPV` + `Contempt`) and `moveTimeMs` budget without mutating live history.
     */
    private fun scheduleOpponentTurnPrecompute(state: SharedChessState) {
        val opponentFen = state.snapshot.fen
        val moveTimeMs = state.moveTimeMs
        val playStyle = state.playStyle
        val userMoveUci = state.lastMoveUci?.trim()?.lowercase()
        val priorEval = lastUserTurnEval
        val knownPonder = priorEval?.ponderMove?.takeIf {
            userMoveUci != null && priorEval.bestMove?.trim()?.lowercase() == userMoveUci
        }

        ponderPrecomputeJob = holderScope.launch {
            val directPredicted = knownPonder?.let { uci ->
                LegalPositionValidator.applyUciMove(opponentFen, uci)
                    as? LegalPositionValidator.ValidationResult.Valid
            }
            if (directPredicted != null) {
                val nextFen = directPredicted.normalizedFen
                val alreadyCached = synchronized(evalCacheLock) {
                    val existing = precomputedEvalCache[nextFen]
                    existing != null && existing.playStyle == playStyle && existing.budgetMs >= moveTimeMs
                }
                if (!alreadyCached) {
                    engineController.analyzePosition(
                        fen = nextFen,
                        moveTimeMs = moveTimeMs,
                        playStyle = playStyle,
                        hasLegalPromotion = hasAnyLegalPromotion(nextFen),
                        isSpeculative = true,
                        isOpponentProbe = false,
                        force = false
                    )
                }
                return@launch
            }

            val probeMs = (moveTimeMs / 6).coerceIn(MIN_OPPONENT_PROBE_MOVETIME_MS, MAX_OPPONENT_PROBE_MOVETIME_MS)
            engineController.analyzePosition(
                fen = opponentFen,
                moveTimeMs = probeMs,
                playStyle = PlayStyle.SOLID,
                hasLegalPromotion = false,
                isSpeculative = true,
                isOpponentProbe = true,
                force = false
            )
            val oppEval = withTimeoutOrNull(probeMs + OPPONENT_PROBE_GRACE_MS) {
                engineController.evaluation.first {
                    it.fen == opponentFen &&
                        !it.bestMove.isNullOrBlank() &&
                        (!it.isSearching || it.depth >= OPPONENT_PROBE_MIN_DEPTH)
                }
            } ?: return@launch
            val predictedReply = oppEval.bestMove ?: return@launch

            val nextUserPos = LegalPositionValidator.applyUciMove(opponentFen, predictedReply)
                as? LegalPositionValidator.ValidationResult.Valid ?: return@launch

            if (_sessionState.value.snapshot.fen == opponentFen) {
                val nextFen = nextUserPos.normalizedFen
                engineController.analyzePosition(
                    fen = nextFen,
                    moveTimeMs = moveTimeMs,
                    playStyle = playStyle,
                    hasLegalPromotion = hasAnyLegalPromotion(nextFen),
                    isSpeculative = true,
                    isOpponentProbe = false,
                    force = false
                )
            }
        }
    }

    private const val MAX_CACHED_EVALUATIONS = 16
    private const val PERF_TAG = "ChesstifyPerf"
    private const val MIN_OPPONENT_PROBE_MOVETIME_MS = 180
    private const val MAX_OPPONENT_PROBE_MOVETIME_MS = 380
    private const val OPPONENT_PROBE_MIN_DEPTH = 13
    private const val OPPONENT_PROBE_GRACE_MS = 500L
    private const val MID_SEARCH_SWITCH_COOLDOWN_MS = 650L
    private const val MIN_REFUTATION_SWITCH_MS = 220L
    private const val TACTICAL_REFUTATION_DROP_CP = 55
    private val WHITE_SEVENTH_RANK_MASK: Long =
        Square.A7.bitboard or Square.B7.bitboard or Square.C7.bitboard or Square.D7.bitboard or
            Square.E7.bitboard or Square.F7.bitboard or Square.G7.bitboard or Square.H7.bitboard
    private val BLACK_SECOND_RANK_MASK: Long =
        Square.A2.bitboard or Square.B2.bitboard or Square.C2.bitboard or Square.D2.bitboard or
            Square.E2.bitboard or Square.F2.bitboard or Square.G2.bitboard or Square.H2.bitboard
}
