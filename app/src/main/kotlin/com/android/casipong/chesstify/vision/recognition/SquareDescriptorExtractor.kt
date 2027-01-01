package com.android.casipong.chesstify.vision.recognition

import com.android.casipong.chesstify.core.model.PlayerSide
import kotlin.math.roundToInt

internal class SquareAnalysis(
    val occupied: Boolean,
    val side: PlayerSide?,
    val meanFgLuma: Float,
    val fgRatio: Float,
    val areaRatio: Float,
    val fgHeightRatio: Float,
    val topWidthRatio: Float,
    val top15WidthRatio: Float,
    val top25WidthRatio: Float,
    val top35WidthRatio: Float,
    val midWidthRatio: Float,
    val baseWidthRatio: Float,
    val crownShoulderWidthRatio: Float,
    val topCrownPeakCount: Int,
    val horizontalAsymmetry: Float,
    val emptyConfidence: Float,
    val descriptor24: FloatArray,
    val isMoveHighlighted: Boolean = false
)

internal object SquareDescriptorExtractor {

    const val GRID_SIZE = PieceSilhouetteGeometry.GRID_SIZE
    const val DESCRIPTOR_LEN = PieceSilhouetteGeometry.DESCRIPTOR_LEN

    private const val HIGHLIGHT_RGB_DISTANCE_SQ = 32f * 32f
    private const val NORMAL_RGB_DISTANCE_SQ = 26f * 26f
    private const val EDGE_GRADIENT_THRESHOLD = 20f
    private const val MIN_OCCUPIED_FG_RATIO = 0.085f
    private const val MIN_OCCUPIED_EDGE_RATIO = 0.035f

    fun analyze(crop: SquareCrop): SquareAnalysis = extractSquareDescriptor(crop)

