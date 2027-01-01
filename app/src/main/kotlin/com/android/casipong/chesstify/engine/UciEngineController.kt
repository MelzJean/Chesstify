package com.android.casipong.chesstify.engine

import android.os.SystemClock
import android.util.Log
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.model.EngineEvaluation
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.core.model.PlayerSide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private sealed interface UciCommand {
    data class Analyze(
        val fen: String,
        val sideToMove: PlayerSide,
        val moveTimeMs: Int,
        val requestedBudgetMs: Int,
        val positionCommand: String,
        val desiredMultiPv: Int,
        val desiredContempt: Int,
        val legalMoveCount: Int,
        val hasLegalPromotion: Boolean,
        val isNewGame: Boolean,
        val isSpeculative: Boolean
    ) : UciCommand

    data object Stop : UciCommand
    data object Shutdown : UciCommand
}

/**
 * Sequential channel-backed UCI lifecycle and evaluation manager for embedded Stockfish 19.
 *
 * Emits intermediate evaluations strictly on **completed MultiPV depth iterations** after two
 * consecutive depths agree on the top root move (or a short warmup deadline expires), eliminating
 * shallow odd/even horizon jitter and mid-iteration MultiPV arrow flicker.
 */
class UciEngineController {

    private val readerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ChesstifyUciCommand").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val commandScope = CoroutineScope(SupervisorJob() + commandDispatcher)
    private val commandChannel = Channel<UciCommand>(Channel.UNLIMITED)

    private val lifecycleLock = Any()
    private val fenDispatchLock = Any()
    private val positionHistory = UciPositionHistory()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _evaluation = MutableStateFlow(EngineEvaluation())
    val evaluation: StateFlow<EngineEvaluation> = _evaluation.asStateFlow()

    private val _engineError = MutableStateFlow<String?>(null)
    val engineError: StateFlow<String?> = _engineError.asStateFlow()

    @Volatile
    private var started = false

    @Volatile
    private var suppressSearchOutput = false

    private val pendingStaleBestmoves = AtomicInteger(0)

    @Volatile
    private var staleBestmoveWaiter: CompletableDeferred<Unit>? = null

    @Volatile
    private var stopTransitionGeneration = 0L

    @Volatile
    private var engineSearching = false

    @Volatile
    private var earlyStopRequestedForSearch = false

    @Volatile
    private var activeFen: String = ""

    @Volatile
    private var activeSide: PlayerSide = PlayerSide.WHITE

    @Volatile
    private var activeMultiPv: Int = 1

    @Volatile
    private var activeLegalMoveCount: Int = 20

    @Volatile
    private var activeFirstArrowMinDepth: Int = MIN_PREVIEW_ARROW_DEPTH

    @Volatile
    private var activeFirstArrowMaxWaitMs: Long = 350L

    @Volatile
    private var activeHasPromotion: Boolean = false

    @Volatile
    private var activeBudgetMs: Int = DEFAULT_MOVETIME_MS

    @Volatile
    private var activeIsSpeculative: Boolean = false

    val lastCompletedBudgetMs: Int
        get() = activeBudgetMs

    val lastCompletedWasSpeculative: Boolean
        get() = activeIsSpeculative

    private var configuredMultiPv: Int = -1
    private var configuredContempt: Int = Int.MIN_VALUE

    @Volatile
    private var workingEvaluation: EngineEvaluation = EngineEvaluation()

    @Volatile
    private var hasPublishedFirstArrow = false

    @Volatile
    private var previousCompletedIterBest: String? = null

    @Volatile
    private var lastPublishedElapsedMs = 0L

    @Volatile
    private var lastGoElapsedMs = 0L

    @Volatile
    private var lastAnalyzedKey: String? = null

    @Volatile
    private var uciOkDeferred: CompletableDeferred<Unit>? = null

    @Volatile
    private var readyOkDeferred: CompletableDeferred<Unit>? = null

    private val nativeInitDeferred = CompletableDeferred<Boolean>()
    private var readerJob: Job? = null
    private var commandConsumerJob: Job? = null

