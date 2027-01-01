package com.android.casipong.chesstify.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Stitch Mission Control dark instrumentation palette for the main 3-tab setup & board UI.
 */
object MissionControlColors {
    val Primary = Color(0xFF4EDEA3)
    val OnPrimary = Color(0xFF003824)
    val PrimaryContainer = Color(0xFF10B981)
    val OnPrimaryContainer = Color(0xFF002113)

    val Secondary = Color(0xFF7BD0FF)
    val OnSecondary = Color(0xFF00354A)
    val SecondaryContainer = Color(0xFF00A6E0)
    val OnSecondaryContainer = Color(0xFF001E2C)

    val Tertiary = Color(0xFFFFB3AF)
    val OnTertiary = Color(0xFF650911)
    val TertiaryContainer = Color(0xFFFC7C78)
    val OnTertiaryContainer = Color(0xFF410005)

    val Error = Color(0xFFFFB4AB)
    val OnError = Color(0xFF690005)

    val Background = Color(0xFF0B0F12)
    val OnBackground = Color(0xFFE0E3E7)
    val Surface = Color(0xFF101417)
    val SurfaceContainerLowest = Color(0xFF0B0F12)
    val SurfaceContainerLow = Color(0xFF181C1F)
    val SurfaceContainer = Color(0xFF1C2023)
    val SurfaceContainerHigh = Color(0xFF262A2E)
    val SurfaceContainerHighest = Color(0xFF313539)
    val SurfaceVariant = Color(0xFF26332C)

    val OnSurface = Color(0xFFE0E3E7)
    val OnSurfaceVariant = Color(0xFFA8ABB0)
    val Outline = Color(0xFF86948A)
    val OutlineVariant = Color(0xFF2D3134)
    val InverseSurface = Color(0xFFE0E3E7)
    val InverseOnSurface = Color(0xFF181C1F)
}

/**
 * Dark Liquid Glass tokens preserved for the translucent floating WindowManager overlay
 * (`Color(0xCC0F172A)` surface + `1.dp` `Color(0x4D38BDF8)` highlight border) and Canvas board.
 */
object LiquidGlassColors {
    val BackgroundDeep = Color(0xFF0B0F12)
    val BackgroundSlate = Color(0xFF101417)

    val GlassSurface = Color(0xCC0F172A)
    val GlassSurfaceElevated = Color(0xE6162033)
    val GlassBorderCyan = Color(0x4D38BDF8)
    val GlassSpecularHighlight = Color(0x22FFFFFF)

    val CyanAccent = Color(0xFF38BDF8)
    val CyanGlow = Color(0x6638BDF8)
    val EmeraldAccent = Color(0xFF4EDEA3)
    val AmberPonder = Color(0xFFFBBF24)
    val RoseDanger = Color(0xFFFC7C78)

    val TextPrimary = Color(0xFFE0E3E7)
    val TextSecondary = Color(0xFFA8ABB0)
    val TextMuted = Color(0xFF86948A)

    // Tactical Chessboard & Piece tokens
    val BoardLightSquare = Color(0xFF323940)
    val BoardDarkSquare = Color(0xFF181C1F)
    val BoardSelectedSquare = Color(0x6600A6E0)
    val BoardLastMoveSquare = Color(0x3D4EDEA3)
    val BoardCheckSquare = Color(0x88FC7C78)
    val BoardLegalDot = Color(0xCC7BD0FF)

    val WhitePieceFill = Color(0xFFF1F5F9)
    val WhitePieceStroke = Color(0xFF0B0F12)
    val BlackPieceFill = Color(0xFF0D1115)
    val BlackPieceStroke = Color(0xFFA8ABB0)

    val BestMoveArrow = Color(0xD900A6E0)

    val EvalBarWhite = Color(0xFFE0E3E7)
    val EvalBarBlack = Color(0xFF181C1F)
}
