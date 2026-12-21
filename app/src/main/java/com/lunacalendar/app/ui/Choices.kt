package com.lunacalendar.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.Accent
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.ThemeMode
import kotlin.math.roundToInt

@Composable
internal fun ChoiceMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 184.dp, max = 308.dp),
        shape = RoundedCornerShape(18.dp), containerColor = scheme.surfaceContainerLow,
        shadowElevation = 6.dp, border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = .6f)),
        content = content)
}

@Composable
internal fun ChoiceItem(label: String, selected: Boolean? = null, icon: ImageVector? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (selected == true) scheme.onSecondaryContainer else scheme.onSurface
    val action = if (selected == null) Modifier.clickable(role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, onClick = onClick, role = Role.RadioButton)
    Row(Modifier.padding(horizontal = 6.dp).fillMaxWidth().heightIn(min = 48.dp)
        .clip(MaterialTheme.shapes.medium)
        .background(if (selected == true) scheme.secondaryContainer else Color.Transparent)
        .then(action)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = tint)
        Text(label, Modifier.weight(1f), color = tint, style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected == true) FontWeight.SemiBold else FontWeight.Normal)
        if (selected == true) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = tint)
        else if (selected != null) Spacer(Modifier.width(18.dp))
    }
}

@Composable
internal fun <T> InlineChoices(options: List<T>, value: T, title: (T) -> String, enabled: Boolean = true,
    select: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup().clip(MaterialTheme.shapes.medium)
        .background(scheme.surfaceContainerHighest).padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
        options.forEach { option ->
            val selected = value == option
            Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(MaterialTheme.shapes.small)
                .background(if (selected) scheme.surfaceContainerLowest else Color.Transparent)
                .selectable(selected, enabled, role = Role.RadioButton) { select(option) }
                .padding(horizontal = 4.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                Text(title(option), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) scheme.primary else scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AppearanceOptions(prefs: Preferences, update: (Preferences) -> Unit) {
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LunaColors(prefs.theme.name, ThemeMode.entries.map { it.name },
            { update(prefs.copy(theme = ThemeMode.valueOf(it))) },
            prefs.accent.name, if (prefs.theme == ThemeMode.CUSTOM) emptyList() else Accent.entries.map { it.name },
            { update(prefs.copy(accent = Accent.valueOf(it))) })
        if (prefs.theme == ThemeMode.CUSTOM) {
            CustomThemeEditor(prefs) { update(prefs.copy(customTheme = it)) }
        }
        LunaInterfaceSize(prefs.interfaceSize / 100f) {
            update(prefs.copy(interfaceSize = (it * 100).roundToInt().coerceIn(80, 140)))
        }
    }
}
