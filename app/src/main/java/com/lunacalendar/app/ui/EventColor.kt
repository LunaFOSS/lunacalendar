package com.lunacalendar.app.ui

import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

private val swatches = listOf(
    "Red" to 0xffcc4343.toInt(),
    "Orange" to 0xffdc6f22.toInt(),
    "Amber" to 0xffce9414.toInt(),
    "Green" to 0xff408443.toInt(),
    "Teal" to 0xff00857b.toInt(),
    "Blue" to 0xff3277c8.toInt(),
    "Indigo" to 0xff575dc3.toInt(),
    "Violet" to 0xff9353b6.toInt(),
    "Rose" to 0xffc74679.toInt(),
    "Slate" to 0xff607481.toInt(),
)

internal fun Int.hex() = String.format(Locale.ROOT, "#%06X", this and 0xffffff)

internal fun parseEventColor(text: String): Int? {
    val digits = text.trim().removePrefix("#")
    if (digits.length != 3 && digits.length != 6) return null
    if (digits.any { it.digitToIntOrNull(16) == null }) return null
    val rgb = if (digits.length == 3) digits.map { "$it$it" }.joinToString("") else digits
    return rgb.toInt(16) or 0xff000000.toInt()
}

@Composable
internal fun EventColorButton(value: Int?, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics {
        contentDescription = "Event color"
        stateDescription = value?.hex() ?: "Default"
    }) {
        Swatch(value)
    }
}

@Composable
internal fun Swatch(value: Int?, checked: Boolean = false) {
    val color = if (value == null) MaterialTheme.colorScheme.primary else Color(value)
    Box(Modifier.size(24.dp).background(color, CircleShape)
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .25f), CircleShape),
        contentAlignment = Alignment.Center) {
        if (checked) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp),
            tint = if (color.luminance() > .18f) Color.Black else Color.White)
    }
}

@Composable
internal fun EventColorPicker(
    initial: Int?, onApply: (Int?) -> Unit, onDismiss: () -> Unit, title: String = "Event color",
    extraSwatches: List<Pair<String, Int>> = emptyList(),
    preview: (@Composable (Int) -> Unit)? = null,
) {
    val default = MaterialTheme.colorScheme.primary.toArgb()
    var point by remember(initial) { mutableStateOf(hsv(initial ?: default)) }
    var hex by remember(initial) { mutableStateOf(initial?.hex().orEmpty()) }
    val picked = parseEventColor(hex)
    fun type(value: String) {
        if (value.length > 12) return
        hex = value
        parseEventColor(value)?.let { point = hsv(it, point.hue) }
    }
    fun select(value: Hsv) {
        point = value
        hex = Color.hsv(value.hue, value.saturation, value.brightness).toArgb().hex()
    }
    BackHandler(onBack = onDismiss)
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 380.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            preview?.invoke(picked ?: initial ?: default)
            ColorPlane(point, ::select)
            HueStrip(point, ::select)
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 5,
                horizontalArrangement = Arrangement.SpaceEvenly) {
                for ((name, color) in extraSwatches + swatches) {
                    IconButton(onClick = { type(color.hex()) }, modifier = Modifier.semantics {
                        contentDescription = name
                        selected = color == picked
                    }) {
                        Swatch(color, color == picked)
                    }
                }
            }
            OutlinedTextField(hex, ::type, Modifier.fillMaxWidth(), label = { Text("Hex color") },
                placeholder = { Text("#RRGGBB") }, singleLine = true, isError = hex.isNotBlank() && picked == null,
                trailingIcon = { if (picked != null) Swatch(picked) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii,
                    autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (picked != null) onApply(picked) }))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { onApply(null) }) { Text("Default") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = { onApply(picked) }, enabled = picked != null) { Text("Apply") }
            }
        }
    }
}

private data class Hsv(val hue: Float, val saturation: Float, val brightness: Float)

private fun hsv(color: Int, previousHue: Float = 0f): Hsv {
    val values = FloatArray(3)
    AndroidColor.colorToHSV(color, values)
    return Hsv(if (values[1] == 0f) previousHue else values[0], values[1], values[2])
}

@Composable
private fun ColorPlane(point: Hsv, change: (Hsv) -> Unit) {
    val shape = MaterialTheme.shapes.medium
    val hue = Color.hsv(point.hue, 1f, 1f)
    val across = remember(hue) { Brush.horizontalGradient(listOf(Color.White, hue)) }
    val down = remember { Brush.verticalGradient(listOf(Color.Transparent, Color.Black)) }
    val modifier = Modifier.fillMaxWidth().aspectRatio(1.9f).clip(shape).semantics {
        contentDescription = "Saturation and brightness"
        stateDescription = "${(point.saturation * 100).roundToInt()}%, ${(point.brightness * 100).roundToInt()}%"
        fun adjust(label: String, saturation: Float, brightness: Float) = CustomAccessibilityAction(label) {
            change(point.copy(saturation = saturation.coerceIn(0f, 1f), brightness = brightness.coerceIn(0f, 1f)))
            true
        }
        customActions = listOf(
            adjust("Increase saturation", point.saturation + .05f, point.brightness),
            adjust("Decrease saturation", point.saturation - .05f, point.brightness),
            adjust("Increase brightness", point.saturation, point.brightness + .05f),
            adjust("Decrease brightness", point.saturation, point.brightness - .05f),
        )
    }
    ColorSurface(modifier, { x, y -> change(point.copy(saturation = x, brightness = 1f - y)) }) {
        drawRect(across)
        drawRect(down)
        marker(point.saturation, 1f - point.brightness)
    }
}

@Composable
private fun HueStrip(point: Hsv, change: (Hsv) -> Unit) {
    val gradient = remember { Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f, 1f, 1f) }) }
    val modifier = Modifier.fillMaxWidth().height(48.dp).semantics {
        contentDescription = "Hue"
        progressBarRangeInfo = ProgressBarRangeInfo(point.hue, 0f..360f)
        setProgress {
            change(point.copy(hue = it.coerceIn(0f, 360f)))
            true
        }
    }
    ColorSurface(modifier, { x, _ -> change(point.copy(hue = x * 360f)) }) {
        val radius = 8.dp.toPx()
        drawRoundRect(gradient, Offset(0f, center.y - radius), Size(size.width, radius * 2), CornerRadius(radius))
        marker(point.hue / 360f, .5f)
    }
}

@Composable
private fun ColorSurface(modifier: Modifier, onTouch: (Float, Float) -> Unit, draw: DrawScope.() -> Unit) {
    val update by rememberUpdatedState(onTouch)
    Canvas(modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            fun pick(position: Offset) {
                update((position.x / size.width).coerceIn(0f, 1f), (position.y / size.height).coerceIn(0f, 1f))
            }
            down.consume()
            pick(down.position)
            do {
                val next = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (next.isConsumed) break
                next.consume()
                pick(next.position)
            } while (next.pressed)
        }
    }, onDraw = draw)
}

private fun DrawScope.marker(x: Float, y: Float) {
    val margin = minOf(9.dp.toPx(), size.minDimension / 2)
    val position = Offset((size.width * x).coerceIn(margin, size.width - margin),
        (size.height * y).coerceIn(margin, size.height - margin))
    drawCircle(Color.Black, margin * .75f, position, style = Stroke(4.dp.toPx()))
    drawCircle(Color.White, margin * .75f, position, style = Stroke(2.dp.toPx()))
}
