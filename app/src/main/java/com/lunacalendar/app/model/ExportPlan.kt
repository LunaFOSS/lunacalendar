package com.lunacalendar.app.model

import androidx.core.net.toUri
import android.provider.DocumentsContract
import com.lunacalendar.core.PRIVATE_CALENDAR_ID
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID

internal enum class ExportUnit(val period: ChronoUnit) {
    HOURS(ChronoUnit.HOURS), DAYS(ChronoUnit.DAYS), WEEKS(ChronoUnit.WEEKS), MONTHS(ChronoUnit.MONTHS)
}

internal data class ExportPlan(
    val id: String = UUID.randomUUID().toString(),
    val options: ExportOptions = ExportOptions(),
    val folder: String = "",
    val every: Int = 1,
    val unit: ExportUnit = ExportUnit.DAYS,
    val start: LocalDateTime = LocalDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0),
    val next: LocalDateTime = start,
    val enabled: Boolean = true,
    val last: Long? = null,
    val issue: String? = null,
) {
    val format get() = options.format
    val needsVault get() = format != TransferFile.SETTINGS && options.includesEncrypted

    fun folderLabel(): String = if (folder.isEmpty()) "" else runCatching {
        DocumentsContract.getTreeDocumentId(folder.toUri()).replace("primary:", "Internal storage/")
    }.getOrDefault(folder)

    // Always advance from the original day. A January 31 schedule goes back to the 31st in March.
    // Coalesce missed runs and use the device's current wall clock after time zone changes.
    fun occurrence(from: LocalDateTime, inclusive: Boolean = true): LocalDateTime {
        require(every in 1..999)
        if (from < start) return start
        val step = every.toLong()
        var count = unit.period.between(start, from) / step
        while (true) {
            val candidate = start.plus(count++ * step, unit.period)
            if (candidate > from || (inclusive && candidate == from)) return candidate
        }
    }

    fun validate() {
        require(UUID.fromString(id).toString() == id)
        require(every in 1..999 && format != TransferFile.READ_SETTINGS)
        require(start.year in 1900..2100)
        val tree = folder.toUri()
        require(tree.scheme == "content" && !tree.authority.isNullOrBlank() && DocumentsContract.isTreeUri(tree))
        if (format == TransferFile.SETTINGS) return
        require(options.hasSources)
        require(checkNotNull(options.system).all { it > 0 })
        require(checkNotNull(options.privateCalendars).all { it <= PRIVATE_CALENDAR_ID })
        require(checkNotNull(options.encryptedCalendars).all { it >= 0 })
        require(options.holidayCountries.all { it.length == 2 && validHolidayKey(it) })
    }
}

internal fun CalendarState.defaultExportOptions() = ExportOptions(
    system = if (calendarAccess) null else emptySet(),
    // The built-in Private calendar exists even if the user has never created a Private event.
    privateCalendars = privateCalendars.filterNot { it.id == PRIVATE_CALENDAR_ID && it.eventCount == 0 }
        .mapTo(linkedSetOf()) { it.id },
    encryptedCalendars = if (vaultExists) null else emptySet(),
    holidayCountries = holidayCountries,
)

internal val CalendarState.exportSystemIds: Set<Long>
    get() = calendars.mapTo(mutableSetOf()) { it.id }

internal val CalendarState.exportPrivateIds: Set<Long>
    get() = privateCalendars.mapTo(mutableSetOf()) { it.id }

internal val CalendarState.exportEncryptedIds: Set<Long>
    get() = encryptedCalendars.mapTo(mutableSetOf()) { it.id }.apply {
        if (0L in encryptedCategoryCounts) add(0L)
    }
