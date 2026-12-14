package com.ardia.android.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

internal fun readableTabTint(tone: Color?, surface: Color, title: Color, detail: Color): Color {
    val tint = tone?.let { it.copy(alpha = it.alpha * 0.18f).compositeOver(surface) } ?: return surface
    return if (textContrast(title, tint) >= 4.5f && textContrast(detail, tint) >= 4.5f) tint else surface
}

internal fun textContrast(ink: Color, surface: Color): Float {
    val foreground = ink.compositeOver(surface).luminance()
    val background = surface.luminance()
    return (maxOf(foreground, background) + 0.05f) / (minOf(foreground, background) + 0.05f)
}
