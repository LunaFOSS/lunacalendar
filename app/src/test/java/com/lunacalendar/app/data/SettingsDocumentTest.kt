package com.lunacalendar.app.data

import android.app.Application
import com.lunacalendar.app.model.Accent
import com.lunacalendar.app.model.MonthAgenda
import com.lunacalendar.app.model.CustomTheme
import com.lunacalendar.app.model.CalendarRule
import com.lunacalendar.app.model.CalendarView
import com.lunacalendar.app.model.EventMarkers
import com.lunacalendar.app.model.HolidayCalendar
import com.lunacalendar.app.model.MarkerKind
import com.lunacalendar.app.model.MarkerStyle
import com.lunacalendar.app.model.holidayDateKey
import com.lunacalendar.app.model.Preferences
import com.lunacalendar.app.model.Transfer
import com.lunacalendar.app.model.ThemeMode
import com.lunacalendar.app.storage.DeviceCalendar
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal fun readSettings(input: InputStream, current: Preferences, calendars: List<DeviceCalendar>): Preferences {
    val review = reviewSettings(input, current, calendars)
    return review.apply(current, review.rows.mapTo(mutableSetOf()) { it.id })
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsDocumentTest {
    private val named = DeviceCalendar(10001, "Café \"🎵\"", true, 0xffdccbcc.toInt(),
        categoryCounts = mapOf("Event-only category" to 29))
    private val other = named.copy(id = 10002, name = "Second")
    private val rule = CalendarRule(0xff204060.toInt(), listOf(0, 20), listOf(900, -540), setOf("", "Hidden"))
    private val prefs = Preferences(
        theme = ThemeMode.DARK, accent = Accent.AMBER, firstDay = DayOfWeek.WEDNESDAY,
        weekNumbers = true, blockScreenshots = true, interfaceSize = 115, monthAgenda = MonthAgenda.WEEK,
        wrapMonthTitles = false, customTheme = CustomTheme(0xff222b30.toInt(), 0xff313b43.toInt(),
            0xff88c6af.toInt(), 0xffeef2ff.toInt()),
        view = CalendarView.FULL_MONTH, hiddenCalendars = setOf(named.id),
        calendarRules = mapOf(named.id to rule), extraReminders = mapOf("10001:9000" to listOf(124356)),
    )

    private fun write(value: Preferences = prefs, calendars: List<DeviceCalendar> = listOf(named, other)) =
        ByteArrayOutputStream().also { writeSettings(it, value, calendars) }.toString("UTF-8")

    @Test fun remapsByNameRestoresDefaultsAndPreservesLocalAlarmsAndUnknownCalendars() {
        val oldRule = CalendarRule(timedReminders = listOf(90))
        val current = Preferences(
            hiddenCalendars = setOf(6, named.id), calendarRules = mapOf(6L to oldRule, named.id to oldRule),
            extraReminders = mapOf("6:982" to listOf(24)),
        )
        val destination = listOf(named.copy(id = 5), other.copy(id = 6), named.copy(name = "Unmatched"))
        val loaded = readSettings(write().byteInputStream(), current, destination)
        assertEquals(prefs.copy(
            hiddenCalendars = setOf(5, named.id), calendarRules = mapOf(5L to rule, named.id to oldRule),
            extraReminders = current.extraReminders,
        ), loaded)
        assertEquals(prefs, readSettings(write().byteInputStream(), prefs, listOf(other, named)))
    }

    @Test fun accountDisplayPreferenceTravelsWithoutAccountNamesOrRules() {
        val account = named.copy(name = "Work Meetings", writable = false, isAccount = true)
        val text = write(prefs.copy(showAccountCalendars = false), listOf(account))
        assertFalse(account.name in text)
        val loaded = readSettings(text.byteInputStream(), Preferences(), listOf(account))
        assertFalse(loaded.showAccountCalendars)
        assertTrue(loaded.calendarRules.isEmpty())
        assertTrue(loaded.hiddenCalendars.isEmpty())
    }

    @Test fun markerOverridesPersistUntilClearedEvenWhenMatchingTheDefault() {
        val app = RuntimeEnvironment.getApplication()
        val settings = CalendarPreferences(app)
        assertEquals(EventMarkers(MarkerStyle.COMPACT), settings.load().eventMarkers)
        val mixed = EventMarkers(privateStyle = MarkerStyle.HIDDEN, encryptedStyle = MarkerStyle.COMPACT,
            holidayStyle = MarkerStyle.FULL_ICONS)
        settings.save(prefs.copy(eventMarkers = mixed))
        val markers = CalendarPreferences(app).load().eventMarkers
        assertEquals(mixed, markers)
        val updated = markers.copy(defaultStyle = MarkerStyle.CORNERS, holidayStyle = null)
        settings.save(prefs.copy(eventMarkers = updated))
        val saved = CalendarPreferences(app).load().eventMarkers
        assertEquals(updated, saved)
        assertEquals(MarkerStyle.CORNERS, saved.style(MarkerKind.HOLIDAY))
        assertEquals(MarkerStyle.HIDDEN, saved.style(MarkerKind.PRIVATE))
        assertEquals(MarkerStyle.COMPACT, saved.style(MarkerKind.ENCRYPTED))
        assertEquals(MarkerStyle.HIDDEN, saved.style(MarkerKind.SYSTEM))
        settings.save(Preferences())
        assertEquals(EventMarkers(), settings.load().eventMarkers)
    }

    @Test fun markerSettingsArePortableAndIndependentlySelectable() {
        val mixed = EventMarkers(MarkerStyle.BACKGROUNDS, MarkerStyle.HIDDEN, MarkerStyle.BACKGROUNDS, MarkerStyle.FULL_ICONS)
        val source = prefs.copy(eventMarkers = mixed)
        val current = Preferences(eventMarkers = EventMarkers(MarkerStyle.CORNERS, holidayStyle = MarkerStyle.HIDDEN))
        fun export(field: String) = ByteArrayOutputStream().also {
            writeSettings(it, source, listOf(named), setOf(field))
        }.toByteArray().inputStream()
        val review = reviewSettings(export("eventMarkers"), current, emptyList())
        val row = review.rows.single()
        assertEquals("Event markers", row.title)
        assertTrue(row.changed)
        assertTrue("Private · Hidden" in row.detail && "Encrypted · Backgrounds" in row.detail &&
            "Holiday · Full icons" in row.detail)
        assertEquals(current.copy(eventMarkers = mixed), review.apply(current, setOf(row.id)))
        assertEquals(current, review.apply(current, emptySet()))
        assertEquals(current.eventMarkers, readSettings(export("theme"), current, emptyList()).eventMarkers)
        assertEquals(EventMarkers(), readSettings(write().byteInputStream(), current, emptyList()).eventMarkers)
    }

    @Test fun invalidMarkerOverridesRejectTheSettingsDocument() {
        val valid = write()
        fun reject(fields: String) {
            val bad = valid.replace(""""default":"COMPACT"""", fields)
            assertNotEquals(valid, bad)
            assertThrows(Exception::class.java) { readSettings(bad.byteInputStream(), prefs, emptyList()) }
        }
        reject(""""holiday":"HIDDEN"""")
        reject(""""default":"EDGES"""")
        reject(""""default":"COMPACT","private":"OTHER"""")
        reject(""""default":"COMPACT","encrypted":true""")
        reject(""""default":"COMPACT","holiday":"COMPACT","holiday":"HIDDEN"""")
        reject(""""default":"COMPACT","unexpected":"HIDDEN"""")
    }

    @Test fun holidaySelectionsPersistAndCanBeRestoredWithoutCalendarAccess() {
        val us = HolidayCalendar("US-NY", "United States · New York", setOf("public", "half_day"), 0xff345689.toInt())
        val jp = HolidayCalendar("JP", "Japan", setOf("bank"), 0xffae1030.toInt(), visible = false)
        val value = Preferences(holidays = listOf(us, jp))
        val settings = CalendarPreferences(RuntimeEnvironment.getApplication())
        assertTrue(settings.load().holidays.isEmpty())
        settings.save(value)
        assertEquals(value, CalendarPreferences(RuntimeEnvironment.getApplication()).load())
        settings.save(Preferences())
        assertTrue(settings.load().holidays.isEmpty())

        val row = exportRows(value, emptyList()).single { it.id == "holidays" }
        assertEquals("Holidays", row.title)
        assertTrue(row.detail.contains(us.name) && row.detail.contains(jp.name) && row.detail.contains("Hidden"))
        fun selected(id: String) = ByteArrayOutputStream().also {
            writeSettings(it, value, listOf(named), setOf(id))
        }.toString("UTF-8")
        val text = selected("holidays")
        assertFalse("Café" in text)
        assertFalse("Japan" in selected("weekNumbers"))
        val review = reviewSettings(text.byteInputStream(), prefs, emptyList())
        assertEquals(setOf("holidays"), Transfer.Settings(true, review.rows).selected)
        assertEquals(prefs.copy(holidays = value.holidays), review.apply(prefs, setOf("holidays")))
        assertEquals(prefs, review.apply(prefs, emptySet()))

        val current = prefs.copy(holidays = listOf(us.copy(visible = false)))
        val replacement = reviewSettings(text.byteInputStream(), current, emptyList())
        assertTrue(Transfer.Settings(true, replacement.rows).selected.isEmpty())
        assertNotNull(replacement.rows.single().warning)
        assertEquals(value.holidays, replacement.apply(current, setOf("holidays")).holidays)
        assertEquals(current.holidays, readSettings(selected("weekNumbers").byteInputStream(), current, emptyList()).holidays)
    }

    @Test fun holidayFiltersAndTypeDefaultsRoundTripWithoutPersonalData() {
        val us = HolidayCalendar("US", "United States", categories = setOf("public", "government"),
            hiddenTitles = setOf("public|Labor Day", "public|New Year's Day (observed)"),
            hiddenDates = setOf(holidayDateKey(LocalDate.of(2027, 12, 25), "public|Christmas Day")),
            reminders = listOf(-540, 900), categoryReminders = mapOf(
                "government" to listOf(900, 2340), "unofficial" to listOf(-600)))
        val value = Preferences(holidays = listOf(us))
        val settings = CalendarPreferences(RuntimeEnvironment.getApplication())
        settings.save(value)
        assertEquals(value, CalendarPreferences(RuntimeEnvironment.getApplication()).load())
        val text = write(value, emptyList())
        for (excluded in listOf("location", "notes", "url", "attachments")) assertFalse(excluded in text)
        val review = reviewSettings(text.byteInputStream(), Preferences(), emptyList())
        val summary = review.rows.single { it.id == "holidays" }.detail
        assertFalse("public|" in summary)
        assertTrue("Labor Day" in summary && "2027-12-25" in summary && "Christmas Day" in summary)
        assertTrue("On the day" in summary && "2 days before" in summary && "Unofficial" in summary)
        assertEquals(value, review.apply(Preferences(), setOf("holidays")))
        assertEquals(Preferences(), review.apply(Preferences(), emptySet()))
    }

    @Test fun holidayExclusionsAndRemindersAreOptionalAndLargeDateListsSurvive() {
        val region = HolidayCalendar("FR-ZONE_C", "France · Zone C", setOf("school"))
        val basic = """[{"key":"FR-ZONE_C","name":"France · Zone C","categories":["school"],"color":${region.color},"visible":true}]"""
        assertEquals(listOf(region), readHolidaySettings(basic))
        val start = LocalDate.of(2020, 1, 1)
        val calendar = region.copy(hiddenDates = (0L..2999L).mapTo(mutableSetOf()) {
            holidayDateKey(start.plusDays(it), "School break")
        })
        val value = Preferences(holidays = listOf(calendar))
        assertEquals(value, readSettings(write(value, emptyList()).byteInputStream(), Preferences(), emptyList()))
    }

    @Test fun holidayRulesRejectInvalidDatesDuplicateNamesAndInvalidReminders() {
        val region = HolidayCalendar("US", "United States")
        val valid = write(Preferences(holidays = listOf(region)), emptyList())
        fun reject(extra: String) {
            val bad = valid.replace("\"categories\":[\"public\"]", "\"categories\":[\"public\"],$extra")
            assertNotEquals(valid, bad)
            assertThrows(Exception::class.java) { readSettings(bad.byteInputStream(), prefs, emptyList()) }
        }
        reject(""""hiddenTitles":["  "]""")
        reject(""""hiddenTitles":["Labor Day","Labor Day"]""")
        reject(""""hiddenDates":["2027-02-29|Labor Day"]""")
        reject(""""hiddenDates":["2027-12-25|"]""")
        reject(""""hiddenDates":["2027-12-25"],"hiddenDates":[]""")
        reject(""""reminders":[-1440]""")
        reject(""""reminders":[0,0]""")
        reject(""""categoryReminders":{"public":[-1],"public":[]}""")
        reject(""""categoryReminders":{"bad/key":[0]}""")
        reject(""""categoryReminders":{"bank":[2147483647]}""")
        reject(""""reminders":[${(0..24).joinToString()}],"categoryReminders":{"public":[25]}""")
        reject(""""attachments":[]""")
    }

    @Test fun malformedHolidaySettingsCannotPartiallyApply() {
        val us = HolidayCalendar("US", "United States")
        val valid = write(Preferences(holidays = listOf(us, HolidayCalendar("JP", "Japan"))), emptyList())
        fun reject(old: String, bad: String) {
            assertTrue(old in valid)
            assertThrows(Exception::class.java) {
                readSettings(valid.replace(old, bad).byteInputStream(), prefs, emptyList())
            }
        }
        reject("\"US\"", "\"../US\"")
        reject("\"JP\"", "\"US\"")
        reject("\"Japan\"", "\"\\u202eJapan\"")
        reject("\"Japan\"", "\"  \"")
        reject("\"Japan\"", "\"Japan\",\"name\":\"Other\"")
        reject("[\"public\"]", "[]")
        reject("[\"public\"]", "[\"public\",\"public\"]")
        reject("\"public\"", "\"../bank\"")
        reject("\"public\"", "\"half__day\"")
        reject("\"public\"", "\"" + "a".repeat(65) + "\"")
        reject("\"color\":${us.color}", "\"color\":0")
    }

    @Test fun onlyPortableSettingsLeaveTheDevice() {
        val all = listOf(named, other, named.copy(id = 0, name = "Vault"), named.copy(id = -1, name = "Draft"))
        val value = prefs.copy(calendarRules = prefs.calendarRules + (0L to CalendarRule(hiddenCategories = setOf("Private"))))
        val text = write(value, all)
        for (excluded in listOf("Vault", "Draft", "Private", "10001", "10002", "124356", "Event-only category",
            "extraReminders", "allDayTime", "password", "encrypted", "requestedNotifications", "requestedAccess")) {
            assertFalse(excluded, excluded in text)
        }
        assertEquals(prefs.copy(hiddenCalendars = emptySet(), calendarRules = emptyMap(), extraReminders = emptyMap()),
            readSettings(text.byteInputStream(), Preferences(), emptyList()))
    }

    @Test fun ambiguousNamesOnEitherDeviceAreNeverMatched() {
        val duplicate = named.copy(id = 26)
        val source = write(calendars = listOf(named, duplicate))
        val general = prefs.copy(calendarRules = emptyMap(), hiddenCalendars = emptySet(), extraReminders = emptyMap())
        assertEquals(general, readSettings(source.byteInputStream(), Preferences(), listOf(named)))
        assertEquals(general, readSettings(write().byteInputStream(), Preferences(), listOf(named, duplicate)))
    }

    @Test fun privateAndSystemRulesWithTheSameCalendarNameStaySeparate() {
        val privateRule = CalendarRule(allDayReminders = listOf(-480))
        val source = prefs.copy(calendarRules = prefs.calendarRules + (-2L to privateRule))
        val text = write(source, listOf(named, named.copy(id = -2)))
        val restored = readSettings(text.byteInputStream(), Preferences(), listOf(named.copy(id = -9), named.copy(id = 2)))
        assertEquals(mapOf(2L to rule, -9L to privateRule), restored.calendarRules)
        assertEquals(setOf(2L), restored.hiddenCalendars)
        val onlyPrivate = readSettings(text.byteInputStream(), Preferences(), listOf(named.copy(id = -9)))
        assertEquals(mapOf(-9L to privateRule), onlyPrivate.calendarRules)
        assertTrue(onlyPrivate.hiddenCalendars.isEmpty())
        assertThrows(Exception::class.java) {
            readSettings(text.replace("PRIVATE", "ENCRYPTED").byteInputStream(), Preferences(), listOf(named))
        }
    }

    @Test fun customThemeRoundTripsWithAutomaticAndExplicitColors() {
        for (theme in listOf(CustomTheme(), prefs.customTheme, prefs.customTheme.copy(text = null))) {
            val value = Preferences(theme = ThemeMode.CUSTOM, customTheme = theme)
            val text = write(value)
            assertEquals(value, readSettings(text.byteInputStream(), Preferences(), emptyList()))
        }
    }

    @Test fun selectionPreservesUnselectedSettingsAndExcludesUnselectedCalendarNames() {
        val selection = setOf("view", "interfaceSize", "calendar:${named.id}")
        val text = ByteArrayOutputStream().also { writeSettings(it, prefs, listOf(named, other), selection) }.toString("UTF-8")
        assertFalse(text.contains(other.name))
        assertFalse(text.contains("accent"))
        val local = Preferences(theme = ThemeMode.CUSTOM)
        val review = reviewSettings(text.byteInputStream(), local, listOf(named))
        assertEquals(selection, review.rows.map { it.id }.toSet())
        assertNotNull(review.rows.single { it.title == named.name }.warning)
        assertEquals(local.copy(interfaceSize = 115), review.apply(local, setOf("interfaceSize")))
        assertEquals(local.copy(view = prefs.view, interfaceSize = 115, calendarRules = prefs.calendarRules,
            hiddenCalendars = prefs.hiddenCalendars), review.apply(local, selection))
        assertThrows(IllegalStateException::class.java) {
            checkSelectedCalendars(review.rows, selection, listOf(named.copy(name = "Different calendar")))
        }
    }

    @Test fun eachMissingCalendarGetsItsOwnDisabledWarning() {
        val review = reviewSettings(write().byteInputStream(), Preferences(), emptyList())
        val skipped = review.rows.filterNot { it.available }
        assertEquals(setOf(named.name, other.name), skipped.map { it.title }.toSet())
        assertTrue(skipped.all { it.warning != null })
        assertEquals(skipped.size, skipped.map { it.id }.toSet().size)
    }

    @Test fun malformedOrOversizedDocumentsAndInvalidUnmatchedRulesFailAsAWhole() {
        val valid = write()
        fun reject(text: String) {
            assertNotEquals(valid, text)
            assertThrows(Exception::class.java) { readSettings(text.byteInputStream(), prefs, emptyList()) }
        }
        reject(valid.dropLast(1))
        reject(valid + "{}")
        reject(" ".repeat(1024 * 1024) + valid)
        reject(valid.replace("LunaCalendar-settings", "Events"))
        reject(valid.replace("\"version\":3", "\"version\":2"))
        reject(valid.replace("\"version\":3", "\"version\":3,\"version\":3"))
        reject(valid.replace("\"interfaceSize\":115", "\"interfaceSize\":141"))
        reject(valid.replace("AMBER", "UNKNOWN"))
        reject(valid.replace(prefs.customTheme.background.toString(), "0"))
        reject(valid.replace(prefs.customTheme.cards.toString(), "12345"))
        reject(valid.replace(prefs.customTheme.accent.toString(), "-2147483648"))
        reject(valid.replace(prefs.customTheme.text.toString(), "12345"))
        reject(valid.replace("\"visible\":false", "\"visible\":\"false\""))
        reject(valid.replace("\"visible\":false", "\"id\":1,\"visible\":false"))
        reject(valid.replace(rule.color.toString(), "5"))
        reject(valid.replace("[0,20]", "[\"0\",20]"))
        reject(valid.replace("[0,20]", "[0,0]"))
        reject(valid.replace("[0,20]", "[-1]"))
        reject(valid.replace("[0,20]", "[2147483648]"))
        reject(valid.replace("[0,20]", (0..25).joinToString(prefix = "[", postfix = "]")))
        reject(valid.replace("-540", "-1440"))
        reject(valid.replace("Hidden", ""))
        reject(valid.replace("Hidden", "\\ud800"))
        reject(valid.replace("Second", "X\\u0000Y"))
        reject(valid.replace("Second", "X".repeat(65_537)))
        reject(valid.replace("Second", named.name.replace("\"", "\\\"")))
        val invalid = valid.toByteArray().also { it[valid.indexOf("Café")] = 0xff.toByte() }
        assertThrows(Exception::class.java) { readSettings(invalid.inputStream(), prefs, emptyList()) }
    }
}
