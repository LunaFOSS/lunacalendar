package com.lunacalendar.app.model

import com.lunacalendar.core.Event

enum class MarkerKind(val label: String) {
    SYSTEM("System"), PRIVATE("Private"), ENCRYPTED("Encrypted"), HOLIDAY("Holiday")
}

enum class MarkerStyle(val label: String) {
    COMPACT("Compact"), FULL_ICONS("Full icons"), CORNERS("Corners"), BACKGROUNDS("Backgrounds"), HIDDEN("Hidden")
}

val Event.markerKind: MarkerKind get() = when {
    holidayKey != null -> MarkerKind.HOLIDAY
    encrypted -> MarkerKind.ENCRYPTED
    isPrivate -> MarkerKind.PRIVATE
    else -> MarkerKind.SYSTEM
}

// Keep overrides nullable. An explicit choice stays put even when it happens
// to match the default, while a null choice tracks future default changes.
data class EventMarkers(
    val defaultStyle: MarkerStyle = MarkerStyle.COMPACT,
    val privateStyle: MarkerStyle? = null,
    val encryptedStyle: MarkerStyle? = null,
    val holidayStyle: MarkerStyle? = null,
) {
    fun style(kind: MarkerKind): MarkerStyle = when (kind) {
        MarkerKind.SYSTEM -> MarkerStyle.HIDDEN
        MarkerKind.PRIVATE -> privateStyle ?: defaultStyle
        MarkerKind.ENCRYPTED -> encryptedStyle ?: defaultStyle
        MarkerKind.HOLIDAY -> holidayStyle ?: defaultStyle
    }

    val hasOverrides get() = privateStyle != null || encryptedStyle != null || holidayStyle != null
}

// Full icons adds its own symbol beside the dots. Hidden still shows that
// there is an event on the day, using the normal round dot.
internal fun EventMarkers.dotKind(kind: MarkerKind): MarkerKind = when (style(kind)) {
    MarkerStyle.HIDDEN, MarkerStyle.FULL_ICONS -> MarkerKind.SYSTEM
    else -> kind
}

// Represent each shape on crowded days before spending space on repeats.
// Retain the original order and colors for the events that fit.
internal inline fun <T> List<T>.visibleDots(limit: Int, kind: (T) -> MarkerKind): List<T> {
    if (size <= limit) return this
    if (limit <= 0) return emptyList()
    val seen = mutableSetOf<MarkerKind>()
    for (item in this) if (seen.add(kind(item)) && seen.size == limit) break
    var extra = limit - seen.size
    return buildList(limit) {
        for (item in this@visibleDots) {
            if (seen.remove(kind(item)) || extra-- > 0) add(item)
            if (size == limit) break
        }
    }
}
