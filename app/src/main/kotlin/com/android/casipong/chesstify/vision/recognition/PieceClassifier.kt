package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.core.diagnostics.PerfLog
import com.android.casipong.chesstify.core.model.ChessPiece
import com.android.casipong.chesstify.core.model.PieceKind
import com.android.casipong.chesstify.core.model.PlayerSide

data class BoardClassificationResult(
    val screenGrid: List<List<ChessPiece?>>,
    val highlightGrid: List<List<Boolean>>,
    val confidence: Float,
    val bottomSide: PlayerSide,
    val isCalibrated: Boolean,
    val isStartingFormation: Boolean = false
)

/**
 * Classifies an 8x8 grid of [SquareCrop]s using tightly cropped `24x24` binary foreground
 * silhouettes combined with [PieceGeometricScorer] shape cutoffs, per-app starting/opening
 * template calibration, and chess legality checks.
 */
class PieceClassifier(
    private val orientationDetector: OrientationDetector = OrientationDetector()
) {
    @Volatile
    private var calibratedTemplates: Map<ChessPiece, FloatArray> = emptyMap()

    @Volatile
    private var calibratedPackageName: String? = null

    @Volatile
    private var lastScreenAnalyses: List<List<SquareAnalysis>>? = null

    val isCalibrated: Boolean
        get() = calibratedTemplates.isNotEmpty()

    /**
     * Preserves calibrated 24x24 prototypes across re-scans/resyncs within the same chess app,
     * clearing prototypes only when the foreground chess package actually changes.
     */
    fun onForegroundPackageChanged(packageName: String?) {
        val normalized = packageName?.takeIf { it.isNotBlank() } ?: return
        val previous = calibratedPackageName
        if (previous != null && previous != normalized) {
            calibratedTemplates = emptyMap()
        }
        calibratedPackageName = normalized
    }

    fun resetCalibration() {
        calibratedTemplates = emptyMap()
    }

    fun classifyBoard(crops: List<List<SquareCrop>>): BoardClassificationResult {
        val analyses = List(8) { row ->
            List(8) { col ->
                SquareDescriptorExtractor.extractSquareDescriptor(crops[row][col])
            }
        }
        lastScreenAnalyses = analyses

        var totalOccupied = 0
        for (r in 0..7) {
            for (c in 0..7) {
                if (analyses[r][c].occupied) totalOccupied++
            }
        }
        val isSparseEndgame = totalOccupied <= SPARSE_ENDGAME_MAX_PIECES

        val bottomSideFromLuminance = orientationDetector.detectBottomSideFromLuminance(analyses)
        val isStartingBoard = totalOccupied == 32 && isStartingOccupancyPattern(analyses)

        var totalConfidence = 0f
        val kingScores = Array(8) { FloatArray(8) }
        val kindScores = Array(8) { arrayOfNulls<Map<PieceKind, Float>>(8) }

        val mutableGrid = MutableList(8) { row ->
            MutableList<ChessPiece?>(8) { col ->
                val analysis = analyses[row][col]
                if (!analysis.occupied || analysis.side == null) {
                    totalConfidence += analysis.emptyConfidence
                    null
                } else {
                    val isBackRank = row == 0 || row == 7
                    val scores = scoreAllKinds(analysis, disallowPawn = isBackRank, isSparseEndgame = isSparseEndgame)
                    kingScores[row][col] = scores[PieceKind.KING] ?: 0f
                    kindScores[row][col] = scores

                    val bestEntry = scores.maxByOrNull { it.value }
                    val bestKind = bestEntry?.key ?: if (isBackRank) PieceKind.ROOK else PieceKind.PAWN
                    totalConfidence += bestEntry?.value ?: 0f
                    mapPiece(analysis.side, bestKind)
                }
            }
        }

        enforceSingleKingPerSide(mutableGrid, kingScores, kindScores)
        val matrix = mutableGrid.map { it.toList() }

        val highlightGrid = List(8) { row ->
            List(8) { col -> analyses[row][col].isMoveHighlighted }
        }
        val finalBottomSide = orientationDetector.detectBottomSideFromLowerBoard(matrix)
            ?: bottomSideFromLuminance
            ?: orientationDetector.detectBottomSide(matrix)
        if (isStartingBoard) {
            maybeCalibrateFromStartingBoard(analyses, finalBottomSide)
        }
        PerfLog.d(
            "ChesstifyPerf",
            "classifyBoard bottomSide=$finalBottomSide occupied=$totalOccupied startForm=$isStartingBoard"
        )
        return BoardClassificationResult(
            screenGrid = matrix,
            highlightGrid = highlightGrid,
            confidence = (totalConfidence / 64f).coerceIn(0f, 1f),
            bottomSide = finalBottomSide,
            isCalibrated = calibratedTemplates.isNotEmpty(),
            isStartingFormation = isStartingBoard
        )
    }

    /**
     * Calibrates 24x24 foreground templates directly from a verified canonical chesslib board
     * using the latest frame descriptors without discarding already-learned templates.
     */
    fun calibrateFromCanonicalBoard(
        canonicalBoard: List<List<ChessPiece?>>,
        bottomSide: PlayerSide,
        allowOverwriteIfCalibrated: Boolean = false
    ) {
        if (!allowOverwriteIfCalibrated && calibratedTemplates.isNotEmpty()) return
        val analyses = lastScreenAnalyses ?: return
        val accumulators = HashMap<ChessPiece, FloatArray>(12)
        val counts = HashMap<ChessPiece, Int>(12)

        for (rankIdx in 0..7) {
            for (fileIdx in 0..7) {
                val piece = canonicalBoard.getOrNull(rankIdx)?.getOrNull(fileIdx) ?: continue
                val screenRow = if (bottomSide == PlayerSide.WHITE) rankIdx else 7 - rankIdx
                val screenCol = if (bottomSide == PlayerSide.WHITE) fileIdx else 7 - fileIdx
                val cell = analyses.getOrNull(screenRow)?.getOrNull(screenCol) ?: continue
                if (!cell.occupied || cell.descriptor24.size != SquareDescriptorExtractor.DESCRIPTOR_LEN) continue
                accumulateDescriptor(accumulators, counts, piece, cell.descriptor24)
            }
        }
        if (accumulators.isEmpty()) return

        val built = finalizeTemplates(accumulators, counts)
        calibratedTemplates = if (calibratedTemplates.isEmpty()) built else calibratedTemplates + built
    }

    private fun isStartingOccupancyPattern(analyses: List<List<SquareAnalysis>>): Boolean {
        for (row in 0..7) {
            val shouldBeOccupied = row == 0 || row == 1 || row == 6 || row == 7
            for (col in 0..7) {
                if (analyses[row][col].occupied != shouldBeOccupied) return false
            }
        }
        return true
    }

    private fun maybeCalibrateFromStartingBoard(
        analyses: List<List<SquareAnalysis>>,
        bottomSide: PlayerSide?
    ) {
        val resolvedBottom = bottomSide ?: return
        val topSide = resolvedBottom.opposite()

        val backRankKinds = if (resolvedBottom == PlayerSide.WHITE) {
            listOf(
                PieceKind.ROOK, PieceKind.KNIGHT, PieceKind.BISHOP, PieceKind.QUEEN,
                PieceKind.KING, PieceKind.BISHOP, PieceKind.KNIGHT, PieceKind.ROOK
            )
        } else {
            listOf(
                PieceKind.ROOK, PieceKind.KNIGHT, PieceKind.BISHOP, PieceKind.KING,
                PieceKind.QUEEN, PieceKind.BISHOP, PieceKind.KNIGHT, PieceKind.ROOK
            )
        }

        val accumulators = HashMap<ChessPiece, FloatArray>(12)
        val counts = HashMap<ChessPiece, Int>(12)

        for (col in 0..7) {
            accumulateDescriptor(accumulators, counts, mapPiece(topSide, backRankKinds[col]), analyses[0][col].descriptor24)
            accumulateDescriptor(accumulators, counts, mapPiece(topSide, PieceKind.PAWN), analyses[1][col].descriptor24)
            accumulateDescriptor(accumulators, counts, mapPiece(resolvedBottom, PieceKind.PAWN), analyses[6][col].descriptor24)
            accumulateDescriptor(accumulators, counts, mapPiece(resolvedBottom, backRankKinds[col]), analyses[7][col].descriptor24)
        }
        calibratedTemplates = finalizeTemplates(accumulators, counts)
    }

    private fun accumulateDescriptor(
        accumulators: HashMap<ChessPiece, FloatArray>,
        counts: HashMap<ChessPiece, Int>,
        piece: ChessPiece,
        vec: FloatArray
    ) {
        val sum = accumulators.getOrPut(piece) { FloatArray(SquareDescriptorExtractor.DESCRIPTOR_LEN) }
        for (i in sum.indices) sum[i] += vec[i]
        counts[piece] = (counts[piece] ?: 0) + 1
    }

    private fun finalizeTemplates(
        accumulators: HashMap<ChessPiece, FloatArray>,
        counts: HashMap<ChessPiece, Int>
    ): Map<ChessPiece, FloatArray> {
        val built = HashMap<ChessPiece, FloatArray>(accumulators.size)
        for ((piece, sumVec) in accumulators) {
            val count = (counts[piece] ?: 1).toFloat()
            for (i in sumVec.indices) sumVec[i] /= count
            built[piece] = SquareDescriptorExtractor.normalizeL2(sumVec)
        }
        return built
    }

    private fun scoreAllKinds(
        analysis: SquareAnalysis,
        disallowPawn: Boolean,
        isSparseEndgame: Boolean
    ): Map<PieceKind, Float> {
        val side = analysis.side ?: return emptyMap()
        val liveTemplates = calibratedTemplates
        val descriptor = analysis.descriptor24
        val out = LinkedHashMap<PieceKind, Float>(6)

        for (kind in PieceKind.entries) {
            if (disallowPawn && kind == PieceKind.PAWN) continue
            val fallbackTpl = PieceShapeTemplates.normalizedVectors24[kind]
            val fallbackSim = if (fallbackTpl != null) dotProduct(descriptor, fallbackTpl) else 0f
            val geomScore = PieceGeometricScorer.geometricShapeScore(kind, analysis, isSparseEndgame)

            val combined = if (liveTemplates.isNotEmpty()) {
                val liveTpl = liveTemplates[mapPiece(side, kind)]
                val oppLiveTpl = liveTemplates[mapPiece(side.opposite(), kind)]
                val liveSim = maxOf(
                    if (liveTpl != null) dotProduct(descriptor, liveTpl) else 0f,
                    if (oppLiveTpl != null) dotProduct(descriptor, oppLiveTpl) * 0.94f else 0f
                )
                if (liveSim > 0f) {
                    (liveSim * 0.86f + geomScore * 0.10f + fallbackSim * 0.04f).coerceIn(0f, 1f)
                } else {
                    scoreUncalibratedKind(kind, analysis, isSparseEndgame, fallbackSim, geomScore)
                }
            } else {
                scoreUncalibratedKind(kind, analysis, isSparseEndgame, fallbackSim, geomScore)
            }
            out[kind] = combined
        }
        return out
    }

    private fun scoreUncalibratedKind(
        kind: PieceKind,
        analysis: SquareAnalysis,
        isSparseEndgame: Boolean,
        fallbackSim: Float,
        geomScore: Float
    ): Float {
        val rawFallback = (fallbackSim * 0.40f + geomScore * 0.60f).coerceIn(0f, 1f)
        return if (PieceGeometricScorer.passesUncalibratedGeometricGate(kind, analysis, isSparseEndgame)) {
            rawFallback
        } else {
            (rawFallback * 0.25f).coerceIn(0f, 1f)
        }
    }

    private fun enforceSingleKingPerSide(
        grid: MutableList<MutableList<ChessPiece?>>,
        kingScores: Array<FloatArray>,
        kindScores: Array<Array<Map<PieceKind, Float>?>>
    ) {
        for (side in listOf(PlayerSide.WHITE, PlayerSide.BLACK)) {
            var bestKingRow = -1
            var bestKingCol = -1
            var bestKingScore = -1f
            var bestCandidateRow = -1
            var bestCandidateCol = -1
            var bestCandidateScore = -1f
            var currentKingCount = 0

            for (r in 0..7) {
                for (c in 0..7) {
                    val piece = grid[r][c] ?: continue
                    if (piece.side != side) continue
                    val kingScore = kingScores[r][c]
                    if (kingScore > bestCandidateScore) {
                        bestCandidateScore = kingScore
                        bestCandidateRow = r
                        bestCandidateCol = c
                    }
                    if (piece.kind != PieceKind.KING) continue
                    currentKingCount++
                    if (kingScore > bestKingScore) {
                        bestKingScore = kingScore
                        bestKingRow = r
                        bestKingCol = c
                    }
                }
            }

            if (currentKingCount == 0) {
                // Only infer a king on a square whose king score is credible. The previous code
                // promoted whichever side piece scored highest, which could turn a pawn into a king.
                if (bestCandidateRow >= 0 && bestCandidateScore >= MIN_MISSING_KING_SCORE) {
                    grid[bestCandidateRow][bestCandidateCol] = mapPiece(side, PieceKind.KING)
                }
                continue
            }

            if (bestKingRow < 0) continue

            for (r in 0..7) {
                for (c in 0..7) {
                    val piece = grid[r][c] ?: continue
                    if (piece.side != side || piece.kind != PieceKind.KING) continue
                    if (r == bestKingRow && c == bestKingCol) continue
                    // The non-king alternative with the highest classifier score is a far better
                    // demotion target than blindly assuming QUEEN or ROOK, which used to turn a
                    // misread knight into a queen. Drop the box when no alternative is credible.
                    val bestAlternative = kindScores[r][c]
                        ?.entries
                        ?.filter { it.key != PieceKind.KING }
                        ?.maxByOrNull { it.value }
                    grid[r][c] = if (bestAlternative != null && bestAlternative.value >= MIN_DEMOTION_KIND_SCORE) {
                        mapPiece(side, bestAlternative.key)
                    } else {
                        null
                    }
                }
            }
        }
    }

    private fun dotProduct(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        val len = minOf(a.size, b.size)
        for (i in 0 until len) sum += a[i] * b[i]
        return sum
    }

    private fun mapPiece(side: PlayerSide, kind: PieceKind): ChessPiece = when (side) {
        PlayerSide.WHITE -> when (kind) {
            PieceKind.PAWN -> ChessPiece.WHITE_PAWN
            PieceKind.KNIGHT -> ChessPiece.WHITE_KNIGHT
            PieceKind.BISHOP -> ChessPiece.WHITE_BISHOP
            PieceKind.ROOK -> ChessPiece.WHITE_ROOK
            PieceKind.QUEEN -> ChessPiece.WHITE_QUEEN
            PieceKind.KING -> ChessPiece.WHITE_KING
        }
        PlayerSide.BLACK -> when (kind) {
            PieceKind.PAWN -> ChessPiece.BLACK_PAWN
            PieceKind.KNIGHT -> ChessPiece.BLACK_KNIGHT
            PieceKind.BISHOP -> ChessPiece.BLACK_BISHOP
            PieceKind.ROOK -> ChessPiece.BLACK_ROOK
            PieceKind.QUEEN -> ChessPiece.BLACK_QUEEN
            PieceKind.KING -> ChessPiece.BLACK_KING
        }
    }

    companion object {
        private const val SPARSE_ENDGAME_MAX_PIECES = 12
        private const val MIN_MISSING_KING_SCORE = 0.30f
        private const val MIN_DEMOTION_KIND_SCORE = 0.16f
    }
}
