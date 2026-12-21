package com.lunacalendar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.MarkerKind
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.model.dotKind

@Composable
internal fun MarkerSettingsLink(markers: EventMarkers?, enabled: Boolean = true, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(enabled = enabled, role = Role.Button, onClick = open)
        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Event markers", Modifier.weight(1f))
        val summary = when {
            markers == null -> "Follow app"
            markers.hasOverrides -> "Custom"
            else -> markers.defaultStyle.label
        }
        Text(summary, color = MaterialTheme.colorScheme.primary)
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun MarkerSettings(markers: EventMarkers, back: () -> Unit, update: (EventMarkers) -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Event markers", false, back)
        Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            MarkerPreview(markers)
            MarkerControls(markers, update)
            StorageNote("Widgets follow these settings unless customized. Hiding a marker leaves the event visible.")
        }
    }
}

@Composable
internal fun MarkerControls(markers: EventMarkers, update: (EventMarkers) -> Unit) {
    Section("Default style") {
        Column(Modifier.selectableGroup()) {
            for (style in MarkerStyle.entries) {
                val checked = markers.defaultStyle == style
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(checked, role = Role.RadioButton) {
                        if (!checked) update(markers.copy(defaultStyle = style))
                    }.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(checked, null)
                    Text(style.label)
                }
            }
        }
    }
    Section("By event type") {
        val styles = listOf(null) + MarkerStyle.entries
        val name = { style: MarkerStyle? -> style?.label ?: "Use default" }
        Option("Private", styles, markers.privateStyle, name) { update(markers.copy(privateStyle = it)) }
        Option("Encrypted", styles, markers.encryptedStyle, name) { update(markers.copy(encryptedStyle = it)) }
        Option("Holiday", styles, markers.holidayStyle, name) { update(markers.copy(holidayStyle = it)) }
        if (markers.hasOverrides) {
            TextButton({ update(EventMarkers(markers.defaultStyle)) }, Modifier.padding(start = 4.dp)) {
                Text("Clear overrides")
            }
        }
    }
}

@Composable
internal fun MarkerPreview(markers: EventMarkers, fullMonth: Boolean = true, month: Boolean = true) {
    val color = MaterialTheme.colorScheme.primary
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val style = MaterialTheme.typography.labelMedium
            if (fullMonth) Text("Full month", Modifier.weight(1f), color = colors.onSurfaceVariant, style = style)
            if (month) Text("Month", Modifier.width(74.dp), color = colors.onSurfaceVariant, style = style, textAlign = TextAlign.Center)
            Text("Agenda", Modifier.weight(1.25f), color = colors.onSurfaceVariant, style = style)
        }
        for (kind in MarkerKind.entries) {
            val style = markers.style(kind)
            Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = kind.label + ", " + style.label },
                verticalAlignment = Alignment.CenterVertically) {
                if (fullMonth) MarkerSample(kind, style, kind.label, color, Modifier.weight(1f))
                if (month) Row(Modifier.width(74.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    if (style == MarkerStyle.FULL_ICONS && (kind == MarkerKind.PRIVATE || kind == MarkerKind.ENCRYPTED)) {
                        FullDayIcon(kind)
                    }
                    DayDot(markers.dotKind(kind), color)
                }
                AgendaLabel(kind, style, color, kind.label, "", Modifier.weight(1.25f), sample = true)
                AgendaEndMarker(kind, style)
            }
        }
    }
}
