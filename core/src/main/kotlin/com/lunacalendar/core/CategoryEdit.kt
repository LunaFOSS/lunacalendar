package com.lunacalendar.core

fun List<String>.validCategoryLabels(): Boolean =
    size <= 1_024 && distinct().size == size &&
        all { it.isNotBlank() && it.length <= 65_536 && it.trim() == it && '\u0000' !in it }

enum class CategoryAction { ADD, REMOVE, REPLACE, RENAME }

// An empty string in the scope matches events without a category. A null scope means all events.
// Renaming a category always changes it everywhere in the calendar.
data class CategoryEdit(
    val action: CategoryAction,
    val labels: Set<String>,
    val matching: Set<String>? = null,
    val renameFrom: String? = null,
) {
    init {
        require(labels.isNotEmpty() && labels.toList().validCategoryLabels())
        if (action == CategoryAction.RENAME) {
            require(matching == null && !renameFrom.isNullOrBlank() && labels.single() != renameFrom)
        } else require(renameFrom == null)
    }

    private fun matches(row: List<String>): Boolean = when {
        renameFrom != null -> renameFrom in row
        matching == null -> true
        row.isEmpty() -> "" in matching
        else -> row.any { it in matching }
    }

    private fun transform(row: List<String>): List<String> = when (action) {
        CategoryAction.ADD -> (row + labels).distinct()
        CategoryAction.REMOVE -> row.filterNot { it in labels }
        CategoryAction.REPLACE -> if (row.size == labels.size && row.all { it in labels }) row else labels.toList()
        CategoryAction.RENAME -> row.map { if (it == renameFrom) labels.single() else it }.distinct()
    }

    fun plan(snapshot: Map<Long, List<String>>, hidden: Set<String>): CategoryPlan {
        val previous = snapshot.values.flatten().toSet()
        val remaining = mutableSetOf<String>()
        val changes = mutableMapOf<Long, List<String>>()
        // Calendars often contain thousands of rows with the same small set of labels.
        val transformed = mutableMapOf<List<String>, List<String>>()
        var matched = 0
        for ((id, row) in snapshot) {
            val updated = if (matches(row)) {
                matched++
                transformed.getOrPut(row) { transform(row).also { require(it.validCategoryLabels()) } }
            } else row
            if (updated != row) changes[id] = updated
            remaining.addAll(updated)
        }
        val retired = previous - remaining
        val newHidden = updateVisibility(hidden, previous, retired)
        var revealed = 0
        var concealed = 0
        for ((id, row) in changes) {
            val wasVisible = snapshot.getValue(id).visibleIn(hidden)
            val visible = row.visibleIn(newHidden)
            if (visible && !wasVisible) revealed++
            if (!visible && wasVisible) concealed++
        }
        return CategoryPlan(this, snapshot, changes, matched, hidden, newHidden, retired, revealed, concealed)
    }

    // A new name inherits visibility. When merging into an existing label, respect its settings.
    internal fun updateVisibility(hidden: Set<String>, previous: Set<String>, retired: Set<String>): Set<String> {
        val updated = hidden - retired
        return if (renameFrom != null && renameFrom in hidden && labels.single() !in previous) updated + labels else updated
    }

    override fun toString() = "CategoryEdit($action)"
}

internal fun List<String>.visibleIn(hidden: Set<String>) =
    if (isEmpty()) "" !in hidden else any { it !in hidden }

class CategoryPlan internal constructor(
    val edit: CategoryEdit,
    val snapshot: Map<Long, List<String>>,
    val changes: Map<Long, List<String>>,
    val matched: Int,
    val hidden: Set<String>,
    val updatedHidden: Set<String>,
    val retired: Set<String>,
    val revealed: Int,
    val concealed: Int,
) {
    // Carry unsaved visibility selections on the parent settings page through the same rename.
    fun updateVisibility(selection: Set<String>): Set<String> =
        edit.updateVisibility(selection, snapshot.values.flatten().toSet(), retired)
}
