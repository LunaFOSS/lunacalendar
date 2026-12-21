package com.lunacalendar.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lunacalendar.app.model.CalendarState
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.core.Event
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w320dp-h620dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CalendarPagerTest {
    @get:Rule val compose = createComposeRule()
    private val pages get() = compose.onNodeWithTag("Calendar pages")
    private val start = LocalDate.of(2027, 1, 20)
    private var state by mutableStateOf(CalendarState(date = start))
    private val selections = mutableListOf<LocalDate>()

    private fun show() {
        compose.setContent {
            CalendarPager(state, select = { date ->
                selections.add(date)
                state = state.copy(date = date)
            }) { page ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(page.schedule[page.date]?.firstOrNull()?.title ?: page.date.toString())
                }
            }
        }
    }

    private fun flick(forward: Boolean) {
        pages.performTouchInput {
            val left = percentOffset(.3f, .5f)
            val right = percentOffset(.7f, .5f)
            if (forward) swipe(right, left, 100) else swipe(left, right, 100)
        }
        compose.mainClock.advanceTimeBy(48)
    }

    @Test fun consecutiveFlicksBeforeSettlingMoveOneMonthPerGestureInBothDirections() {
        state = state.copy(preferences = state.preferences.copy(view = CalendarView.FULL_MONTH))
        show()
        val settledLeft = compose.onNodeWithText(start.toString()).getUnclippedBoundsInRoot().left.value
        compose.mainClock.autoAdvance = false
        flick(forward = true)
        val moving = compose.onNodeWithText(start.plusMonths(1).toString(), useUnmergedTree = true)
        assertTrue(moving.getUnclippedBoundsInRoot().left.value > settledLeft + 20f)
        repeat(2) { flick(forward = true) }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(start.plusMonths(3).toString()).assertIsDisplayed()
        assertEquals(start.plusMonths(3), state.date)

        compose.mainClock.autoAdvance = false
        repeat(2) { flick(forward = false) }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(start.plusMonths(1).toString()).assertIsDisplayed()
        assertEquals(listOf(1L, 2L, 3L, 2L, 1L).map(start::plusMonths), selections)
    }

    @Test fun reversingAnUnfinishedFlickReturnsToTheSameDateInEachView() {
        show()
        val next = mapOf(
            CalendarView.MONTH to start.plusMonths(1),
            CalendarView.WEEK to start.plusWeeks(1),
            CalendarView.DAY to start.plusDays(1),
            CalendarView.AGENDA to start.plusDays(30),
        )
        for ((view, expected) in next) {
            compose.runOnIdle { state = state.copy(preferences = state.preferences.copy(view = view)) }
            compose.waitForIdle()
            selections.clear()
            compose.mainClock.autoAdvance = false
            flick(forward = true)
            flick(forward = false)
            compose.mainClock.autoAdvance = true
            compose.onNodeWithText(start.toString()).assertIsDisplayed()
            assertEquals(view.label, listOf(expected, start), selections)
        }
    }

    @Test fun consecutiveFlicksClampAtTheLimitAndCanImmediatelyReverse() {
        val last = LocalDate.of(2100, 12, 31)
        state = state.copy(date = last.minusDays(1), preferences = state.preferences.copy(view = CalendarView.DAY))
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        flick(forward = true)
        flick(forward = true)
        flick(forward = false)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(last.minusDays(1).toString()).assertIsDisplayed()
        assertEquals(listOf(last, last.minusDays(1)), selections)
    }

    @Test fun aShortDragDuringAnAnimationFinishesOnlyTheOriginalSwipe() {
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        flick(forward = true)
        pages.performTouchInput {
            down(percentOffset(.5f, .5f))
            moveTo(percentOffset(.6f, .5f), 150)
            moveTo(percentOffset(.6f, .5f), 200)
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(start.plusMonths(1).toString()).assertIsDisplayed()
        assertEquals(listOf(start.plusMonths(1)), selections)
    }

    @Test fun datePickerJumpWinsOverAnUnsettledGestureAndSetsTheNextSwipeOrigin() {
        show()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        flick(forward = true)
        val picked = LocalDate.of(2032, 1, 31)
        compose.runOnUiThread { state = state.copy(date = picked) }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(picked.toString()).assertIsDisplayed()
        assertEquals(listOf(start.plusMonths(1)), selections)
        pages.performTouchInput { swipeLeft() }
        compose.onNodeWithText("2032-02-29").assertIsDisplayed()
        assertEquals(listOf(start.plusMonths(1), picked.plusMonths(1)), selections)
    }

    @Test fun selectingADayInPlaceAndPagingByAccessibilityBothUpdateTheNextSwipeOrigin() {
        show()
        val picked = start.withDayOfMonth(14)
        compose.runOnIdle { state = state.copy(date = picked) }
        pages.performSemanticsAction(SemanticsActions.PageRight)
        compose.onNodeWithText(picked.plusMonths(1).toString()).assertIsDisplayed()
        pages.performTouchInput { swipeLeft() }
        compose.onNodeWithText(picked.plusMonths(2).toString()).assertIsDisplayed()
        assertEquals(listOf(picked.plusMonths(1), picked.plusMonths(2)), selections)
    }

    @Test fun contentTracksThePointerAndSnapsBackWithoutChangingSelectionOnShortDrag() {
        show()
        val label = compose.onNodeWithText(start.toString())
        val initial = label.getUnclippedBoundsInRoot().left.value
        pages.performTouchInput {
            down(percentOffset(.8f, .5f))
            moveTo(percentOffset(.7f, .5f), 100)
            moveTo(percentOffset(.6f, .5f), 100)
        }
        val moving = label.getUnclippedBoundsInRoot().left.value
        assertTrue(moving < initial - 20f)
        assertTrue(selections.isEmpty())
        pages.performTouchInput {
            moveTo(percentOffset(.6f, .5f), 200)
            up()
        }
        assertEquals(initial, label.getUnclippedBoundsInRoot().left.value, 1f)
        pages.performTouchInput { swipe(percentOffset(.8f, .5f), percentOffset(.6f, .5f), 260) }
        assertEquals(initial, label.getUnclippedBoundsInRoot().left.value, 1f)
        assertTrue(selections.isEmpty())
    }

    @Test fun repeatedSwipesCommitExactlyOneDateEachAndStopAtCalendarBounds() {
        val first = LocalDate.of(1900, 1, 1)
        state = state.copy(date = first)
        show()
        pages.performTouchInput { swipeRight() }
        compose.onNodeWithText(first.toString()).assertIsDisplayed()
        repeat(2) { pages.performTouchInput { swipeLeft() } }
        pages.performTouchInput { swipeRight() }
        compose.onNodeWithText(first.plusMonths(1).toString()).assertIsDisplayed()
        assertEquals(listOf(first.plusMonths(1), first.plusMonths(2), first.plusMonths(1)), selections)
        val last = LocalDate.of(2100, 12, 31)
        compose.runOnIdle { state = state.copy(date = last) }
        pages.performTouchInput { swipeLeft() }
        compose.onNodeWithText(last.toString()).assertIsDisplayed()
        assertEquals(3, selections.size)
    }

    @Test fun lockingMidGestureClearsBothVisibleAndPrefetchedEvents() {
        val next = start.plusMonths(1)
        val events = listOf(start, next).associateWith { date ->
            listOf(Event(title = "Private $date", start = date.atTime(8, 0), end = date.atTime(9, 0)))
        }
        state = state.copy(unlocked = true, schedule = events)
        show()
        pages.performTouchInput {
            down(percentOffset(.9f, .5f))
            moveTo(percentOffset(.65f, .5f), 100)
            moveTo(percentOffset(.35f, .5f), 100)
        }
        compose.onNodeWithText("Private $next", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { state = state.copy(unlocked = false, schedule = emptyMap()) }
        pages.performTouchInput { cancel() }
        compose.onAllNodesWithText("Private", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText(start.toString()).assertIsDisplayed()
        assertTrue(selections.isEmpty())
    }
}
