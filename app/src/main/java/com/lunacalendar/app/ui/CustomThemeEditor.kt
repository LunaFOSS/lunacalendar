package com.lunacalendar.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lunacalendar.app.model.CustomTheme
import com.lunacalendar.app.model.Preferences
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class ThemeColor(val label: String) {
    BACKGROUND("Background"), CARDS("Cards"), ACCENT("Accent"), TEXT("Text");

    fun requested(theme: CustomTheme): Int? = when (this) {
        BACKGROUND -> theme.background
        CARDS -> theme.cards
        ACCENT -> theme.accent
        TEXT -> theme.text
    }

    fun displayed(colors: ColorScheme): Int = when (this) {
        BACKGROUND -> colors.background
        CARDS -> colors.surfaceContainer
        ACCENT -> colors.primary
        TEXT -> colors.onSurface
    }.toArgb()

    fun change(theme: CustomTheme, color: Int?): CustomTheme = when (this) {
        BACKGROUND -> theme.copy(background = color ?: CustomTheme().background)
        CARDS -> theme.copy(cards = color)
        ACCENT -> theme.copy(accent = color)
        TEXT -> theme.copy(text = color)
    }
}

private val neutrals = listOf(
    "Black" to Color.Black.toArgb(),
    "Charcoal" to CustomTheme().background,
    "Gray" to 0xff77797e.toInt(),
    "Paper" to 0xfff6f2e9.toInt(),
    "White" to Color.White.toArgb(),
)

@Composable
internal fun CustomThemeEditor(prefs: Preferences, update: (CustomTheme) -> Unit) {
    val theme = prefs.customTheme
    val colors = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf<ThemeColor?>(null) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Colors", Modifier.weight(1f))
        TextButton({ update(CustomTheme()) }, enabled = theme != CustomTheme()) { Text("Reset") }
    }
    for (pair in ThemeColor.entries.chunked(2)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (field in pair) {
                val effective = field.displayed(colors)
                Row(Modifier.weight(1f).heightIn(min = 58.dp).clip(MaterialTheme.shapes.medium)
                    .background(colors.surface).clickable { editing = field }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Swatch(effective)
                    Column(Modifier.weight(1f)) {
                        Text(field.label, style = MaterialTheme.typography.bodyMedium)
                        Text(if (field.requested(theme) == null) "Auto" else effective.hex(),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
    editing?.let { field ->
        val context = LocalContext.current
        val close = { editing = null }
        Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.widthIn(max = 876.dp).fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.extraLarge) {
                EventColorPicker(field.requested(theme) ?: field.displayed(colors),
                    onApply = { update(field.change(theme, it)); close() },
                    onDismiss = close, title = field.label,
                    extraSwatches = neutrals) { value ->
                    val preview = remember(prefs, value) {
                        lunaColors(context, prefs.copy(customTheme = field.change(theme, value)), systemDark = false)
                    }
                    ThemePreview(preview, adjusted = field.displayed(preview) != value)
                }
            }
        }
    }
}

@Composable
private fun ThemePreview(colors: ColorScheme, adjusted: Boolean) {
    val today = remember { LocalDate.now() }
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(colors.surface)
        .border(1.dp, colors.outlineVariant, MaterialTheme.shapes.medium).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(34.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
            Text(today.dayOfMonth.toString(), color = colors.onPrimary)
        }
        Column(Modifier.weight(1f).background(colors.surfaceContainer, MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 4.dp)) {
            Text(today.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)), color = colors.onSurface)
            Text(if (adjusted) "Adjusted for contrast" else "Today", color = colors.primary,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