    fun extractSquareDescriptor(crop: SquareCrop): SquareAnalysis {
        val w = crop.width
        val h = crop.height
        val rgba = crop.rgbaBytes
        if (w < 8 || h < 8 || rgba.size < w * h * 4) {
            return emptyAnalysis(0f, isHighlighted = false)
        }

        val pixelCount = w * h
        val rPlane = IntArray(pixelCount)
        val gPlane = IntArray(pixelCount)
        val bPlane = IntArray(pixelCount)
        val lumaPlane = IntArray(pixelCount)
        for (i in 0 until pixelCount) {
            val idx = i * 4
            val r = rgba[idx].toInt() and 0xFF
            val g = rgba[idx + 1].toInt() and 0xFF
            val b = rgba[idx + 2].toInt() and 0xFF
            rPlane[i] = r
            gPlane[i] = g
            bPlane[i] = b
            lumaPlane[i] = (77 * r + 150 * g + 29 * b) shr 8
        }

        val (bgR, bgG, bgB) = SquarePixelSampling.estimateOuterCornerBackground(rPlane, gPlane, bPlane, w, h)
        val bgLuma = (77 * bgR + 150 * bgG + 29 * bgB) shr 8
        val bgChroma = SquarePixelSampling.pixelChroma(bgR, bgG, bgB)
        val isHighlightedSquare = SquarePixelSampling.isBackgroundHighlight(bgR, bgG, bgB)
        val rgbThresholdSq = if (isHighlightedSquare) HIGHLIGHT_RGB_DISTANCE_SQ else NORMAL_RGB_DISTANCE_SQ
        val allowDarkOutlineFg = bgLuma >= SquarePixelSampling.BRIGHT_BG_OUTLINE_GUARD_LUMA
        val binaryFg = BooleanArray(pixelCount)

        val xStart = (w * 0.14f).roundToInt().coerceIn(1, w - 2)
        val xEnd = (w * 0.86f).roundToInt().coerceIn(xStart + 1, w - 1)
        val yStart = (h * 0.14f).roundToInt().coerceIn(1, h - 2)
        val yEnd = (h * 0.86f).roundToInt().coerceIn(yStart + 1, h - 1)
        val innerArea = ((xEnd - xStart) * (yEnd - yStart)).coerceAtLeast(1)

        var fgCount = 0
        var edgeCount = 0
        var nonDotCount = 0

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val p = rowOff + x
                val r = rPlane[p]
                val g = gPlane[p]
                val b = bPlane[p]
                val luma = lumaPlane[p]
                val isOverlayTint = SquarePixelSampling.isOverlayIndicatorTint(r, g, b)

                val dr = r - bgR
                val dg = g - bgG
                val db = b - bgB
                val distSq = (dr * dr + dg * dg + db * db).toFloat()
                val pxChroma = SquarePixelSampling.pixelChroma(r, g, b)
                val chromaDrop = (bgChroma - pxChroma).toFloat()

                // On warm yellow/olive or green highlight squares, off-white piece crowns (luma >= 205,
                // chroma < 25) keep full silhouette via chroma drop (>= 18f) and dark outlines (luma <= 95).
                val passesChromaDrop = isHighlightedSquare &&
                    chromaDrop >= SquarePixelSampling.HIGHLIGHT_CHROMA_DROP_THRESHOLD &&
                    ((luma >= SquarePixelSampling.OFF_WHITE_LUMA_THRESHOLD &&
                        pxChroma < SquarePixelSampling.OFF_WHITE_MAX_CHROMA) ||
                        (luma >= SquarePixelSampling.WHITE_FILL_LUMA_THRESHOLD && pxChroma < 32))
                val passesDarkOutline = allowDarkOutlineFg && luma <= SquarePixelSampling.DARK_OUTLINE_FG_LUMA
                val isFg = !isOverlayTint && (distSq >= rgbThresholdSq || passesChromaDrop || passesDarkOutline)

                if (isFg) {
                    binaryFg[p] = true
                }

                if (x in xStart until xEnd && y in yStart until yEnd) {
                    if (isFg) {
                        fgCount++
                        nonDotCount++
                    }
                    if (SquarePixelSampling.computeLocalGradient(lumaPlane, rPlane, gPlane, bPlane, x, y, w) > EDGE_GRADIENT_THRESHOLD) {
                        edgeCount++
                    }
                }
            }
        }

        val fgRatio = fgCount.toFloat() / innerArea
        val edgeRatio = edgeCount.toFloat() / innerArea
        if (fgRatio < MIN_OCCUPIED_FG_RATIO || edgeRatio < MIN_OCCUPIED_EDGE_RATIO || nonDotCount < 8) {
            val ratioScore = (fgRatio / MIN_OCCUPIED_FG_RATIO).coerceIn(0f, 1f)
            return emptyAnalysis((1f - ratioScore).coerceIn(0.6f, 1.0f), isHighlightedSquare)
        }

        val (side, effectiveMeanLuma) = SquarePixelSampling.classifyPieceColorInInner64(
            binaryFg = binaryFg,
            lumaPlane = lumaPlane,
            rPlane = rPlane,
            gPlane = gPlane,
            bPlane = bPlane,
            w = w,
            h = h,
            bgLuma = bgLuma
        )

        if (side == PlayerSide.WHITE && bgLuma >= SquarePixelSampling.LIGHT_SQUARE_LUMA_THRESHOLD) {
            val initialBounds = PieceSilhouetteGeometry.computeTightBounds(binaryFg, w, h)
            SquarePixelSampling.fillWhiteEnclosedInterior(binaryFg, lumaPlane, rPlane, gPlane, bPlane, w, initialBounds)
        }

        var filledFgPixels = 0
        for (b in binaryFg) if (b) filledFgPixels++
        val fullCellW = crop.cellBounds.width().takeIf { it > 0 } ?: w
        val fullCellH = crop.cellBounds.height().takeIf { it > 0 } ?: h
        val areaRatio = (filledFgPixels.toFloat() / (fullCellW * fullCellH).coerceAtLeast(1)).coerceIn(0f, 1f)

        val (descriptor24, geom) = PieceSilhouetteGeometry.buildTightBinaryDescriptor24(binaryFg, w, h)
        val pieceHeightRatio = ((geom.pieceBottom - geom.pieceTop).toFloat() / fullCellH).coerceIn(0f, 1f)

        return SquareAnalysis(
            occupied = true,
            side = side,
            meanFgLuma = effectiveMeanLuma,
            fgRatio = fgRatio,
            areaRatio = areaRatio,
            fgHeightRatio = pieceHeightRatio,
            topWidthRatio = geom.topWidthRatio,
            top15WidthRatio = geom.top15WidthRatio,
            top25WidthRatio = geom.top25WidthRatio,
            top35WidthRatio = geom.top35WidthRatio,
            midWidthRatio = geom.midWidthRatio,
            baseWidthRatio = geom.baseWidthRatio,
            crownShoulderWidthRatio = geom.crownShoulderWidthRatio,
            topCrownPeakCount = geom.topCrownPeakCount,
            horizontalAsymmetry = geom.horizontalAsymmetry,
            emptyConfidence = 0f,
            descriptor24 = descriptor24,
            isMoveHighlighted = isHighlightedSquare
        )
    }

    private fun emptyAnalysis(confidence: Float, isHighlighted: Boolean = false) = SquareAnalysis(
        occupied = false,
        side = null,
        meanFgLuma = 0f,
        fgRatio = 0f,
        areaRatio = 0f,
        fgHeightRatio = 0f,
        topWidthRatio = 0f,
        top15WidthRatio = 0f,
        top25WidthRatio = 0f,
        top35WidthRatio = 0f,
        midWidthRatio = 0f,
        baseWidthRatio = 0f,
        crownShoulderWidthRatio = 0f,
        topCrownPeakCount = 0,
        horizontalAsymmetry = 0f,
        emptyConfidence = confidence,
        descriptor24 = FloatArray(0),
        isMoveHighlighted = isHighlighted
    )

    fun normalizeL2(vec: FloatArray): FloatArray = PieceSilhouetteGeometry.normalizeL2(vec)
}
