package com.lunacalendar.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val wideLimit = 1040.dp
private val singleLimit = 620.dp
private val gutter = 16.dp

// Measure the usable window after insets and interface scaling. Keep a readable
// minimum width for each column when Android's text size is increased.
@Composable
internal fun BoxWithConstraintsScope.useSettingsColumns(): Boolean =
    minOf(maxWidth, wideLimit) >= 640.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)

@Composable
internal fun ColumnScope.SettingsForm(
    scroll: ScrollState = rememberScrollState(),
    spacing: Dp = 16.dp,
    singlePadding: Dp = 16.dp,
    allowSplit: Boolean = true,
    maxSingleWidth: Dp = singleLimit,
    primary: @Composable ColumnScope.() -> Unit,
    secondary: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.weight(1f, fill = false).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val split = allowSplit && useSettingsColumns()
        val inset = if (split) PaddingValues(horizontal = 16.dp, vertical = 8.dp) else PaddingValues(singlePadding)
        val body = Modifier.widthIn(max = if (split) wideLimit else maxSingleWidth).fillMaxWidth()
            .verticalScroll(scroll).padding(inset)
        val gaps = Arrangement.spacedBy(if (split) minOf(spacing, 12.dp) else spacing)
        if (split) {
            Row(body, horizontalArrangement = Arrangement.spacedBy(gutter)) {
                Column(Modifier.weight(1f), verticalArrangement = gaps, content = primary)
                Column(Modifier.weight(1f), verticalArrangement = gaps, content = secondary)
            }
        } else {
            Column(body, verticalArrangement = gaps) {
                primary()
                secondary()
            }
        }
    }
}

// Calendar lists and search results vary in height. Place each complete section
// in the shorter column so a tall calendar list never leaves a gap beside it.
@Composable
internal fun ColumnScope.SettingsSections(
    scroll: ScrollState = rememberScrollState(),
    spacing: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val wide = useSettingsColumns()
        val inset = PaddingValues(start = 16.dp, end = 16.dp, top = if (wide) 8.dp else 14.dp, bottom = 24.dp)
        Layout(content, Modifier.widthIn(max = if (wide) wideLimit else singleLimit).fillMaxWidth()
            .verticalScroll(scroll).padding(inset)) { children, constraints ->
            val gap = gutter.roundToPx()
            val columns = if (wide && children.size > 1) 2 else 1
            val width = if (columns == 2) (constraints.maxWidth - gap) / 2
                else minOf(constraints.maxWidth, (singleLimit - 32.dp).roundToPx())
            val offset = if (columns == 1) (constraints.maxWidth - width) / 2 else 0
            val rowGap = if (wide) gap else spacing.roundToPx()
            val heights = IntArray(columns)
            val rows = children.map { child ->
                val column = if (columns == 2 && heights[1] < heights[0]) 1 else 0
                val top = if (heights[column] == 0) 0 else heights[column] + rowGap
                val placeable = child.measure(Constraints.fixedWidth(width))
                heights[column] = top + placeable.height
                val start = offset + column * (width + gap)
                Triple(placeable, start, top)
            }
            layout(constraints.maxWidth, heights.max()) {
                for ((item, start, top) in rows) item.placeRelative(start, top)
            }
        }
    }
}

@Composable
internal fun SelectionToolbar(
    search: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val wide = useSettingsColumns()
        val bar = Modifier.widthIn(max = if (wide) wideLimit else singleLimit).fillMaxWidth().padding(horizontal = 16.dp)
        if (wide && search != null) {
            Row(bar.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gutter)) {
                Box(Modifier.weight(1f)) { search() }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        } else {
            Column(bar) {
                if (search != null) Box(Modifier.padding(top = 12.dp)) { search() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
    }
}

@Composable
internal fun SettingsGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    contentPadding: PaddingValues = PaddingValues(bottom = 16.dp),
    rowSpacing: Dp = 0.dp,
    allowSplit: Boolean = true,
    content: LazyGridScope.() -> Unit,
) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.TopCenter) {
        val split = allowSplit && useSettingsColumns()
        LazyVerticalGrid(
            columns = GridCells.Fixed(if (split) 2 else 1),
            modifier = Modifier.widthIn(max = if (split) wideLimit else singleLimit).fillMaxWidth(),
            state = state,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(gutter),
            verticalArrangement = Arrangement.spacedBy(rowSpacing),
            content = content,
        )
    }
}
