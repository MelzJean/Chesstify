package com.android.casipong.chesstify.vision.recognition

import kotlin.math.abs

/**
 * Pure 1D 9-line comb candidate search and `±3px` boundary refinement helpers for [BoardLocator].
 */
internal object BoardCombSearch {

    fun findHorizontalCandidates(
        colEdges: FloatArray,
        frameWidth: Int,
        minSize: Int,
        maxSize: Int,
        step: Int
    ): List<Triple<Int, Int, Float>> {
        val candidates = ArrayList<Triple<Int, Int, Float>>()
        var size = maxSize.coerceAtMost(frameWidth)
        val xStep = step.coerceAtLeast(2)
        while (size >= minSize) {
            val maxLeft = frameWidth - size
            var left = 0
            while (left <= maxLeft) {
                val score = BoardGridScorer.sampleGridLineEnergy(colEdges, left, size, frameWidth)
                candidates.add(Triple(left, size, score))
                left += xStep
            }
            size -= step
        }
        candidates.sortByDescending { it.third }
        return candidates.take(6)
    }

    fun findVerticalGridCandidates(
        rowEdges: FloatArray,
        rowAltSignal: FloatArray,
        frameHeight: Int,
        boardSize: Int
    ): List<Pair<Int, Float>> {
        val maxTop = frameHeight - boardSize
        if (maxTop <= 0) {
            return listOf(0 to BoardGridScorer.sampleGridLineEnergy(rowEdges, 0, boardSize, frameHeight))
        }

        val yStep = (boardSize / 48).coerceIn(2, 4)
        val scored = ArrayList<Pair<Int, Float>>()
        var top = 0
        while (top <= maxTop) {
            val gridScore = BoardGridScorer.sampleGridLineEnergy(rowEdges, top, boardSize, frameHeight)
            val envScore = BoardGridScorer.scoreBandEnvelope(rowAltSignal, rowEdges, top, boardSize, frameHeight) * 35f
            scored.add(top to (gridScore + envScore))
            top += yStep
        }
        scored.sortByDescending { it.second }

        val minSeparation = (boardSize / 16).coerceIn(10, 22)
        val peaks = ArrayList<Pair<Int, Float>>(5)
        for (candidate in scored) {
            if (peaks.none { abs(it.first - candidate.first) < minSeparation }) {
                peaks.add(candidate)
                if (peaks.size >= 5) break
            }
        }
        return peaks
    }

    fun refineOffset(
        edges: FloatArray,
        limit: Int,
        approxStart: Int,
        boardSize: Int
    ): Int {
        val maxStart = (limit - boardSize).coerceAtLeast(0)
        var bestStart = approxStart.coerceIn(0, maxStart)
        var bestScore = -1f
        for (s in (approxStart - 3).coerceAtLeast(0)..(approxStart + 3).coerceAtMost(maxStart)) {
            val score = BoardGridScorer.sampleGridLineEnergy(edges, s, boardSize, limit)
            if (score > bestScore) {
                bestScore = score
                bestStart = s
            }
        }
        return bestStart
    }

    fun combPairEnergy(
        colEdges: FloatArray,
        rowEdges: FloatArray,
        left: Int,
        top: Int,
        size: Int,
        width: Int,
        height: Int
    ): Float =
        BoardGridScorer.sampleGridLineEnergy(colEdges, left, size, width) +
            BoardGridScorer.sampleGridLineEnergy(rowEdges, top, size, height)
}
