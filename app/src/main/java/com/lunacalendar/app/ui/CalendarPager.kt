package com.lunacalendar.app.ui

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.steppedDate
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.flow.first

// Keep page indices stable while moving. Only the visible pages and their neighbors are composed.
private fun CalendarState.pageOffsets(): IntRange {
    fun distance(to: LocalDate): Int = when (preferences.view) {
        CalendarView.MONTH, CalendarView.FULL_MONTH ->
            ChronoUnit.MONTHS.between(date.withDayOfMonth(1), to.withDayOfMonth(1)).toInt()
        else -> (ChronoUnit.DAYS.between(date, to) / ChronoUnit.DAYS.between(date, steppedDate(1))).toInt()
    }
    return distance(LocalDate.of(1900, 1, 1))..distance(LocalDate.of(2100, 12, 31))
}

// A new drag cancels the previous animation. Measure just that drag, but advance from
// the last requested page even if it hasn't reached the middle of the viewport yet.
private class CalendarFling(private val pager: PagerState, private val minVelocity: Float) : TargetedFlingBehavior {
    var destination by mutableIntStateOf(pager.currentPage)
        private set
    private var remaining = 0f

    suspend fun jumpTo(page: Int) {
        pager.scrollToPage(page)
        destination = page
        remaining = 0f
    }

    override suspend fun ScrollScope.performFling(
        initialVelocity: Float,
        onRemainingDistanceUpdated: (Float) -> Unit,
    ): Float {
        val drag = remaining - pager.getOffsetDistanceInPages(destination)
        val step = when {
            abs(initialVelocity) >= minVelocity -> initialVelocity.sign.toInt()
            abs(drag) >= .3f -> drag.sign.toInt()
            else -> 0
        }
        destination = (destination + step).coerceIn(0, pager.pageCount - 1)
        val width = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
        val distance = pager.getOffsetDistanceInPages(destination) * width
        if (distance == 0f) {
            remaining = 0f
            return 0f
        }
        var consumed = 0f
        try {
            animate(0f, distance, animationSpec = tween(180, easing = LinearOutSlowInEasing)) { value, _ ->
                consumed += scrollBy(value - consumed)
                onRemainingDistanceUpdated(distance - consumed)
            }
        } finally {
            remaining = pager.getOffsetDistanceInPages(destination)
        }
        return 0f
    }
}

@Composable
internal fun CalendarPager(
    state: CalendarState,
    select: (LocalDate) -> Unit,
    content: @Composable (CalendarState) -> Unit,
) {
    val offsets = remember(state.date, state.preferences.view) { state.pageOffsets() }
    val center = -offsets.first
    val count = center + offsets.last + 1
    val minVelocity = with(LocalDensity.current) { 400.dp.toPx() }
    key(state.preferences.view, state.preferences.firstDay, state.unlocked, count, minVelocity) {
        val pager = remember { PagerState(currentPage = center) { count } }
        val fling = remember { CalendarFling(pager, minVelocity) }
        LaunchedEffect(pager, state.date) {
            if (fling.destination != center) fling.jumpTo(center)
            val page = snapshotFlow {
                // Keyboard and accessibility navigation can also change pages without a fling.
                if (!pager.isScrollInProgress && pager.currentPageOffsetFraction == 0f) pager.currentPage
                else fling.destination
            }.first { it != center }
            select(state.steppedDate((page - center).toLong()))
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().testTag("Calendar pages"),
            pageSpacing = 8.dp,
            beyondViewportPageCount = 1,
            flingBehavior = fling,
        ) { page ->
            val semantics = if (page == center) Modifier else Modifier.clearAndSetSemantics {}
            Box(Modifier.fillMaxSize().then(semantics)) {
                content(state.copy(date = state.steppedDate((page - center).toLong())))
            }
        }
    }
}
