package com.lunacalendar.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.lunacalendar.app.model.CustomTheme

// The point where white and black give the same contrast against an opaque background.
internal fun Color.usesLightInk() = luminance() < .17913f

private fun Color.ink() = if (usesLightInk()) Color.White else Color.Black
private fun Color.mix(other: Color, amount: Float) = other.copy(alpha = amount).compositeOver(this)

private fun contrast(a: Float, b: Float) = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)

// Keep the chosen color if possible. Otherwise find the smallest mix toward a known
// readable color. Check the rounded sRGB result, since widgets also use 8-bit colors.
private inline fun Color.adjust(towards: Color, accepts: (Float) -> Boolean): Color {
    if (accepts(luminance())) return this
    var low = 0f
    var high = 1f
    repeat(10) {
        val mid = (low + high) / 2
        if (accepts(mix(towards, mid).luminance())) high = mid else low = mid
    }
    return mix(towards, high)
}

internal fun ColorScheme.customColors(theme: CustomTheme): ColorScheme {
    val background = Color(theme.background)
    val ink = background.ink()
    val inkLevel = ink.luminance()
    // Material uses the same onSurface color for the page, rows, dialogs and menus.
    // Keep the exact background and bring any conflicting card colors into range.
    fun surface(value: Color) = value.adjust(background) { contrast(it, inkLevel) >= 4.5f }
    val cards = surface(theme.cards?.let(::Color) ?: background.mix(ink, .06f))
    val low = surface(background.mix(cards, .55f))
    val high = surface(cards.mix(ink, .035f))
    val highest = surface(cards.mix(ink, .08f))
    val levels = listOf(background, low, cards, high, highest).map { it.luminance() }
    fun foreground(value: Color, minimum: Float = 4.5f) = value.adjust(ink) { level ->
        levels.all { contrast(it, level) >= minimum }
    }
    val text = foreground(theme.text?.let(::Color) ?: onSurface)
    val accent = foreground(theme.accent?.let(::Color) ?: primary)
    val secondary = foreground(accent.mix(text, .35f))
    val selected = background.mix(accent, .28f)
    val secondaryFill = background.mix(secondary, .22f)
    val danger = foreground(error)
    val dangerFill = background.mix(danger, .22f)
    return copy(
        background = background, onBackground = text, surface = background, onSurface = text,
        surfaceContainerLowest = background, surfaceContainerLow = low, surfaceContainer = cards,
        surfaceContainerHigh = high, surfaceContainerHighest = highest,
        surfaceBright = if (ink == Color.White) highest else background,
        surfaceDim = if (ink == Color.White) background else highest,
        surfaceVariant = high, onSurfaceVariant = foreground(text.mix(background, .25f)),
        outline = foreground(text.mix(background, .48f), 3f), outlineVariant = background.mix(text, .21f),
        primary = accent, onPrimary = accent.ink(), surfaceTint = accent,
        primaryContainer = selected, onPrimaryContainer = selected.ink(),
        secondary = secondary, onSecondary = secondary.ink(),
        secondaryContainer = secondaryFill, onSecondaryContainer = secondaryFill.ink(),
        tertiary = secondary, onTertiary = secondary.ink(),
        tertiaryContainer = secondaryFill, onTertiaryContainer = secondaryFill.ink(),
        error = danger, onError = danger.ink(), errorContainer = dangerFill, onErrorContainer = dangerFill.ink(),
        inverseSurface = text, inverseOnSurface = background,
        inversePrimary = accent.adjust(background) { contrast(it, text.luminance()) >= 4.5f },
    )
}
