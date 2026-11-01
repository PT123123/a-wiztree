package com.mediaguardian.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Palette for the whole app. The background is a vertical gradient from a near-black surface down
 * into deep blue (#0A2442), so every full-screen surface reads as one material rather than a flat
 * panel; see [GradientBackground].
 */
object Palette {
    val SurfaceTop = Color(0xFF0B1020)
    val SurfaceBottom = Color(0xFF0A2442)
    val SurfaceRaised = Color(0xFF14233C)
    val SurfaceSunken = Color(0xFF071426)

    val Primary = Color(0xFF4FD1C5)
    val PrimaryDim = Color(0xFF2B8C85)
    val Secondary = Color(0xFF7C9CF5)
    val Tertiary = Color(0xFFF2A65A)

    val OnSurface = Color(0xFFE9F1F8)
    val OnSurfaceMuted = Color(0xFF93A6BC)
    val OnSurfaceFaint = Color(0xFF5C7088)

    val Danger = Color(0xFFF2656B)
    val Warning = Color(0xFFF2C14E)
    val Success = Color(0xFF5FD08A)

    /** Treemap heat scale, largest to smallest; kept here so the legend and cells agree. */
    val treemapRamp = listOf(
        Color(0xFF4FD1C5),
        Color(0xFF3BA5C9),
        Color(0xFF4F7FD1),
        Color(0xFF6A5AC0),
        Color(0xFF8F4FA8),
        Color(0xFFB2497E),
        Color(0xFFC9484F),
    )

    /** Colours a cell by how large it is relative to its siblings, so hue is a second size cue. */
    fun treemapColor(rank: Int, total: Int): Color {
        if (total <= 1) return treemapRamp.first()
        val position = (rank.toFloat() / total.toFloat() * (treemapRamp.size - 1)).toInt()
        return treemapRamp[position.coerceIn(treemapRamp.indices)]
    }
}
