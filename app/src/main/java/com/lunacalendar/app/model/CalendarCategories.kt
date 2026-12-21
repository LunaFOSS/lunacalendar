package com.lunacalendar.app.model

import com.lunacalendar.core.CategoryPlan

internal data class CategoryCalendar(
    val source: CalendarSource, val name: String, val hidden: Set<String>, val visible: Boolean,
)

internal fun CalendarState.categoryCalendar(source: CalendarSource): CategoryCalendar? {
    if (!source.encrypted) {
        if (!source.isPrivate && !calendarAccess) return null
        val calendar = (if (source.isPrivate) privateCalendars else calendars).find { it.id == source.id && it.writable } ?: return null
        return CategoryCalendar(source, calendar.name, preferences.calendarRules[source.id]?.hiddenCategories.orEmpty(),
            source.id !in preferences.hiddenCalendars)
    }
    if (!unlocked) return null
    if (source.id == 0L) return CategoryCalendar(source, "Personal", emptySet(), true)
    val calendar = encryptedCalendars.find { it.id == source.id } ?: return null
    return CategoryCalendar(source, calendar.name, calendar.hiddenCategories, calendar.visible)
}

// A view filter can cover several calendars. Retain old names still used by other sources.
internal fun CalendarState.filtersAfterCategoryEdit(source: CalendarSource, plan: CategoryPlan): CalendarFilters {
    val checked = filters.categories ?: return filters
    if (checked.isEmpty() || filters.calendars?.contains(source) == false) return filters
    val otherLabels = filterCalendars().filter { it.key != source }.flatMapTo(mutableSetOf()) { it.categories }
    val next = checked - (plan.retired - otherLabels)
    val renamed = if (plan.edit.renameFrom in checked) next + plan.edit.labels else next
    return filters.copy(categories = renamed.ifEmpty { null })
}