    fun start() {
        synchronized(lifecycleLock) {
            if (started) return
            started = true
        }

        commandConsumerJob = commandScope.launch {
            runCommandLoop()
        }

        readerJob = readerScope.launch {
            val initialized = try {
                StockfishNativeBridge.nativeInit()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load/init Stockfish native library", t)
                _engineError.value = t.message ?: "Native Stockfish load error"
                nativeInitDeferred.complete(false)
                return@launch
            }

            if (!initialized) {
                _engineError.value = "Stockfish native initialization failed."
                nativeInitDeferred.complete(false)
                return@launch
            }

            nativeInitDeferred.complete(true)
            readStdoutLoop()
        }
    }

    private suspend fun runCommandLoop() {
        try {
            val nativeReady = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { nativeInitDeferred.await() } ?: false
            if (!nativeReady || !performHandshake()) {
                return
            }

            for (initialCmd in commandChannel) {
                when (val cmd = coalesceAnalyzeIfQueued(initialCmd)) {
                    is UciCommand.Analyze -> executeAnalyze(cmd)
                    is UciCommand.Stop -> executeStop()
                    is UciCommand.Shutdown -> {
                        executeShutdownCommand()
                        break
                    }
                }
            }
        } finally {
            runCatching { commandDispatcher.close() }
        }
    }

    private fun coalesceAnalyzeIfQueued(initial: UciCommand): UciCommand {
        if (initial !is UciCommand.Analyze) return initial
        var latestAnalyze = initial
        var sawNewGame = initial.isNewGame
        while (true) {
            val next = commandChannel.tryReceive().getOrNull() ?: break
            when (next) {
                is UciCommand.Analyze -> {
                    sawNewGame = sawNewGame || next.isNewGame
                    latestAnalyze = if (sawNewGame && !next.isNewGame) {
                        next.copy(isNewGame = true)
                    } else {
                        next
                    }
                }
                is UciCommand.Stop -> return UciCommand.Stop
                is UciCommand.Shutdown -> return UciCommand.Shutdown
            }
        }
        return latestAnalyze
    }

