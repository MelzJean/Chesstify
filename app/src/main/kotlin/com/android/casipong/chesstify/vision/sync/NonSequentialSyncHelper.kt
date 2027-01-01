package com.android.casipong.chesstify.vision.sync

import com.android.casipong.chesstify.core.chess.LegalPositionValidator
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PlayerSide
import com.android.casipong.chesstify.vision.recognition.PieceClassifier

internal data class NonSequentialSyncMatch(
    val valid: LegalPositionValidator.ValidationResult.Valid,
    val resolvedOrientation: PlayerSide
)

/**
 * Resolves initial or mid-game desynchronized boards via 0..3 ply pure-occupancy opening tables,
 * 4-ply color-signature BFS, or 12-class legality validation/repair.
 */
internal object NonSequentialSyncHelper {

    private const val OPENING_BFS_MAX_PLIES = 4
    private const val OPENING_MIN_PIECES = 26

    fun resolveBoard(
        boardMatrix: List<List<ChessPiece?>>,
        bottomOrientation: PlayerSide,
        preferredTurn: PlayerSide,
        pieceClassifier: PieceClassifier?,
        allowOrientationFlip: Boolean = true
    ): NonSequentialSyncMatch? {
        // 1. 64-bit pure-occupancy opening matcher (0..3 plies) before any 12-class fallback.
        val occupancyMatch = OpeningReachabilitySolver.findUniqueOpeningMatch(
            boardMatrix = boardMatrix,
            preferredBottomSide = bottomOrientation,
            allowOrientationFlip = allowOrientationFlip
        )
        if (occupancyMatch != null) {
            val matchedValid = LegalPositionValidator.validate(occupancyMatch.fen)
                as? LegalPositionValidator.ValidationResult.Valid
            if (matchedValid != null) {
                pieceClassifier?.calibrateFromCanonicalBoard(
                    canonicalBoard = matchedValid.snapshot.board,
                    bottomSide = occupancyMatch.resolvedBottomSide,
                    allowOverwriteIfCalibrated = occupancyMatch.hammingDistance == 0
                )
                return NonSequentialSyncMatch(
                    valid = matchedValid,
                    resolvedOrientation = occupancyMatch.resolvedBottomSide
                )
            }
        }

        // 2. Color-aware 4-ply reachability fallback for deeper opening moves (>= 26 pieces).
        val detectedColorSig = SyncSignatureUtils.buildColorSignature(boardMatrix)
        val totalPieces = SyncSignatureUtils.countPieces(detectedColorSig)
        if (totalPieces >= OPENING_MIN_PIECES) {
            val directHit = OpeningReachabilitySolver.findReachableFen(detectedColorSig, OPENING_BFS_MAX_PLIES)
            val flippedHit = if (directHit == null && allowOrientationFlip) {
                OpeningReachabilitySolver.findReachableFen(detectedColorSig.reversed(), OPENING_BFS_MAX_PLIES)
            } else {
                null
            }
            val resolvedFen = directHit ?: flippedHit
            val resolvedOrientation = if (flippedHit != null) bottomOrientation.opposite() else bottomOrientation
            val reachableValid = resolvedFen?.let { LegalPositionValidator.validate(it) }
                as? LegalPositionValidator.ValidationResult.Valid
            if (reachableValid != null) {
                pieceClassifier?.calibrateFromCanonicalBoard(
                    canonicalBoard = reachableValid.snapshot.board,
                    bottomSide = resolvedOrientation,
                    allowOverwriteIfCalibrated = false
                )
                return NonSequentialSyncMatch(
                    valid = reachableValid,
                    resolvedOrientation = resolvedOrientation
                )
            }
        }

        // 3. Mid-game 12-class grid validation / illegal-check repair.
        val result = SyncSignatureUtils.validateOrRepairMidGameBoard(boardMatrix, preferredTurn)
            ?: return null
        return NonSequentialSyncMatch(
            valid = result,
            resolvedOrientation = bottomOrientation
        )
    }
}
