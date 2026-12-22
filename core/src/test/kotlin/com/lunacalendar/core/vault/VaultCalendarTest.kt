package com.lunacalendar.core.vault

import com.lunacalendar.core.Attachment
import com.lunacalendar.core.Event
import com.lunacalendar.core.Repeat
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultCalendarTest {
    @get:Rule val temporary = TemporaryFolder()
    private val file by lazy { File(temporary.root, "calendar.luna") }
    private val vault by lazy { EventVault(file).apply { create(password) } }
    private val password get() = "a test password".toCharArray()
    private val calendar = VaultCalendar("Private course", 0xff334455.toInt())
    private val start = LocalDateTime.now(ZoneOffset.UTC).plusDays(10).withSecond(0).withNano(0)

    private fun entry(hour: Long) = Event(title = "Class $hour", start = start.plusHours(hour),
        end = start.plusHours(hour + 1), zoneId = "UTC", reminders = listOf(0))

    private fun times(vararg hours: Long) = hours.map { start.plusHours(it).toInstant(ZoneOffset.UTC).toEpochMilli() }

    @Test fun `restore keeps destination rules and ignores backup calendar ids`() {
        val hidden = calendar.copy(visible = false, timedReminders = listOf(30))
        vault.importCalendarAndPlanReminders(hidden, listOf(entry(0)), 10)
        val existing = vault.calendars().single()
        val groups = listOf(
            VaultRestoreGroup(calendar.copy(id = 42), listOf(entry(1)), existing),
            VaultRestoreGroup(calendar.copy(name = "Other", id = existing.id), listOf(entry(2))),
            VaultRestoreGroup(null, listOf(entry(3))),
        )
        assertEquals(times(2, 3), vault.restoreAndPlanReminders(groups, 10))
        vault.lock()
        vault.unlock(password)
        val created = vault.calendars().single { it.name == "Other" }
        assertNotEquals(existing.id, created.id)
        assertEquals(listOf(existing, created), vault.calendars())
        assertEquals(listOf(existing.id, existing.id, created.id, null), vault.events().map { it.importId })
    }

    @Test fun `restore aborts all groups if an existing destination changed or is missing`() {
        vault.importCalendarAndPlanReminders(calendar, listOf(entry(0)), 10)
        val existing = vault.calendars().single()
        val first = VaultRestoreGroup(calendar, listOf(entry(1)))
        val before = file.readBytes()
        for (invalid in listOf(existing.copy(visible = false), existing.copy(id = existing.id + 1))) {
            assertThrows(IllegalStateException::class.java) {
                vault.restoreAndPlanReminders(listOf(first, VaultRestoreGroup(calendar, listOf(entry(2)), invalid)), 10)
            }
        }
        for (source in listOf(null, calendar.copy(name = "Different"))) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.restoreAndPlanReminders(listOf(VaultRestoreGroup(source, listOf(entry(3)), existing)), 10)
            }
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(listOf(existing), vault.calendars())
        assertEquals(times(0), vault.reminderTimes(10))
    }

    @Test fun `cross storage inserts and undoes only its own records in one revision`() {
        val commits = mutableListOf<List<Event>>()
        val store = EventVault(file) { commits.add(it) }
        store.create(password)
        val personal = store.save(entry(0))
        store.importCalendarAndPlanReminders(calendar.copy(hiddenCategories = setOf("Class")), listOf(entry(1)), 10)
        val group = store.calendars().single()
        val before = store.events()
        val drafts = listOf(entry(2).copy(categories = listOf("Class")), entry(3)).map { it.copy(importId = group.id) }
        lateinit var rows: List<Event>
        commits.clear()
        assertEquals(times(0, 1, 3), store.receiveConversion(null, drafts, 10) { rows = it })
        assertEquals(store.visibleEvents(), commits.single())
        assertEquals(drafts, rows.map { it.copy(id = 0) })
        assertEquals(before + rows, store.events())
        val later = store.save(entry(4).copy(importId = group.id))
        val edited = store.save(rows.last().copy(title = "Updated"))
        val changed = file.readBytes()
        assertThrows(IllegalStateException::class.java) { store.undoConvertedEvents(rows, 10) }
        assertArrayEquals(changed, file.readBytes())
        assertEquals(before + listOf(rows.first(), edited, later), store.events())
        store.save(rows.last())
        commits.clear()
        assertEquals(times(0, 1, 4), store.undoConvertedEvents(rows, 10))
        assertEquals(store.visibleEvents(), commits.single())
        assertEquals(before + later, store.events())
        assertEquals(times(0), store.removeConverted(group.id, listOf(before.last(), later), true, null, 10,
            removeSource = false))
        store.lock()
        store.unlock(password)
        assertEquals(listOf(personal), store.events())
        assertEquals(listOf(group), store.calendars())
        assertEquals(times(0, 2, 3), store.receiveConversion(null, listOf(entry(2), entry(3)), 10) { rows = it })
        assertTrue(rows.all { it.importId == null && it.id > later.id })
        assertEquals(times(0), store.undoConvertedEvents(rows, 10))
        assertEquals(listOf(personal), store.events())
    }

    @Test fun `invalid calendar append never commits and locking rejects rollback`() {
        lateinit var saved: List<Event>
        vault.receiveConversion(calendar, listOf(entry(0), entry(1)), 10) { saved = it }
        val group = vault.calendars().single()
        assertEquals(vault.events(), saved)
        assertTrue(saved.all { it.importId == group.id })
        val before = file.readBytes()
        for (invalid in listOf(entry(3).copy(importId = group.id), entry(3).copy(id = 1),
            entry(3).copy(calendarId = -2), entry(3).copy(reminders = listOf(-1)))) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.receiveConversion(null, listOf(entry(2), invalid), 10) { fail("Committed invalid group") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            vault.receiveConversion(null, listOf(entry(2).copy(importId = group.id + 1)), 10) { fail() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            vault.removeConverted(null, saved, true, null, 10, removeSource = true)
        }
        vault.lock()
        assertThrows(IllegalStateException::class.java) { vault.undoConvertedEvents(saved, 10) }
        assertThrows(IllegalStateException::class.java) {
            vault.receiveConversion(null, listOf(entry(2)), 10) { fail() }
        }
        assertArrayEquals(before, file.readBytes())
        vault.unlock(password)
        assertEquals(emptyList<Long>(), vault.removeConverted(group.id, saved, true, null, 10))
        assertTrue(vault.calendars().isEmpty())
    }

    @Test fun `visibility categories and colors are applied to imported events and alarms only`() {
        val regular = vault.save(entry(0))
        val excluded = mutableSetOf("Workshop")
        val defaults = mutableListOf(30)
        val source = calendar.copy(timedReminders = defaults, allDayReminders = listOf(-540), hiddenCategories = excluded)
        val workshop = entry(1).copy(categories = listOf("Workshop"), color = 0xffdd7722.toInt())
        val lecture = entry(2).copy(categories = listOf("Workshop", "Lecture"))
        val drafts = mutableListOf(workshop, lecture)
        assertEquals(times(0, 2), vault.importCalendarAndPlanReminders(source, drafts, 10))
        drafts.clear()
        defaults.clear()
        excluded.clear()
        val saved = vault.calendars().single()
        assertTrue(saved.id > 0)
        assertEquals(listOf(30), saved.timedReminders)
        assertEquals(setOf("Workshop"), saved.hiddenCategories)
        val rows = vault.events()
        assertEquals(3, rows.map { it.id }.distinct().size)
        assertEquals(workshop.copy(id = rows[1].id, importId = saved.id), rows[1])
        assertEquals(lecture.copy(id = rows[2].id, importId = saved.id), rows[2])
        assertEquals(listOf(regular, rows[2].copy(color = saved.color)), vault.visibleEvents())
        assertEquals(times(0, 2), vault.reminderTimes(10))
        assertThrows(UnsupportedOperationException::class.java) {
            (saved.timedReminders as MutableList<*>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (saved.hiddenCategories as MutableSet<*>).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (vault.calendars() as MutableList<*>).clear()
        }
        val hidden = saved.copy(visible = false)
        assertEquals(times(0), vault.updateCalendarAndPlanReminders(hidden, 10))
        assertEquals(listOf(regular), vault.visibleEvents())
        assertEquals(times(0), vault.commitAndPlanReminders(rows[2].copy(title = "Edited"), false, 10))
        assertEquals(times(0), vault.reminderTimes(10))
        val shown = saved.copy(color = 0xff2266aa.toInt(), hiddenCategories = emptySet(), timedReminders = listOf(10))
        assertEquals(times(0, 1, 2), vault.updateCalendarAndPlanReminders(shown, 10))
        assertEquals(workshop.color, vault.visibleEvents()[1].color)
        assertEquals(shown.color, vault.visibleEvents()[2].color)
        assertNull(vault.events()[2].color)
        assertEquals(listOf(0), vault.events()[2].reminders)
        vault.delete(regular.id)
        vault.changePassword(password, "new test password".toCharArray())
        vault.lock()
        assertThrows(IllegalStateException::class.java) { vault.visibleEvents() }
        assertThrows(IllegalStateException::class.java) { vault.calendars() }
        val raw = file.readBytes().decodeToString()
        for (text in listOf(calendar.name, "Workshop", "Edited")) assertFalse(raw.contains(text))
        assertEquals(listOf(file), temporary.root.listFiles()!!.toList())
        vault.unlock("new test password".toCharArray())
        assertEquals(listOf(shown), vault.calendars())
        assertEquals("Edited", vault.events().last().title)
        assertEquals(times(1, 2), vault.reminderTimes(10))
    }

    @Test fun `bulk edits include hidden and untagged rows and publish visibility and alarms together`() {
        val commits = mutableListOf<List<Event>>()
        val store = EventVault(file) { commits.add(it) }
        store.create(password)
        store.save(entry(0))
        val series = entry(1).copy(categories = listOf("Lab"), repeat = Repeat.DAILY,
            repeatUntil = start.plusHours(1).toLocalDate().plusDays(1),
            excludedDates = listOf(start.plusHours(1).toLocalDate().plusDays(1)),
            attachments = listOf(Attachment("a", "Notes.txt", "text/plain", 10, "key")),
            color = 0xff228833.toInt(), url = "https://example.org/lab")
        val events = listOf(series, entry(2), entry(3).copy(categories = listOf("Lab", "Tutorial")))
        store.importCalendarAndPlanReminders(calendar.copy(hiddenCategories = setOf("Lab")), events, 10)
        store.importCalendarAndPlanReminders(calendar.copy(name = "Other"), listOf(entry(4)), 10)
        val (target, other) = store.calendars()
        val originals = store.events()
        val before = store.categorySnapshot(target.id)
        assertEquals(events.map { it.categories }, before.values.toList())
        assertEquals(times(0, 2, 3, 4), store.reminderTimes(10))
        val label = mutableListOf("New workshop")
        val hidden = mutableSetOf("Later", "")
        val changes = mapOf(originals[1].id to label, originals[2].id to listOf("Later"),
            originals[3].id to emptyList())
        val expected = originals.map { event -> event.copy(categories = changes[event.id]?.toList() ?: event.categories) }
        commits.clear()
        assertEquals(times(0, 1, 4), store.editCategoriesAndPlanReminders(target.id, before, changes, hidden, 10))
        label.clear()
        hidden.clear()
        assertEquals(store.visibleEvents(), commits.single())
        assertEquals(listOf(originals[0].id, originals[1].id, originals[4].id), commits.single().map { it.id })
        assertEquals(expected, store.events())
        assertThrows(UnsupportedOperationException::class.java) {
            (store.categorySnapshot(target.id).values.first() as MutableList<*>).clear()
        }
        store.lock()
        assertThrows(IllegalStateException::class.java) { store.categorySnapshot(target.id) }
        assertThrows(IllegalStateException::class.java) {
            store.editCategoriesAndPlanReminders(target.id, before, changes, emptySet(), 10)
        }
        assertFalse(file.readBytes().decodeToString().contains("New workshop"))
        store.unlock(password)
        assertEquals(expected, store.events())
        assertEquals(listOf(target.copy(hiddenCategories = setOf("Later", "")), other), store.calendars())
        assertEquals(times(0, 1, 4), store.reminderTimes(10))
    }

    @Test fun `personal bulk edits keep unrelated edits and stay inside the selected collection`() {
        val personal = vault.save(entry(0))
        vault.importCalendarAndPlanReminders(calendar.copy(visible = false), listOf(entry(1)), 10)
        val imported = vault.events().last()
        val expected = vault.categorySnapshot(null)
        assertEquals(mapOf(personal.id to emptyList<String>()), expected)
        assertEquals(mapOf(imported.id to emptyList<String>()), vault.categorySnapshot(imported.importId))
        val renamed = vault.save(personal.copy(title = "Updated title"))
        val changes = mapOf(personal.id to listOf("Review"))
        assertThrows(IllegalArgumentException::class.java) {
            vault.editCategoriesAndPlanReminders(null, expected, changes, setOf("Review"), 10)
        }
        assertEquals(times(0), vault.editCategoriesAndPlanReminders(null, expected, changes, emptySet(), 10))
        assertEquals(listOf(renamed.copy(categories = listOf("Review")), imported), vault.events())
    }

    @Test fun `invalid labels cross calendar writes and stale category previews abort the entire edit`() {
        val personal = vault.save(entry(0))
        vault.importCalendarAndPlanReminders(calendar, listOf(entry(1), entry(2)), 10)
        val target = vault.calendars().single()
        val (first, second) = vault.events().drop(1)
        val stale = vault.categorySnapshot(target.id)
        vault.save(second.copy(categories = listOf("Recent")))
        val expected = vault.categorySnapshot(target.id)
        val changes = mapOf(first.id to listOf("Valid"))
        val before = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { vault.categorySnapshot(0) }
        for (invalid in listOf(emptyMap(), expected - first.id, stale)) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.editCategoriesAndPlanReminders(target.id, invalid, changes, emptySet(), 10)
            }
        }
        for (invalid in listOf(emptyMap(), changes + (personal.id to listOf("Invalid")),
            changes + (second.id to listOf("")), changes + (second.id to listOf("Repeated", "Repeated")))) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.editCategoriesAndPlanReminders(target.id, expected, invalid, setOf("Valid"), 10)
            }
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(expected, vault.categorySnapshot(target.id))
        assertEquals(target, vault.calendars().single())
    }

    @Test fun `a rejected import or edit leaves every prior byte intact`() {
        val regular = vault.save(entry(0))
        val before = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) {
            vault.importCalendarAndPlanReminders(calendar, emptyList(), 10)
        }
        for (invalid in listOf(entry(1).copy(calendarId = -1), entry(1).copy(id = 5), entry(1).copy(importId = 5),
            entry(1).copy(reminders = listOf(-1)), entry(1).copy(reminders = listOf(10, 10)))) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.importCalendarAndPlanReminders(calendar, listOf(entry(2), invalid), 10)
            }
        }
        for (invalid in listOf(calendar.copy(id = 1), calendar.copy(name = "  "),
            calendar.copy(timedReminders = listOf(-1)), calendar.copy(allDayReminders = listOf(-1440)),
            calendar.copy(timedReminders = (0..25).toList()))) {
            assertThrows(IllegalArgumentException::class.java) {
                vault.importCalendarAndPlanReminders(invalid, listOf(entry(1)), 10)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { regular.copy(calendarId = 5, importId = 1) }
        assertThrows(IllegalArgumentException::class.java) { vault.save(regular.copy(importId = 1)) }
        assertThrows(IllegalArgumentException::class.java) { vault.sealDraft(regular, regular.copy(importId = 1)) }
        assertThrows(IllegalArgumentException::class.java) { vault.updateCalendarAndPlanReminders(calendar.copy(id = 1), 10) }
        assertThrows(IllegalArgumentException::class.java) { vault.removeCalendarAndPlanReminders(1, 10) }
        assertTrue(vault.calendars().isEmpty())
        assertEquals(listOf(regular), vault.events())
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun `removing a calendar invalidates its drafts and never reuses its ids`() {
        val regular = vault.save(entry(0))
        vault.importCalendarAndPlanReminders(calendar, listOf(entry(1)), 10)
        val removed = vault.calendars().single()
        val old = vault.events().last()
        val added = vault.save(entry(2).copy(importId = removed.id))
        assertThrows(IllegalArgumentException::class.java) { vault.save(regular.copy(importId = removed.id)) }
        assertThrows(IllegalArgumentException::class.java) { vault.save(old.copy(importId = null)) }
        assertThrows(IllegalArgumentException::class.java) { vault.sealDraft(old, old.copy(importId = null)) }
        assertThrows(IllegalArgumentException::class.java) {
            vault.commitAndPlanReminders(old.copy(importId = null), true, 10)
        }
        val sealed = vault.sealDraft(old, old.copy(title = "Work in progress"))
        assertEquals(old, vault.openDraft(sealed).first)
        assertEquals(times(0), vault.removeCalendarAndPlanReminders(removed.id, 10))
        vault.lock()
        vault.unlock(password)
        assertEquals(listOf(regular), vault.events())
        assertTrue(vault.calendars().isEmpty())
        assertEquals(times(0, 3), vault.importCalendarAndPlanReminders(calendar, listOf(entry(3)), 10))
        val current = vault.calendars().single()
        assertTrue(current.id > removed.id)
        assertTrue(vault.events().last().id > added.id)
        assertThrows(IllegalArgumentException::class.java) { vault.openDraft(sealed) }
        assertThrows(IllegalArgumentException::class.java) { vault.removeCalendarAndPlanReminders(removed.id, 10) }
        assertEquals(times(0, 3), vault.reminderTimes(10))
    }
}