    private suspend fun performHandshake(): Boolean {
        return try {
            val uciDeferred = CompletableDeferred<Unit>().also { uciOkDeferred = it }
            if (!StockfishNativeBridge.nativeSendCommand("uci")) {
                _engineError.value = "Failed to send uci command."
                return false
            }
            if (withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { uciDeferred.await() } == null) {
                _engineError.value = "Stockfish did not respond to uci handshake."
                return false
            }

            val cores = Runtime.getRuntime().availableProcessors()
            val threadCount = (cores / 2).coerceIn(MIN_THREADS, MAX_THREADS)
            val hashMb = if (cores >= 6) HIGH_CORE_HASH_MB else DEFAULT_HASH_MB

            StockfishNativeBridge.nativeSendCommand("setoption name Threads value $threadCount")
            StockfishNativeBridge.nativeSendCommand("setoption name Hash value $hashMb")
            StockfishNativeBridge.nativeSendCommand("setoption name Move Overhead value 0")
            StockfishNativeBridge.nativeSendCommand("setoption name UCI_LimitStrength value false")
            StockfishNativeBridge.nativeSendCommand("setoption name Skill Level value $MAX_SKILL_LEVEL")
            StockfishNativeBridge.nativeSendCommand("setoption name MultiPV value 1")
            StockfishNativeBridge.nativeSendCommand("setoption name Contempt value 0")
            configuredMultiPv = 1
            configuredContempt = 0

            val readyDeferred = CompletableDeferred<Unit>().also { readyOkDeferred = it }
            StockfishNativeBridge.nativeSendCommand("isready")
            if (withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { readyDeferred.await() } != null) {
                PerfLog.d(PERF_TAG, "uciReady threads=$threadCount hashMb=$hashMb cores=$cores")
                _engineError.value = null
                _isReady.value = true
                true
            } else {
                _engineError.value = "Stockfish did not respond to isready."
                false
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Stockfish handshake failed", t)
            _engineError.value = t.message ?: "Stockfish handshake error"
            false
        }
    }

    private suspend fun executeAnalyze(cmd: UciCommand.Analyze) {
        if (!_isReady.value) {
            clearLastAnalyzedIfFenMatches(cmd.fen)
            return
        }
        try {
            if (engineSearching) {
                requestStopAndFlush()
                engineSearching = false
            }
            val drainStart = SystemClock.elapsedRealtime()
            awaitStaleBestmoveDrain()
            val drainMs = SystemClock.elapsedRealtime() - drainStart
            if (pendingStaleBestmoves.get() == 0) {
                suppressSearchOutput = false
            }

            if (cmd.isNewGame) {
                StockfishNativeBridge.nativeSendCommand("ucinewgame")
            }
            if (cmd.desiredMultiPv != configuredMultiPv) {
                StockfishNativeBridge.nativeSendCommand("setoption name MultiPV value ${cmd.desiredMultiPv}")
                configuredMultiPv = cmd.desiredMultiPv
            }
            if (cmd.desiredContempt != configuredContempt) {
                StockfishNativeBridge.nativeSendCommand("setoption name Contempt value ${cmd.desiredContempt}")
                configuredContempt = cmd.desiredContempt
            }

            activeFen = cmd.fen
            activeSide = cmd.sideToMove
            activeMultiPv = cmd.desiredMultiPv
            activeLegalMoveCount = cmd.legalMoveCount
            activeHasPromotion = cmd.hasLegalPromotion
            activeBudgetMs = cmd.requestedBudgetMs
            activeIsSpeculative = cmd.isSpeculative
            activeFirstArrowMinDepth = firstArrowMinDepthForBudget(cmd.moveTimeMs, cmd.legalMoveCount)
            val maxWaitCap = if (cmd.legalMoveCount <= 6) {
                FORCED_CHECK_FIRST_ARROW_WAIT_MS
            } else {
                MAX_FIRST_ARROW_WAIT_MS
            }
            activeFirstArrowMaxWaitMs = ((cmd.moveTimeMs * 22L) / 100L).coerceIn(90L, maxWaitCap)
            earlyStopRequestedForSearch = false
            hasPublishedFirstArrow = false
            previousCompletedIterBest = null
            lastPublishedElapsedMs = SystemClock.elapsedRealtime()

            val initialEval = EngineEvaluation(
                fen = cmd.fen,
                sideToMove = cmd.sideToMove,
                isSearching = true
            )
            workingEvaluation = initialEval
            _evaluation.value = initialEval

            val sentPos = StockfishNativeBridge.nativeSendCommand(cmd.positionCommand)
            val sentGo = StockfishNativeBridge.nativeSendCommand("go movetime ${cmd.moveTimeMs}")
            engineSearching = sentPos && sentGo
            lastGoElapsedMs = SystemClock.elapsedRealtime()
            PerfLog.d(
                PERF_TAG,
                "go fen=${cmd.fen.substringBefore(' ')} drainMs=$drainMs mpv=${cmd.desiredMultiPv} " +
                    "contempt=${cmd.desiredContempt} mt=${cmd.moveTimeMs} legal=${cmd.legalMoveCount}"
            )
            if (!engineSearching) {
                clearLastAnalyzedIfFenMatches(cmd.fen)
                _evaluation.update { it.copy(isSearching = false) }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Stockfish analyze failed cleanly", t)
            engineSearching = false
            clearLastAnalyzedIfFenMatches(cmd.fen)
            _evaluation.update { it.copy(isSearching = false) }
        }
    }

    private fun requestStopAndFlush() {
        suppressSearchOutput = true
        staleBestmoveWaiter = CompletableDeferred()
        pendingStaleBestmoves.incrementAndGet()
        val generation = ++stopTransitionGeneration
        StockfishNativeBridge.nativeSendCommand("stop")
        readerScope.launch {
            delay(STOP_TRANSITION_FALLBACK_MS)
            if (stopTransitionGeneration == generation && pendingStaleBestmoves.get() > 0) {
                pendingStaleBestmoves.set(0)
                suppressSearchOutput = false
                staleBestmoveWaiter?.complete(Unit)
            }
        }
    }

    private suspend fun awaitStaleBestmoveDrain() {
        if (pendingStaleBestmoves.get() <= 0) return
        val waiter = staleBestmoveWaiter
        withTimeoutOrNull(STOP_BESTMOVE_TIMEOUT_MS) { waiter?.await() }
    }

    private fun executeStop() {
        if (!_isReady.value) return
        runCatching {
            if (engineSearching) {
                requestStopAndFlush()
                engineSearching = false
            }
            _evaluation.update { it.copy(isSearching = false) }
        }.onFailure { err ->
            Log.w(TAG, "Failed to stop Stockfish search cleanly", err)
        }
    }

    private fun executeShutdownCommand() {
        val wasReady = _isReady.value
        _isReady.value = false
        engineSearching = false
        if (wasReady) {
            runCatching { StockfishNativeBridge.nativeSendCommand("quit") }
        }
    }

    private fun readStdoutLoop() {
        while (true) {
            val line = try {
                StockfishNativeBridge.nativeReadLine()
            } catch (t: Throwable) {
                Log.w(TAG, "Stockfish stdout read failed", t)
                null
            } ?: break
            if (line.isNotBlank()) {
                handleEngineLine(line.trim())
            }
        }
        _isReady.value = false
        engineSearching = false
        pendingStaleBestmoves.set(0)
        suppressSearchOutput = false
        staleBestmoveWaiter?.complete(Unit)
    }

    fun recordCanonicalPosition(fen: String) {
        positionHistory.update(fen)
    }

    fun resetPositionHistory() {
        positionHistory.reset()
        synchronized(fenDispatchLock) {
            lastAnalyzedKey = null
        }
    }

    fun analyzePosition(
        fen: String,
        moveTimeMs: Int = DEFAULT_MOVETIME_MS,
        playStyle: PlayStyle = PlayStyle.DEFAULT,
        hasLegalPromotion: Boolean = false,
        isSpeculative: Boolean = false,
        isOpponentProbe: Boolean = false,
        force: Boolean = false
    ): Boolean {
        val validation = LegalPositionValidator.validate(fen)
        if (validation is LegalPositionValidator.ValidationResult.Invalid) {
            return false
        }
        val valid = validation as LegalPositionValidator.ValidationResult.Valid

        if (!started) start()

        val history = if (isSpeculative) {
            positionHistory.preview(valid.normalizedFen)
        } else {
            positionHistory.update(valid.normalizedFen)
        }

        val effectivePromotion = hasLegalPromotion || valid.hasLegalPromotion
        val isSingleForcedMove = valid.legalMoveCount == 1
        val desiredMultiPv = if (isSingleForcedMove) {
            SOLID_MULTIPV
        } else {
            resolveMultiPv(playStyle, effectivePromotion, isOpponentProbe)
        }
        val desiredContempt = resolveContempt(playStyle, isOpponentProbe)

        val requestedBudget = moveTimeMs.coerceIn(MIN_MOVETIME_MS, MAX_MOVETIME_MS)
        val searchTimeMs = when {
            isSingleForcedMove -> minOf(requestedBudget, FORCED_SINGLE_MOVE_MS)
            history.isRepetition && !isSpeculative ->
                (requestedBudget * REPETITION_SEARCH_FACTOR).toInt().coerceIn(MIN_MOVETIME_MS, MAX_MOVETIME_MS)
            else -> requestedBudget
        }

        val dispatchKey = "${valid.normalizedFen}|$desiredMultiPv|$desiredContempt|$requestedBudget|$isSpeculative"
        synchronized(fenDispatchLock) {
            if (!force && dispatchKey == lastAnalyzedKey) {
                return true
            }
            lastAnalyzedKey = dispatchKey
        }

        val queued = commandChannel.trySend(
            UciCommand.Analyze(
                fen = valid.normalizedFen,
                sideToMove = valid.snapshot.sideToMove,
                moveTimeMs = searchTimeMs,
                requestedBudgetMs = requestedBudget,
                positionCommand = history.command,
                desiredMultiPv = desiredMultiPv,
                desiredContempt = desiredContempt,
                legalMoveCount = valid.legalMoveCount,
                hasLegalPromotion = effectivePromotion,
                isNewGame = history.isNewGame && !isSpeculative,
                isSpeculative = isSpeculative
            )
        ).isSuccess
        if (!queued) {
            clearLastAnalyzedIfFenMatches(valid.normalizedFen)
        }
        return queued
    }

    private fun clearLastAnalyzedIfFenMatches(fen: String) {
        synchronized(fenDispatchLock) {
            if (lastAnalyzedKey?.startsWith("$fen|") == true) {
                lastAnalyzedKey = null
            }
        }
    }

    fun stopSearch() {
        synchronized(fenDispatchLock) {
            lastAnalyzedKey = null
        }
        commandChannel.trySend(UciCommand.Stop)
    }

    fun shutdown() {
        synchronized(fenDispatchLock) {
            lastAnalyzedKey = null
        }
        positionHistory.reset()
        commandChannel.trySend(UciCommand.Shutdown)
        commandChannel.close()
        readerJob?.cancel()
        readerScope.cancel()
        commandConsumerJob?.cancel()
        commandScope.cancel()
    }

    private fun handleEngineLine(line: String) {
        when {
            line == "uciok" -> uciOkDeferred?.complete(Unit)
            line == "readyok" -> readyOkDeferred?.complete(Unit)
            line.startsWith("bestmove ") && pendingStaleBestmoves.get() > 0 -> {
                if (pendingStaleBestmoves.decrementAndGet() == 0) {
                    suppressSearchOutput = false
                    staleBestmoveWaiter?.complete(Unit)
                }
            }
            suppressSearchOutput -> return
            line.startsWith("info ") -> {
                val parsed = UciOutputParser.applyInfoLine(
                    line = line,
                    current = workingEvaluation,
                    activeFen = activeFen,
                    activeSide = activeSide,
                    activeMultiPvLimit = activeMultiPv,
                    legalMoveCount = activeLegalMoveCount
                )
                val updated = parsed.evaluation
                workingEvaluation = updated

                // Only evaluate publishing at the end of a complete MultiPV depth batch so
                // consumers never see half-updated MultiPV lists or aspiration bound oscillations.
                if (!parsed.isIterationComplete) return

                val nowElapsed = SystemClock.elapsedRealtime()
                val elapsedSinceGo = nowElapsed - lastGoElapsedMs
                val currentBest = updated.bestMove?.trim()?.lowercase()
                val hasValidBest = !currentBest.isNullOrEmpty()
                val twoDepthConfirmed = hasValidBest && currentBest == previousCompletedIterBest
                if (hasValidBest) {
                    previousCompletedIterBest = currentBest
                }

                val sideMate = updated.mateIn?.let { if (activeSide == PlayerSide.BLACK) -it else it }
                val foundImmediateMateInOne = hasValidBest &&
                    updated.depth >= FORCED_MATE_STOP_MIN_DEPTH &&
                    sideMate == 1 &&
                    (!activeHasPromotion || updated.candidateLines.size >= minOf(PROMOTION_MULTIPV, activeLegalMoveCount))

                val readyForFirstArrow = !hasPublishedFirstArrow &&
                    hasValidBest &&
                    (activeLegalMoveCount <= 1 ||
                        foundImmediateMateInOne ||
                        (updated.depth >= activeFirstArrowMinDepth && twoDepthConfirmed) ||
                        (updated.depth >= MIN_PREVIEW_ARROW_DEPTH && elapsedSinceGo >= activeFirstArrowMaxWaitMs))

                val shouldPublishProgress = hasPublishedFirstArrow &&
                    hasValidBest &&
                    (foundImmediateMateInOne || (nowElapsed - lastPublishedElapsedMs) >= INFO_PUBLISH_THROTTLE_MS)

                if (readyForFirstArrow || shouldPublishProgress) {
                    if (readyForFirstArrow) {
                        PerfLog.d(
                            PERF_TAG,
                            "firstArrow depth=${updated.depth} best=${updated.bestMove} " +
                                "confirmed=$twoDepthConfirmed ms=$elapsedSinceGo"
                        )
                    }
                    hasPublishedFirstArrow = true
                    lastPublishedElapsedMs = nowElapsed
                    _evaluation.value = updated
                }

                if (engineSearching &&
                    !earlyStopRequestedForSearch &&
                    updated.fen == activeFen &&
                    foundImmediateMateInOne
                ) {
                    earlyStopRequestedForSearch = true
                    StockfishNativeBridge.nativeSendCommand("stop")
                }
            }
            line.startsWith("bestmove ") -> {
                engineSearching = false
                earlyStopRequestedForSearch = false
                val completed = UciOutputParser.applyBestMoveLine(line, workingEvaluation, activeFen)
                workingEvaluation = completed
                _evaluation.value = completed
                PerfLog.d(
                    PERF_TAG,
                    "bestmove fen=${activeFen.substringBefore(' ')} depth=${completed.depth} " +
                        "best=${completed.bestMove} nps=${completed.nps} " +
                        "ms=${SystemClock.elapsedRealtime() - lastGoElapsedMs}"
                )
            }
        }
    }

    private fun resolveMultiPv(
        playStyle: PlayStyle,
        hasLegalPromotion: Boolean,
        isOpponentProbe: Boolean
    ): Int {
        if (isOpponentProbe) return SOLID_MULTIPV
        if (hasLegalPromotion) return PROMOTION_MULTIPV
        return when (playStyle) {
            PlayStyle.SOLID -> SOLID_MULTIPV
            PlayStyle.BALANCED -> BALANCED_MULTIPV
            PlayStyle.ATTACKER -> ATTACKER_MULTIPV
        }
    }

    private fun resolveContempt(playStyle: PlayStyle, isOpponentProbe: Boolean): Int {
        if (isOpponentProbe) return SOLID_CONTEMPT
        return when (playStyle) {
            PlayStyle.SOLID -> SOLID_CONTEMPT
            PlayStyle.BALANCED -> BALANCED_CONTEMPT
            PlayStyle.ATTACKER -> ATTACKER_CONTEMPT
        }
    }

    private fun firstArrowMinDepthForBudget(budgetMs: Int, legalMoveCount: Int): Int = when {
        legalMoveCount <= 6 -> MIN_PREVIEW_ARROW_DEPTH
        budgetMs >= 2_500 -> DEEP_PREVIEW_ARROW_DEPTH
        budgetMs >= 900 -> MEDIUM_PREVIEW_ARROW_DEPTH
        else -> MIN_PREVIEW_ARROW_DEPTH
    }

    companion object {
        private const val TAG = "UciEngineController"
        private const val PERF_TAG = "ChesstifyPerf"
        private const val MIN_THREADS = 2
        private const val MAX_THREADS = 4
        private const val DEFAULT_HASH_MB = 64
        private const val HIGH_CORE_HASH_MB = 64
        private const val MAX_SKILL_LEVEL = 20

        private const val SOLID_MULTIPV = 1
        private const val BALANCED_MULTIPV = 3
        private const val ATTACKER_MULTIPV = 4
        private const val PROMOTION_MULTIPV = 4

        private const val SOLID_CONTEMPT = 0
        private const val BALANCED_CONTEMPT = 18
        private const val ATTACKER_CONTEMPT = 65

        private const val MIN_PREVIEW_ARROW_DEPTH = 6
        private const val MEDIUM_PREVIEW_ARROW_DEPTH = 8
        private const val DEEP_PREVIEW_ARROW_DEPTH = 10
        private const val MAX_FIRST_ARROW_WAIT_MS = 175L
        private const val FORCED_CHECK_FIRST_ARROW_WAIT_MS = 115L
        private const val FORCED_SINGLE_MOVE_MS = 180
        private const val FORCED_MATE_STOP_MIN_DEPTH = 12
        private const val INFO_PUBLISH_THROTTLE_MS = 180L
        private const val HANDSHAKE_TIMEOUT_MS = 5_000L
        private const val STOP_TRANSITION_FALLBACK_MS = 400L
        private const val STOP_BESTMOVE_TIMEOUT_MS = 200L
        private const val MIN_MOVETIME_MS = 80
        private const val MAX_MOVETIME_MS = 12_000
        private const val DEFAULT_MOVETIME_MS = 1000
        private const val REPETITION_SEARCH_FACTOR = 2.0f
    }
}
