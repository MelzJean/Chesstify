package com.android.casipong.chesstify.vision.sync

import android.os.SystemClock
import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.model.BoardSnapshot
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.core.model.SyncStatus
import com.android.casipong.chesstify.engine.EngineSessionHolder
import com.android.casipong.chesstify.vision.recognition.PieceClassifier
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side

enum class FastOccupancyOutcome {
    MATCHED_OR_STATIC,
    PENDING_MISMATCH,
    NEEDS_YOLO_FALLBACK
}

data class FastSyncResult(
    val outcome: FastOccupancyOutcome,
    val canonicalSnapshot: BoardSnapshot?,
    val didAdvanceBoard: Boolean = false
)

/**
 * Temporal stability debouncer, fast 64-square occupancy matcher, same-origin slide-amendment
 * handler, and `chesslib` game-state synchronizer.
 */
class LiveGameSyncManager(
    private val pieceClassifier: PieceClassifier? = null
) {

    private var trackedBoard: Board = Board()
    private var hasSyncedBoard: Boolean = false
    private var latestSnapshot: BoardSnapshot? = null
    private var activeAppPackage: String? = null
    private var confirmedLiveMoves: Int = 0

    val isSynced: Boolean
        get() = hasSyncedBoard

    val currentTrackedColorSignature: String
        @Synchronized get() = SyncSignatureUtils.buildBoardColorSignature(trackedBoard)

    val hasLegalPromotionNow: Boolean
        @Synchronized get() = hasSyncedBoard && SpecialMoveFastMatcher.hasLegalPawnPromotion(trackedBoard)

    private var candidateSignature: String? = null
    private var candidateFirstSeenMs: Long = 0L
    private var consecutiveMatches: Int = 0
    private var unmatchedStableFrames: Int = 0
    private var lockedHighlightMask: String = ""
    private var opponentTurnSinceElapsedMs: Long = 0L
    private var fastPathFirstMismatchElapsedMs: Long = 0L
    private var lastMismatchScore: Int = 64
    private var lastMismatchHighlightsShifted: Boolean = false
    private var pendingSlideSig: String? = null
    private var pendingSlideFirstSeenMs: Long = 0L
    private var failedSyncKey: String? = null
    private var failedSyncAtMs: Long = 0L
    private var lastMismatchLogElapsedMs: Long = 0L

    private var parentFenBeforeLastLiveMove: String? = null
    private var lastLiveMoveUci: String? = null
    private var lastLiveMoveAppliedElapsedMs: Long = 0L

    @Synchronized
    fun onForegroundPackageChanged(packageName: String?) {
        val normalized = packageName?.takeIf { it.isNotBlank() } ?: return
        activeAppPackage = normalized
        pieceClassifier?.onForegroundPackageChanged(normalized)
    }

    @Synchronized
    fun hasPendingFastMismatch(): Boolean = fastPathFirstMismatchElapsedMs > 0L

    @Synchronized
    fun isFastPathFallbackDue(elapsedRealtimeMs: Long): Boolean {
        if (fastPathFirstMismatchElapsedMs <= 0L) return false
        val thresholdMs = fallbackThresholdForScore(lastMismatchScore)
        return (elapsedRealtimeMs - fastPathFirstMismatchElapsedMs) > thresholdMs
    }

    private fun fallbackThresholdForScore(mismatchScore: Int): Long = when {
        hasSyncedBoard && (mismatchScore == 63 || (mismatchScore == 62 && !lastMismatchHighlightsShifted)) ->
            QUIET_MISMATCH_FALLBACK_MS
        hasSyncedBoard && mismatchScore < 60 && SpecialMoveFastMatcher.hasLegalPawnPromotion(trackedBoard) ->
            PROMOTION_PICKER_MODAL_WAIT_MS
        else -> FAST_PATH_MISMATCH_YOLO_FALLBACK_MS
    }

    @Synchronized
    fun onDetectedOccupancy(
        detectedColorSig: String,
        bottomOrientation: PlayerSide,
        highlightMask: String,
        timestampMs: Long,
        elapsedRealtimeMs: Long,
        detectedMatrix: List<List<ChessPiece?>> = emptyList(),
        changedSquaresMask: Long = 0L
    ): FastSyncResult {
        if (!hasSyncedBoard) {
            return FastSyncResult(FastOccupancyOutcome.NEEDS_YOLO_FALLBACK, null)
        }
        candidateSignature = detectedColorSig
        candidateFirstSeenMs = timestampMs
        consecutiveMatches = SYNCED_MOVE_STABILITY_FRAMES

        val trackedColorSignature = SyncSignatureUtils.buildBoardColorSignature(trackedBoard)
        val isUserTurnNow = updateTurnClock(elapsedRealtimeMs)
        val highlightsShifted = SyncSignatureUtils.hasNewHighlight(lockedHighlightMask, highlightMask)

        if (detectedColorSig == trackedColorSignature) {
            if (highlightsShifted && elapsedRealtimeMs - lastMismatchLogElapsedMs >= 400L) {
                lastMismatchLogElapsedMs = elapsedRealtimeMs
                PerfLog.d(
                    PERF_TAG,
                    "sigEqual hlNew=true userTurn=$isUserTurnNow " +
                        "oppFor=${if (opponentTurnSinceElapsedMs > 0L) elapsedRealtimeMs - opponentTurnSinceElapsedMs else 0L}"
                )
            }
            if (lockedHighlightMask.isEmpty() && highlightMask.length == 64) {
                lockedHighlightMask = highlightMask
            }
            fastPathFirstMismatchElapsedMs = 0L
            lastMismatchScore = 64
            lastMismatchHighlightsShifted = false
            unmatchedStableFrames = 0
            reconcileSessionHolderIfDrifted(bottomOrientation)
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = false
            )
        }

        if (detectedColorSig == STARTING_COLOR_SIG) {
            syncStartingPosition(bottomOrientation, highlightMask, elapsedRealtimeMs)
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = true
            )
        }

        val detectedPieces = SyncSignatureUtils.countPieces(detectedColorSig)
        val trackedPieces = SyncSignatureUtils.countPieces(trackedColorSignature)
        if (detectedPieces >= trackedPieces + PROMOTION_PICKER_PIECE_SURGE) {
            fastPathFirstMismatchElapsedMs = 0L
            lastMismatchScore = 64
            lastMismatchHighlightsShifted = false
            unmatchedStableFrames = 0
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = false
            )
        }

        // Dual-origin fast castling check (King + Rook home squares both vacated).
        if (tryApplyCastlingFastPath(
                detectedColorSig = detectedColorSig,
                bottomOrientation = bottomOrientation,
                currentHighlightMask = highlightMask,
                elapsedRealtimeMs = elapsedRealtimeMs
            )
        ) {
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = true
            )
        }

        // Intermediate castling frames briefly (<180ms) show a rook beside the king before the
        // second piece vacates; once settled past CASTLING_TRANSITION_MAX_HOLD_MS, fall through so
        // ordinary single-piece moves (Rf1/Rd1/Kf1/Kd1) are applied immediately without deadlock.
        if (SpecialMoveFastMatcher.isCastlingTransition(trackedBoard, detectedColorSig, detectedMatrix)) {
            if (fastPathFirstMismatchElapsedMs == 0L) {
                fastPathFirstMismatchElapsedMs = elapsedRealtimeMs
            }
            val castlingHoldElapsed = elapsedRealtimeMs - fastPathFirstMismatchElapsedMs
            if (castlingHoldElapsed < CASTLING_TRANSITION_MAX_HOLD_MS) {
                lastMismatchScore = SyncSignatureUtils.countSignatureMatches(
                    trackedColorSignature,
                    detectedColorSig
                )
                return FastSyncResult(
                    outcome = FastOccupancyOutcome.PENDING_MISMATCH,
                    canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot
                )
            }
        }

        // Same-origin slide continuation check (e.g. f1e2 mid-slide -> f1d3 settled).
        if (tryAmendRecentSameOriginMove(
                detectedColorSig = detectedColorSig,
                detectedMatrix = detectedMatrix,
                bottomOrientation = bottomOrientation,
                currentHighlightMask = highlightMask,
                elapsedRealtimeMs = elapsedRealtimeMs
            )
        ) {
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = true
            )
        }

        if (highlightsShifted) {
            if (pendingSlideSig != detectedColorSig) {
                pendingSlideSig = detectedColorSig
                pendingSlideFirstSeenMs = elapsedRealtimeMs
                if (fastPathFirstMismatchElapsedMs == 0L) {
                    fastPathFirstMismatchElapsedMs = elapsedRealtimeMs
                    lastMismatchHighlightsShifted = true
                }
                return FastSyncResult(
                    outcome = FastOccupancyOutcome.PENDING_MISMATCH,
                    canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot
                )
            }
        } else {
            pendingSlideSig = null
            pendingSlideFirstSeenMs = 0L
        }

        val minFuzzy = if (highlightsShifted) {
            MIN_HIGHLIGHT_FUZZY_SQUARES
        } else {
            MIN_FUZZY_MATCH_SQUARES
        }
        if (tryApplyLegalMoveByColorOccupancy(
                detectedColorSig = detectedColorSig,
                detectedMatrix = detectedMatrix,
                bottomOrientation = bottomOrientation,
                minFuzzySquares = minFuzzy,
                previousHighlightMask = lockedHighlightMask,
                currentHighlightMask = highlightMask,
                elapsedRealtimeMs = elapsedRealtimeMs,
                highlightShiftForced = highlightsShifted,
                calibrateClassifier = false,
                changedSquaresMask = changedSquaresMask
            )
        ) {
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = true
            )
        }

        if (tryApplyTwoPlyLegalMoves(
                detectedColorSig = detectedColorSig,
                detectedMatrix = detectedMatrix,
                bottomOrientation = bottomOrientation,
                minFuzzySquares = minFuzzy,
                previousHighlightMask = lockedHighlightMask,
                currentHighlightMask = highlightMask,
                elapsedRealtimeMs = elapsedRealtimeMs,
                calibrateClassifier = false
            )
        ) {
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = true
            )
        }

        val mismatchScore = SyncSignatureUtils.countSignatureMatches(trackedColorSignature, detectedColorSig)
        if ((mismatchScore == 63 && !hasAnyVacatedSquare(trackedColorSignature, detectedColorSig)) ||
            SyncSignatureUtils.isSelectionOnlyPerturbation(
                trackedColorSig = trackedColorSignature,
                detectedColorSig = detectedColorSig,
                previousHighlightMask = lockedHighlightMask,
                currentHighlightMask = highlightMask
            )
        ) {
            // Single-square color/badge/glare perturbation where zero tracked pieces vacated:
            // never spin recheck loops or escalate to YOLO.
            fastPathFirstMismatchElapsedMs = 0L
            lastMismatchScore = 64
            lastMismatchHighlightsShifted = false
            return FastSyncResult(
                outcome = FastOccupancyOutcome.MATCHED_OR_STATIC,
                canonicalSnapshot = EngineSessionHolder.sessionState.value.snapshot,
                didAdvanceBoard = false
            )
        }

        lastMismatchScore = mismatchScore
        if (fastPathFirstMismatchElapsedMs == 0L) {
            fastPathFirstMismatchElapsedMs = elapsedRealtimeMs
            lastMismatchHighlightsShifted = highlightsShifted
        } else if (highlightsShifted) {
            lastMismatchHighlightsShifted = true
        }
        val elapsedMismatch = elapsedRealtimeMs - fastPathFirstMismatchElapsedMs
        if (elapsedRealtimeMs - lastMismatchLogElapsedMs >= 400L) {
            lastMismatchLogElapsedMs = elapsedRealtimeMs
            PerfLog.d(
                PERF_TAG,
                "mismatch score=$mismatchScore elapsed=$elapsedMismatch hl=$highlightsShifted"
            )
        }
        val thresholdMs = fallbackThresholdForScore(mismatchScore)
        val outcome = if (elapsedMismatch > thresholdMs) {
            FastOccupancyOutcome.NEEDS_YOLO_FALLBACK
        } else {
            FastOccupancyOutcome.PENDING_MISMATCH
        }
        return FastSyncResult(outcome, EngineSessionHolder.sessionState.value.snapshot)
    }

    @Synchronized
    fun onDetectedSnapshot(
        snapshot: BoardSnapshot?,
        forceImmediateSync: Boolean = false,
        forceRecoverOnMismatch: Boolean = false
    ) {
        if (snapshot == null) {
            candidateSignature = null
            candidateFirstSeenMs = 0L
            consecutiveMatches = 0
            unmatchedStableFrames = 0
            if (!hasSyncedBoard) {
                EngineSessionHolder.setSyncStatus(SyncStatus.SEARCHING)
            }
            return
        }

        if (forceImmediateSync) {
            forceResyncFromCurrentFrame(snapshot)
            return
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        latestSnapshot = snapshot
        val detectedPlacement = snapshot.fen.substringBefore(' ')
        val detectedColorSignature = SyncSignatureUtils.buildColorSignature(snapshot.board)

        if (detectedColorSignature == candidateSignature) {
            consecutiveMatches++
        } else {
            candidateSignature = detectedColorSignature
            candidateFirstSeenMs = snapshot.timestampMs
            consecutiveMatches = 1
        }

        // Castling moves two pieces at once and often passes through a transient "rook beside
        // the king" frame. Handle the settled position immediately and ignore brief (<180ms)
        // intermediate frames without ever blocking genuine Rf1/Rd1/Kf1/Kd1 moves.
        if (hasSyncedBoard) {
            if (tryApplyCastlingFastPath(
                    detectedColorSig = detectedColorSignature,
                    bottomOrientation = snapshot.sideToMove,
                    currentHighlightMask = snapshot.highlightMask,
                    elapsedRealtimeMs = nowElapsed
                )
            ) {
                candidateSignature = null
                consecutiveMatches = 0
                unmatchedStableFrames = 0
                return
            }
            val withinCastlingHoldWindow = !forceRecoverOnMismatch &&
                (fastPathFirstMismatchElapsedMs == 0L ||
                    (nowElapsed - fastPathFirstMismatchElapsedMs) < CASTLING_TRANSITION_MAX_HOLD_MS)
            if (withinCastlingHoldWindow &&
                SpecialMoveFastMatcher.isCastlingTransition(
                    trackedBoard = trackedBoard,
                    detectedColorSig = detectedColorSignature,
                    detectedMatrix = snapshot.board
                )
            ) {
                if (fastPathFirstMismatchElapsedMs == 0L) {
                    fastPathFirstMismatchElapsedMs = nowElapsed
                }
                candidateSignature = null
                consecutiveMatches = 0
                unmatchedStableFrames = 0
                return
            }
        }

        val requiredStability = if (hasSyncedBoard) SYNCED_MOVE_STABILITY_FRAMES else REQUIRED_STABILITY_FRAMES
        if (consecutiveMatches < requiredStability) {
            if (!hasSyncedBoard) {
                EngineSessionHolder.setSyncStatus(SyncStatus.SEARCHING)
            }
            return
        }

        val bottomOrientation = snapshot.sideToMove
        val trackedColorSignature = SyncSignatureUtils.buildBoardColorSignature(trackedBoard)
        updateTurnClock(nowElapsed)
        val highlightsShifted = SyncSignatureUtils.hasNewHighlight(lockedHighlightMask, snapshot.highlightMask)

        if (hasSyncedBoard && detectedColorSignature == trackedColorSignature) {
            lockedHighlightMask = snapshot.highlightMask
            unmatchedStableFrames = 0
            fastPathFirstMismatchElapsedMs = 0L
            lastMismatchScore = 64
            reconcileSessionHolderIfDrifted(bottomOrientation)
            return
        }

        if (detectedColorSignature == STARTING_COLOR_SIG) {
            unmatchedStableFrames = 0
            syncStartingPosition(bottomOrientation, snapshot.highlightMask, nowElapsed)
            return
        }

        if (hasSyncedBoard) {
            val detectedPieces = SyncSignatureUtils.countPieces(detectedColorSignature)
            val trackedPieces = SyncSignatureUtils.countPieces(trackedColorSignature)
            if (detectedPieces >= trackedPieces + PROMOTION_PICKER_PIECE_SURGE) {
                unmatchedStableFrames = 0
                return
            }

            if (tryAmendRecentSameOriginMove(
                    detectedColorSig = detectedColorSignature,
                    detectedMatrix = snapshot.board,
                    bottomOrientation = bottomOrientation,
                    currentHighlightMask = snapshot.highlightMask,
                    elapsedRealtimeMs = nowElapsed
                )
            ) {
                unmatchedStableFrames = 0
                return
            }

            if (tryApplyCastlingFastPath(
                    detectedColorSig = detectedColorSignature,
                    bottomOrientation = bottomOrientation,
                    currentHighlightMask = snapshot.highlightMask,
                    elapsedRealtimeMs = nowElapsed
                )
            ) {
                unmatchedStableFrames = 0
                return
            }

            val minFuzzy = if (highlightsShifted) {
                MIN_HIGHLIGHT_FUZZY_SQUARES
            } else {
                MIN_FUZZY_MATCH_SQUARES
            }
            if (tryApplyLegalMoveByColorOccupancy(
                    detectedColorSig = detectedColorSignature,
                    detectedMatrix = snapshot.board,
                    bottomOrientation = bottomOrientation,
                    minFuzzySquares = minFuzzy,
                    previousHighlightMask = lockedHighlightMask,
                    currentHighlightMask = snapshot.highlightMask,
                    elapsedRealtimeMs = nowElapsed,
                    highlightShiftForced = highlightsShifted
                )
            ) {
                unmatchedStableFrames = 0
                return
            }

            if (tryApplyTwoPlyLegalMoves(
                    detectedColorSig = detectedColorSignature,
                    detectedMatrix = snapshot.board,
                    bottomOrientation = bottomOrientation,
                    previousHighlightMask = lockedHighlightMask,
                    currentHighlightMask = snapshot.highlightMask,
                    elapsedRealtimeMs = nowElapsed
                )
            ) {
                unmatchedStableFrames = 0
                return
            }

            unmatchedStableFrames++
            val isOpeningReset = isCanonicalOpeningCamp(snapshot.board)
            PerfLog.d(
                PERF_TAG,
                "yoloUnmatched n=$unmatchedStableFrames hl=$highlightsShifted " +
                    "openingReset=$isOpeningReset fen=${trackedBoard.fen.substringBefore(' ')}"
            )
            if (forceRecoverOnMismatch || isOpeningReset || unmatchedStableFrames >= AUTO_HEAL_UNMATCHED_FRAMES) {
                val recoverStart = SystemClock.elapsedRealtime()
                val userSide = resolvePreferredUserSide(bottomOrientation, isOpeningReset)
                if (trySyncNonSequentialBoard(
                        detectedPlacement = detectedPlacement,
                        boardMatrix = snapshot.board,
                        bottomOrientation = userSide,
                        preferredTurn = userSide,
                        highlightMask = snapshot.highlightMask,
                        timestampMs = snapshot.timestampMs,
                        elapsedRealtimeMs = nowElapsed
                    )
                ) {
                    unmatchedStableFrames = 0
                }
                val recoverMs = SystemClock.elapsedRealtime() - recoverStart
                if (recoverMs >= 40L) {
                    PerfLog.d(PERF_TAG, "recover ms=$recoverMs synced=$hasSyncedBoard")
                }
            }
            return
        }

        trySyncNonSequentialBoard(
            detectedPlacement = detectedPlacement,
            boardMatrix = snapshot.board,
            bottomOrientation = bottomOrientation,
            highlightMask = snapshot.highlightMask,
            timestampMs = snapshot.timestampMs,
            elapsedRealtimeMs = nowElapsed
        )
    }

    @Synchronized
    fun forceResyncFromCurrentFrame(snapshot: BoardSnapshot? = latestSnapshot): Boolean {
        hasSyncedBoard = false
        unmatchedStableFrames = 0
        candidateSignature = null
        candidateFirstSeenMs = 0L
        consecutiveMatches = 0
        lockedHighlightMask = ""
        opponentTurnSinceElapsedMs = 0L
        fastPathFirstMismatchElapsedMs = 0L
        lastMismatchScore = 64
        lastMismatchHighlightsShifted = false
        failedSyncKey = null
        failedSyncAtMs = 0L
        clearAmendmentHistory()

        val target = snapshot ?: latestSnapshot
        if (target == null) {
            EngineSessionHolder.setSyncStatus(SyncStatus.SEARCHING)
            return false
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        latestSnapshot = target
        val detectedPlacement = target.fen.substringBefore(' ')
        val detectedColorSig = SyncSignatureUtils.buildColorSignature(target.board)
        val userBottomSide = resolvePreferredUserSide(
            target.sideToMove,
            isCanonicalOpeningCamp(target.board)
        )
        val synced = if (detectedColorSig == STARTING_COLOR_SIG || detectedPlacement == STARTING_PLACEMENT) {
            syncStartingPosition(
                bottomOrientation = userBottomSide,
                highlightMask = target.highlightMask,
                elapsedRealtimeMs = nowElapsed,
                preserveManualLocks = true
            )
            true
        } else {
            trySyncNonSequentialBoard(
                detectedPlacement = detectedPlacement,
                boardMatrix = target.board,
                bottomOrientation = userBottomSide,
                preferredTurn = userBottomSide,
                highlightMask = target.highlightMask,
                timestampMs = target.timestampMs,
                elapsedRealtimeMs = nowElapsed
            )
        }
        if (synced) {
            candidateSignature = detectedColorSig
            candidateFirstSeenMs = target.timestampMs
            consecutiveMatches = REQUIRED_STABILITY_FRAMES
        } else {
            EngineSessionHolder.setSyncStatus(SyncStatus.SEARCHING)
        }
        return synced
    }

    @Synchronized
    fun syncNow(): Boolean = forceResyncFromCurrentFrame()

    @Synchronized
    fun resetSyncState(isCapturing: Boolean = true) {
        trackedBoard = Board()
        hasSyncedBoard = false
        confirmedLiveMoves = 0
        latestSnapshot = null
        candidateSignature = null
        candidateFirstSeenMs = 0L
        consecutiveMatches = 0
        unmatchedStableFrames = 0
        lockedHighlightMask = ""
        opponentTurnSinceElapsedMs = 0L
        fastPathFirstMismatchElapsedMs = 0L
        lastMismatchScore = 64
        lastMismatchHighlightsShifted = false
        failedSyncKey = null
        failedSyncAtMs = 0L
        clearAmendmentHistory()
        EngineSessionHolder.clearManualLocks()
        EngineSessionHolder.setSyncStatus(if (isCapturing) SyncStatus.SEARCHING else SyncStatus.IDLE)
    }

    @Synchronized
    fun reset(isCapturing: Boolean) = resetSyncState(isCapturing)

    @Synchronized
    fun pauseOnProjectionStopped() {
        candidateSignature = null
        candidateFirstSeenMs = 0L
        consecutiveMatches = 0
        unmatchedStableFrames = 0
        opponentTurnSinceElapsedMs = 0L
        fastPathFirstMismatchElapsedMs = 0L
        lastMismatchScore = 64
        lastMismatchHighlightsShifted = false
        clearAmendmentHistory()
        EngineSessionHolder.setSyncStatus(if (hasSyncedBoard) SyncStatus.PAUSED else SyncStatus.IDLE)
    }

    private fun clearAmendmentHistory() {
        parentFenBeforeLastLiveMove = null
        lastLiveMoveUci = null
        lastLiveMoveAppliedElapsedMs = 0L
    }

    private fun reconcileSessionHolderIfDrifted(bottomOrientation: PlayerSide) {
        val preferredSide = resolvePreferredUserSide(bottomOrientation)
        val currentSession = EngineSessionHolder.sessionState.value
        val trackedFen = trackedBoard.fen
        if (currentSession.snapshot.fen != trackedFen) {
            val valid = LegalPositionValidator.validate(trackedFen)
            if (valid is LegalPositionValidator.ValidationResult.Valid) {
                EngineSessionHolder.syncFromVision(
                    snapshot = valid.snapshot,
                    orientation = preferredSide,
                    lastMoveUci = lastLiveMoveUci
                )
                return
            }
        }
        EngineSessionHolder.updateOrientationFromVision(preferredSide)
        EngineSessionHolder.setSyncStatus(SyncStatus.SYNCED)
    }

    private fun updateTurnClock(elapsedRealtimeMs: Long): Boolean {
        if (!hasSyncedBoard) {
            opponentTurnSinceElapsedMs = 0L
            return true
        }
        val userSide = EngineSessionHolder.sessionState.value.userSide
        val isUserTurn = (trackedBoard.sideToMove == Side.WHITE && userSide == PlayerSide.WHITE) ||
            (trackedBoard.sideToMove == Side.BLACK && userSide == PlayerSide.BLACK)
        if (isUserTurn) {
            opponentTurnSinceElapsedMs = 0L
        } else if (opponentTurnSinceElapsedMs == 0L) {
            opponentTurnSinceElapsedMs = elapsedRealtimeMs
        }
        return isUserTurn
    }

    private fun tryAmendRecentSameOriginMove(
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>>,
        bottomOrientation: PlayerSide,
        currentHighlightMask: String,
        elapsedRealtimeMs: Long
    ): Boolean {
        val parentFen = parentFenBeforeLastLiveMove ?: return false
        val prevMove = lastLiveMoveUci ?: return false
        if (elapsedRealtimeMs - lastLiveMoveAppliedElapsedMs > SLIDE_AMEND_WINDOW_MS) return false

        val currentMatches = SyncSignatureUtils.countSignatureMatches(
            SyncSignatureUtils.buildBoardColorSignature(trackedBoard),
            detectedColorSig
        )
        val amended = SyncSignatureUtils.findSameOriginMoveAmendment(
            parentFen = parentFen,
            previousMoveUci = prevMove,
            currentTrackedMatches = currentMatches,
            detectedColorSig = detectedColorSig,
            detectedMatrix = detectedMatrix
        ) ?: return false

        val (valid, amendedUci) = amended
        PerfLog.d(PERF_TAG, "amend prev=$prevMove next=$amendedUci")
        applySyncedState(
            board = Board().apply { loadFromFen(valid.normalizedFen) },
            valid = valid,
            bottomOrientation = bottomOrientation,
            lastMoveUci = amendedUci,
            highlightMask = currentHighlightMask,
            elapsedRealtimeMs = elapsedRealtimeMs,
            parentFenForAmend = parentFen
        )
        return true
    }

    private fun tryApplyTwoPlyLegalMoves(
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>>,
        bottomOrientation: PlayerSide,
        minFuzzySquares: Int = MIN_FUZZY_MATCH_SQUARES,
        previousHighlightMask: String = "",
        currentHighlightMask: String,
        elapsedRealtimeMs: Long,
        calibrateClassifier: Boolean = true
    ): Boolean {
        val twoPly = SyncSignatureUtils.findTwoPlyRecovery(
            trackedBoard = trackedBoard,
            detectedColorSig = detectedColorSig,
            detectedMatrix = detectedMatrix,
            minFuzzySquares = minFuzzySquares,
            previousHighlightMask = previousHighlightMask,
            currentHighlightMask = currentHighlightMask
        ) ?: return false

        val (valid, lastMove) = twoPly
        confirmedLiveMoves += 2
        if (calibrateClassifier && confirmedLiveMoves >= MIN_CONFIRMED_MOVES_TO_CALIBRATE) {
            pieceClassifier?.calibrateFromCanonicalBoard(valid.snapshot.board, bottomOrientation, false)
        }
        applySyncedState(
            board = Board().apply { loadFromFen(valid.normalizedFen) },
            valid = valid,
            bottomOrientation = bottomOrientation,
            lastMoveUci = lastMove,
            highlightMask = currentHighlightMask,
            elapsedRealtimeMs = elapsedRealtimeMs,
            parentFenForAmend = null
        )
        return true
    }

    private fun resolvePreferredUserSide(
        detectedBottomSide: PlayerSide,
        isOpeningResetCandidate: Boolean = false
    ): PlayerSide {
        val sessionState = EngineSessionHolder.sessionState.value
        return when {
            EngineSessionHolder.isManualOrientationLocked -> sessionState.orientation
            EngineSessionHolder.isManualUserSideLocked -> sessionState.userSide
            isOpeningResetCandidate -> detectedBottomSide
            // A new starting position means the user may now be playing the opposite color.
            trackedBoard.fen.substringBefore(' ') ==
                LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ') -> detectedBottomSide
            hasSyncedBoard || sessionState.syncStatus == SyncStatus.PAUSED -> sessionState.orientation
            else -> detectedBottomSide
        }
    }

    private fun syncStartingPosition(
        bottomOrientation: PlayerSide,
        highlightMask: String = "",
        elapsedRealtimeMs: Long = SystemClock.elapsedRealtime(),
        preserveManualLocks: Boolean = false
    ) {
        if (!preserveManualLocks &&
            confirmedLiveMoves > 0 &&
            trackedBoard.fen != LegalPositionValidator.STANDARD_START_FEN
        ) {
            EngineSessionHolder.clearManualLocks()
        }
        val resolvedOrientation = if (EngineSessionHolder.isManualOrientationLocked) {
            EngineSessionHolder.sessionState.value.orientation
        } else {
            bottomOrientation
        }
        PerfLog.d(
            PERF_TAG,
            "syncStartingPosition bottomOrientation=$bottomOrientation resolvedOrientation=$resolvedOrientation"
        )
        trackedBoard = Board()
        hasSyncedBoard = true
        confirmedLiveMoves = 0
        lockedHighlightMask = highlightMask
        opponentTurnSinceElapsedMs = 0L
        fastPathFirstMismatchElapsedMs = 0L
        lastMismatchScore = 64
        lastMismatchHighlightsShifted = false
        clearAmendmentHistory()
        updateTurnClock(elapsedRealtimeMs)
        EngineSessionHolder.syncFromVision(
            snapshot = LegalPositionValidator.createStartingSnapshot(),
            orientation = resolvedOrientation,
            lastMoveUci = null
        )
    }

    private fun tryApplyCastlingFastPath(
        detectedColorSig: String,
        bottomOrientation: PlayerSide,
        currentHighlightMask: String,
        elapsedRealtimeMs: Long
    ): Boolean {
        val castled = SpecialMoveFastMatcher.matchCastlingMove(
            trackedBoard = trackedBoard,
            detectedColorSig = detectedColorSig,
            currentHighlightMask = currentHighlightMask
        ) ?: return false

        val (valid, uci) = castled
        confirmedLiveMoves++
        applySyncedState(
            board = Board().apply { loadFromFen(valid.normalizedFen) },
            valid = valid,
            bottomOrientation = resolvePreferredUserSide(bottomOrientation),
            lastMoveUci = uci,
            highlightMask = currentHighlightMask,
            elapsedRealtimeMs = elapsedRealtimeMs,
            parentFenForAmend = null
        )
        return true
    }

    private fun tryApplyLegalMoveByColorOccupancy(
        detectedColorSig: String,
        detectedMatrix: List<List<ChessPiece?>>,
        bottomOrientation: PlayerSide,
        minFuzzySquares: Int = MIN_FUZZY_MATCH_SQUARES,
        previousHighlightMask: String = "",
        currentHighlightMask: String = "",
        elapsedRealtimeMs: Long = SystemClock.elapsedRealtime(),
        highlightShiftForced: Boolean = false,
        calibrateClassifier: Boolean = true,
        changedSquaresMask: Long = 0L
    ): Boolean {
        val parentFen = trackedBoard.fen
        val chosenMove = SyncSignatureUtils.findBestLegalMoveByOccupancy(
            trackedBoard = trackedBoard,
            detectedColorSig = detectedColorSig,
            detectedMatrix = detectedMatrix,
            minFuzzySquares = minFuzzySquares,
            minFuzzyMargin = MIN_FUZZY_MARGIN_SQUARES,
            previousHighlightMask = previousHighlightMask,
            currentHighlightMask = currentHighlightMask,
            highlightShiftForced = highlightShiftForced,
            changedSquaresMask = changedSquaresMask
        ) ?: return false

        trackedBoard.doMove(chosenMove)
        val valid = LegalPositionValidator.validate(trackedBoard.fen)
        if (valid is LegalPositionValidator.ValidationResult.Valid) {
            confirmedLiveMoves++
            if (calibrateClassifier && confirmedLiveMoves >= MIN_CONFIRMED_MOVES_TO_CALIBRATE) {
                pieceClassifier?.calibrateFromCanonicalBoard(valid.snapshot.board, bottomOrientation, false)
            }
            applySyncedState(
                board = trackedBoard,
                valid = valid,
                bottomOrientation = bottomOrientation,
                lastMoveUci = chosenMove.toString().lowercase(),
                highlightMask = currentHighlightMask,
                elapsedRealtimeMs = elapsedRealtimeMs,
                parentFenForAmend = parentFen
            )
            return true
        }
        trackedBoard.undoMove()
        return false
    }

    private fun trySyncNonSequentialBoard(
        detectedPlacement: String,
        boardMatrix: List<List<ChessPiece?>>,
        bottomOrientation: PlayerSide,
        preferredTurn: PlayerSide = bottomOrientation,
        highlightMask: String = "",
        timestampMs: Long = System.currentTimeMillis(),
        elapsedRealtimeMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        val isOpeningReset = isCanonicalOpeningCamp(boardMatrix)
        val resolvedPreferredTurn = resolvePreferredUserSide(preferredTurn, isOpeningReset)
        val syncKey = "$detectedPlacement|${bottomOrientation.fenToken}|${resolvedPreferredTurn.fenToken}"
        if (failedSyncKey == syncKey &&
            timestampMs > 0L &&
            timestampMs - failedSyncAtMs < FAILED_SYNC_RETRY_COOLDOWN_MS
        ) {
            return false
        }

        // Prevent mid-game / endgame resyncs from attempting 180-degree flips when roaming Kings
        // cross into the opponent's half, while still allowing flips on cold start or new games.
        val allowFlip = !EngineSessionHolder.isManualOrientationLocked &&
            (!hasSyncedBoard || isOpeningReset)
        val resolved = NonSequentialSyncHelper.resolveBoard(
            boardMatrix = boardMatrix,
            bottomOrientation = bottomOrientation,
            preferredTurn = resolvedPreferredTurn,
            pieceClassifier = pieceClassifier,
            allowOrientationFlip = allowFlip
        )
        if (resolved == null) {
            failedSyncKey = syncKey
            failedSyncAtMs = timestampMs
            return false
        }

        var isNewOpeningTransition = false
        if (hasSyncedBoard) {
            val trackedPlacement = trackedBoard.fen.substringBefore(' ')
            val resolvedPlacement = resolved.valid.normalizedFen.substringBefore(' ')
            val squareDiffs = countPlacementDiffs(trackedPlacement, resolvedPlacement)
            val trackedPieceCount = SyncSignatureUtils.countPieces(
                SyncSignatureUtils.buildBoardColorSignature(trackedBoard)
            )
            val resolvedPieceCount = countPlacementPieces(resolvedPlacement)
            val pieceCountDelta = kotlin.math.abs(trackedPieceCount - resolvedPieceCount)
            isNewOpeningTransition = isOpeningReset &&
                resolvedPieceCount >= MIN_OPENING_RESET_PIECES &&
                (resolved.resolvedOrientation != EngineSessionHolder.sessionState.value.orientation ||
                    resolvedPieceCount > trackedPieceCount + 2 ||
                    squareDiffs > MAX_PLAUSIBLE_RESYNC_SQUARE_DIFFS)
            val plausible = isNewOpeningTransition ||
                (squareDiffs <= MAX_PLAUSIBLE_RESYNC_SQUARE_DIFFS &&
                    pieceCountDelta <= MAX_PLAUSIBLE_RESYNC_PIECE_DELTA)
            if (!plausible) {
                PerfLog.d(
                    PERF_TAG,
                    "rejectSync diffs=$squareDiffs pieceDelta=$pieceCountDelta " +
                        "tracked=$trackedPlacement resolved=$resolvedPlacement"
                )
                failedSyncKey = syncKey
                failedSyncAtMs = timestampMs
                return false
            }
            PerfLog.d(
                PERF_TAG,
                "acceptSync diffs=$squareDiffs pieceDelta=$pieceCountDelta " +
                    "openingReset=$isNewOpeningTransition tracked=$trackedPlacement resolved=$resolvedPlacement"
            )
        }

        failedSyncKey = null
        failedSyncAtMs = 0L
        if (isNewOpeningTransition) {
            if (!EngineSessionHolder.isManualOrientationLocked && confirmedLiveMoves > 0) {
                EngineSessionHolder.clearManualLocks()
            }
            // Unlock EngineSessionHolder's previous-game sideLocked check so syncFromVision
            // adopts the new game's userSide/orientation (e.g. Black after White played 1. e4).
            EngineSessionHolder.setSyncStatus(SyncStatus.SEARCHING)
        }
        confirmedLiveMoves = 0
        if (!isNewOpeningTransition && hasSyncedBoard && resolved.valid.normalizedFen == trackedBoard.fen) {
            unmatchedStableFrames = 0
            fastPathFirstMismatchElapsedMs = 0L
            lastMismatchScore = 64
            lastMismatchHighlightsShifted = false
            lockedHighlightMask = highlightMask
            EngineSessionHolder.updateOrientationFromVision(resolved.resolvedOrientation)
            EngineSessionHolder.setSyncStatus(SyncStatus.SYNCED)
            return true
        }
        applySyncedState(
            board = Board().apply { loadFromFen(resolved.valid.normalizedFen) },
            valid = resolved.valid,
            bottomOrientation = resolved.resolvedOrientation,
            lastMoveUci = null,
            highlightMask = highlightMask,
            elapsedRealtimeMs = elapsedRealtimeMs,
            parentFenForAmend = null,
            isOpeningReset = isOpeningReset
        )
        return true
    }

    private fun applySyncedState(
        board: Board,
        valid: LegalPositionValidator.ValidationResult.Valid,
        bottomOrientation: PlayerSide,
        lastMoveUci: String?,
        highlightMask: String,
        elapsedRealtimeMs: Long,
        parentFenForAmend: String?,
        isOpeningReset: Boolean = false
    ) {
        trackedBoard = board
        hasSyncedBoard = true
        unmatchedStableFrames = 0
        lockedHighlightMask = highlightMask
        opponentTurnSinceElapsedMs = 0L
        fastPathFirstMismatchElapsedMs = 0L
        lastMismatchScore = 64
        lastMismatchHighlightsShifted = false
        if (parentFenForAmend != null && lastMoveUci != null) {
            parentFenBeforeLastLiveMove = parentFenForAmend
            this.lastLiveMoveUci = lastMoveUci
            lastLiveMoveAppliedElapsedMs = elapsedRealtimeMs
        } else {
            clearAmendmentHistory()
        }
        updateTurnClock(elapsedRealtimeMs)
        PerfLog.d(
            PERF_TAG,
            "apply fen=${valid.normalizedFen.substringBefore(' ')} last=${lastMoveUci ?: "-"}"
        )
        EngineSessionHolder.syncFromVision(
            snapshot = valid.snapshot,
            orientation = resolvePreferredUserSide(bottomOrientation, isOpeningReset),
            lastMoveUci = lastMoveUci
        )
    }

    private fun hasAnyVacatedSquare(trackedSig: String, detectedSig: String): Boolean {
        val len = minOf(trackedSig.length, detectedSig.length)
        for (i in 0 until len) {
            if (trackedSig[i] != '.' && detectedSig[i] == '.') return true
        }
        return false
    }

    private fun isCanonicalOpeningCamp(boardMatrix: List<List<ChessPiece?>>): Boolean {
        if (boardMatrix.size != 8) return false
        var totalPieces = 0
        var blackHomePieces = 0
        var whiteHomePieces = 0
        for (row in 0..7) {
            val rank = boardMatrix[row]
            if (rank.size != 8) return false
            for (col in 0..7) {
                val piece = rank[col] ?: continue
                totalPieces++
                if (row <= 1 && piece.side == PlayerSide.BLACK) blackHomePieces++
                if (row >= 6 && piece.side == PlayerSide.WHITE) whiteHomePieces++
            }
        }
        return totalPieces >= MIN_OPENING_RESET_PIECES &&
            blackHomePieces >= MIN_OPENING_HOME_CAMP_PIECES &&
            whiteHomePieces >= MIN_OPENING_HOME_CAMP_PIECES
    }

    private fun countPlacementDiffs(a: String, b: String): Int {
        val aBoard = placementToBoard(a)
        val bBoard = placementToBoard(b)
        var diffs = 0
        for (i in 0 until 64) {
            if (aBoard[i] != bBoard[i]) diffs++
        }
        return diffs
    }

    private fun countPlacementPieces(placement: String): Int {
        var count = 0
        for (ch in placement) {
            if (ch.isLetter()) count++
        }
        return count
    }

    private fun placementToBoard(placement: String): CharArray {
        val out = CharArray(64) { '.' }
        var idx = 0
        for (ch in placement) {
            when {
                ch == '/' -> Unit
                ch.isDigit() -> idx += ch.digitToInt()
                idx < 64 -> {
                    out[idx] = ch
                    idx++
                }
            }
        }
        return out
    }

    companion object {
        private const val PERF_TAG = "ChesstifyPerf"
        private const val REQUIRED_STABILITY_FRAMES = 1
        private const val SYNCED_MOVE_STABILITY_FRAMES = 1
        private const val AUTO_HEAL_UNMATCHED_FRAMES = 2
        private const val PROMOTION_PICKER_PIECE_SURGE = 3
        private const val MIN_CONFIRMED_MOVES_TO_CALIBRATE = 2
        private const val MIN_FUZZY_MATCH_SQUARES = 61
        private const val MIN_HIGHLIGHT_FUZZY_SQUARES = 60
        private const val MIN_FUZZY_MARGIN_SQUARES = 2
        private const val CASTLING_TRANSITION_MAX_HOLD_MS = 110L
        private const val FAST_PATH_MISMATCH_YOLO_FALLBACK_MS = 260L
        private const val QUIET_MISMATCH_FALLBACK_MS = 700L
        private const val PROMOTION_PICKER_MODAL_WAIT_MS = 2_400L
        private const val SLIDE_AMEND_WINDOW_MS = 450L
        private const val FAILED_SYNC_RETRY_COOLDOWN_MS = 400L
        private const val MAX_PLAUSIBLE_RESYNC_SQUARE_DIFFS = 16
        private const val MAX_PLAUSIBLE_RESYNC_PIECE_DELTA = 3
        private const val MIN_OPENING_RESET_PIECES = 27
        private const val MIN_OPENING_HOME_CAMP_PIECES = 12
        private val STARTING_PLACEMENT =
            LegalPositionValidator.STANDARD_START_FEN.substringBefore(' ')
        private const val STARTING_COLOR_SIG =
            "BBBBBBBBBBBBBBBB................................WWWWWWWWWWWWWWWW"
    }
}
