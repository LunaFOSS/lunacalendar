package com.lunacalendar.core

import org.junit.Assert.*
import org.junit.Test

class CategoryEditTest {
    private val events = mapOf(
        1L to listOf("Team", "School"),
        2L to listOf("Team"),
        3L to emptyList(),
        4L to listOf("School"),
        5L to listOf("Study"),
    )

    @Test fun addDeduplicatesWithoutChangingOrderAndCountsOnlyChangedRows() {
        val plan = CategoryEdit(CategoryAction.ADD, setOf("Team")).plan(events, setOf("School", ""))
        assertEquals(5, plan.matched)
        assertEquals(mapOf(3L to listOf("Team"), 4L to listOf("School", "Team"),
            5L to listOf("Study", "Team")), plan.changes)
        assertEquals(2, plan.revealed)
        assertEquals(0, plan.concealed)
        assertEquals(setOf("School", ""), plan.updatedHidden)
    }

    @Test fun matchingIsAnyOfIncludingUncategorizedAndReplaceOverwritesOnlyThoseRows() {
        val edit = CategoryEdit(CategoryAction.REPLACE, setOf("Study", "Team"), setOf("School", ""))
        val plan = edit.plan(events, setOf("School"))
        assertEquals(3, plan.matched)
        assertEquals(setOf(1L, 3L, 4L), plan.changes.keys)
        assertTrue(plan.changes.values.all { it == listOf("Study", "Team") })
        assertEquals(setOf("School"), plan.retired)
        assertTrue(plan.updatedHidden.isEmpty())
        val equivalent = CategoryEdit(CategoryAction.REPLACE, setOf("School", "Team")).plan(events, emptySet())
        assertFalse(1L in equivalent.changes)
    }

    @Test fun restrictedRemovalRetainsUsedNamesAndRemovingAllLeavesEmptyLists() {
        val partial = CategoryEdit(CategoryAction.REMOVE, setOf("Team"), setOf("School")).plan(events, setOf("Team"))
        assertEquals(mapOf(1L to listOf("School")), partial.changes)
        assertEquals(setOf("Team"), partial.updatedHidden)
        val all = CategoryEdit(CategoryAction.REMOVE, setOf("Team", "School", "Study")).plan(events, setOf(""))
        assertEquals(4, all.changes.size)
        assertTrue(all.changes.values.all { it.isEmpty() })
        assertEquals(4, all.concealed)
    }

    @Test fun renamingIntoAnExistingCategoryMergesAndKeepsItsVisibility() {
        val edit = CategoryEdit(CategoryAction.RENAME, setOf("School"), renameFrom = "Team")
        val merge = edit.plan(events, setOf("School"))
        assertEquals(mapOf(1L to listOf("School"), 2L to listOf("School")), merge.changes)
        assertEquals(setOf("School"), merge.updatedHidden)
        assertEquals(2, merge.concealed)
        assertEquals(emptySet<String>(), edit.plan(events, setOf("Team")).updatedHidden)
    }

    @Test fun renamingToANewLabelCarriesHiddenStateIncludingUncommittedSelections() {
        val edit = CategoryEdit(CategoryAction.RENAME, setOf("Games"), renameFrom = "Team")
        val plan = edit.plan(events, setOf("Team", "Unused"))
        assertEquals(setOf("Games", "Unused"), plan.updatedHidden)
        assertEquals(listOf("Games", "School"), plan.changes[1L])
        assertEquals(setOf("Games", "School"), plan.updateVisibility(setOf("Team", "School")))
        assertEquals(setOf("School"), plan.updateVisibility(setOf("School")))
        assertEquals(0, plan.revealed + plan.concealed)
    }

    @Test fun invalidNamesAndOverflowsNeverProduceAnApplicablePlan() {
        for (invalid in listOf("", "  ", " Category", "A\u0000B")) {
            assertThrows(IllegalArgumentException::class.java) { CategoryEdit(CategoryAction.ADD, setOf(invalid)) }
        }
        val full = (1..1024).map { "Category $it" }
        assertThrows(IllegalArgumentException::class.java) {
            CategoryEdit(CategoryAction.ADD, setOf("One more")).plan(mapOf(1L to full), emptySet())
        }
    }
}
