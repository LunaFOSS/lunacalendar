package com.lunacalendar.app.widget

import android.content.Context
import android.os.SystemClock
import com.lunacalendar.core.DateWindow
import com.lunacalendar.core.Event
import com.lunacalendar.core.occurrences
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Only receives visible events from an authenticated session. The persisted projection contains
 * exactly the fields the user allowed for this widget while locked. The host gets neither an
 * event ID nor access to the vault. Disk operations are serialized by the widget worker.
 */
internal class WidgetCache(
    private val directory: File,
    private val keys: WidgetKeys,
    private val elapsed: () -> Long,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    constructor(context: Context) : this(
        context.noBackupFilesDir.resolve("widgets"), AndroidWidgetKeys(), SystemClock::elapsedRealtime,
    )

    private class Snapshot(val window: DateWindow, val zone: ZoneId, val entries: List<WidgetEntry>) {
        fun slice(range: DateWindow, currentZone: ZoneId): List<WidgetEntry>? {
            if (zone != currentZone || range.from < window.from || range.until > window.until) return null
            return entries.filter { it.firstDay < range.until && it.lastDay >= range.from }
        }
    }

    // Removing the slot cancels an in-flight reveal without waiting for projection or Keystore.
    private class Reveal(val config: WidgetConfig, val until: Long) {
        @Volatile var snapshot: Snapshot? = null
    }
    private val reveals = ConcurrentHashMap<Int, Reveal>()

    private fun live(id: Int): Reveal? {
        val slot = reveals[id] ?: return null
        if (elapsed() < slot.until) return slot
        reveals.remove(id, slot)
        return null
    }

    fun expiry(id: Int): Long? = live(id)?.let { if (it.snapshot != null) it.until else null }

    fun hide(id: Int) {
        reveals.remove(id)
    }

    fun reveal(id: Int, config: WidgetConfig, events: List<Event>, window: DateWindow, untilElapsed: Long) {
        hide(id)
        val now = elapsed()
        if (config.revealMinutes <= 0 || untilElapsed <= now || config.encryptedCalendars?.isEmpty() == true) return
        val slot = Reveal(config, minOf(untilElapsed, now + config.revealMinutes * 60_000L))
        reveals[id] = slot
        try {
            val snapshot = project(id, config.copy(privacy = WidgetPrivacy.FULL), events, window)
            if (live(id) === slot) slot.snapshot = snapshot
        } finally {
            if (slot.snapshot == null) reveals.remove(id, slot)
        }
    }

    private fun file(id: Int) = directory.resolve("widget-$id")
    private fun staging(id: Int) = directory.resolve("widget-$id.new")

    fun clear(id: Int) {
        hide(id)
        Files.deleteIfExists(file(id).toPath())
        Files.deleteIfExists(staging(id).toPath())
    }

    fun destroy() {
        reveals.clear()
        if (!directory.exists()) return
        try {
            directory.listFiles()?.forEach { Files.deleteIfExists(it.toPath()) }
        } finally {
            keys.destroy()
            Files.deleteIfExists(directory.toPath())
        }
    }

    fun save(id: Int, config: WidgetConfig, events: List<Event>, window: DateWindow) {
        // A failed update must not leave deleted events or old, more permissive fields on screen.
        clear(id)
        if (config.hidden()) return
        val snapshot = project(id, config, events, window)
        val ciphertext = seal(binding(id, config), encode(snapshot, config.privacy))
        val temp = staging(id)
        try {
            temp.outputStream().use {
                it.write(ciphertext)
                it.fd.sync()
            }
            Files.move(temp.toPath(), file(id).toPath(), ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
    }

    // Null means that the caller must request an unlock, not that this range is free.
    fun read(id: Int, config: WidgetConfig, window: DateWindow): List<WidgetEntry>? {
        val currentZone = zone()
        live(id)?.let { slot ->
            val snapshot = slot.snapshot
            if (slot.config != config || snapshot != null && snapshot.zone != currentZone) {
                reveals.remove(id, slot)
            } else if (snapshot != null) {
                val entries = snapshot.slice(window, currentZone)
                if (live(id) === slot) return entries
            }
        }
        if (config.hidden()) return emptyList()
        return try {
            val bytes = file(id).inputStream().use {
                val size = it.channel.size()
                require(size in OVERHEAD.toLong()..(OVERHEAD + MAX_BYTES).toLong())
                ByteArray(size.toInt()).also { bytes -> DataInputStream(it).readFully(bytes) }
            }
            val body = open(binding(id, config), bytes)
            try { decode(body, config.privacy).slice(window, currentZone) } finally { body.fill(0) }
        } catch (_: Exception) {
            null
        }
    }

    private fun WidgetConfig.hidden() = privacy == WidgetPrivacy.HIDDEN || encryptedCalendars?.isEmpty() == true

    // The encrypted calendar selection lives in preferences, separately authenticated from
    // the snapshot. An explicit empty set must never fall back to "all" on a decryption error.
    fun sealSelection(id: Int, ids: Set<Long>): String {
        require(ids.size <= MAX_CALENDARS && ids.all { it >= 0 })
        val data = ByteBuffer.allocate(4 + ids.size * 8).putInt(ids.size)
        ids.sorted().forEach { data.putLong(it) }
        val bytes = seal(selectionBinding(id), data.array())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun openSelection(id: Int, value: String): Set<Long> {
        require(value.length <= (MAX_CALENDARS * 8 + OVERHEAD + 4) * 2)
        val bytes = Base64.getUrlDecoder().decode(value)
        require(bytes.size in (OVERHEAD + 4)..(MAX_CALENDARS * 8 + OVERHEAD + 4))
        val body = open(selectionBinding(id), bytes)
        try {
            val data = ByteBuffer.wrap(body)
            val count = data.int
            require(count in 0..MAX_CALENDARS && data.remaining() == count * 8)
            return buildSet {
                repeat(count) {
                    val calendar = data.long
                    require(calendar >= 0 && add(calendar))
                }
            }
        } finally {
            body.fill(0)
        }
    }

    private fun selectionBinding(id: Int) = ByteBuffer.allocate(8).putInt(1).putInt(id).array()

    private fun seal(binding: ByteArray, body: ByteArray): ByteArray = try {
        check(directory.isDirectory || directory.mkdirs())
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(keys.encryption(create = true)))
        cipher.updateAAD(binding)
        check(cipher.iv.size == IV_SIZE)
        cipher.iv + cipher.doFinal(body)
    } finally {
        body.fill(0)
    }

    private fun open(binding: ByteArray, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, checkNotNull(keys.encryption(create = false)),
            GCMParameterSpec(128, bytes, 0, IV_SIZE))
        cipher.updateAAD(binding)
        return cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE)
    }

    // Bind ciphertext to its widget and disclosure settings. Copying a file between widgets,
    // changing a filter or choosing a less permissive mode must never disclose an old snapshot.
    private fun binding(id: Int, config: WidgetConfig): ByteArray {
        val selection = config.encryptedCalendars
        val encoded = ByteBuffer.allocate(16 + (selection?.size ?: 0) * 8)
            .putInt(1).putInt(id).putInt(config.privacy.ordinal).putInt(selection?.size ?: -1)
        selection?.sorted()?.forEach { encoded.putLong(it) }
        return try {
            MessageDigest.getInstance("SHA-256").digest(encoded.array())
        } finally {
            encoded.array().fill(0)
        }
    }

    // Derive once per widget so opening a row never requires a Keystore call for each event.
    private fun handles(id: Int, create: Boolean): Mac? {
        if (create) check(directory.isDirectory || directory.mkdirs())
        val key = keys.handles(create) ?: return null
        val seed = Mac.getInstance(HMAC).run {
            init(key)
            doFinal(ByteBuffer.allocate(4).putInt(id).array())
        }
        return try {
            Mac.getInstance(HMAC).apply { init(SecretKeySpec(seed, HMAC)) }
        } finally {
            seed.fill(0)
        }
    }

    private fun Mac.token(eventId: Long): String {
        val bytes = doFinal(ByteBuffer.allocate(8).putLong(eventId).array())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.copyOf(16))
    }

    // Resolve only against the authenticated event list supplied by the caller.
    fun resolve(id: Int, token: String, events: List<Event>): Event? {
        if (token.length != 22) return null
        return try {
            val handles = handles(id, create = false) ?: return null
            events.firstOrNull { it.encrypted && handles.token(it.id) == token }
        } catch (_: Exception) {
            null
        }
    }

    private fun project(id: Int, config: WidgetConfig, events: List<Event>, window: DateWindow): Snapshot {
        val zone = zone()
        val mode = config.privacy
        val days = window.until.toEpochDay() - window.from.toEpochDay()
        require(days in 1..400 && mode != WidgetPrivacy.HIDDEN)
        val markers = mutableSetOf<LocalDate>()
        val projected = ArrayList<WidgetEntry>()
        val handles by lazy { checkNotNull(handles(id, create = true)) }
        outer@ for (source in events) {
            if (!source.encrypted || config.encryptedCalendars?.contains(source.importId ?: 0L) == false) continue
            var token: String? = null
            for (event in source.occurrences(window, zone)) {
                if (mode == WidgetPrivacy.INDICATORS) {
                    var day = maxOf(event.firstDay, window.from)
                    while (day <= event.lastDay && day < window.until) {
                        markers.add(day)
                        if (markers.size.toLong() == days) break@outer
                        day = day.plusDays(1)
                    }
                    continue
                }
                check(projected.size < MAX_ENTRIES)
                if (token == null) token = handles.token(source.id)
                projected.add(WidgetEntry(
                    event.start, event.end, event.allDay,
                    if (mode == WidgetPrivacy.BUSY) ENCRYPTED_LABEL else event.title.preview(),
                    if (mode == WidgetPrivacy.FULL) event.location.preview() else "",
                    event.color.takeIf { mode == WidgetPrivacy.FULL }, token = token,
                ))
            }
        }
        for (day in markers.sorted()) {
            projected.add(WidgetEntry(day.atStartOfDay(), day.plusDays(1).atStartOfDay(), true, ENCRYPTED_LABEL))
        }
        return Snapshot(window, zone, projected)
    }

    private fun String.preview(): String = if (length <= 256) this
        else take(if (this[254].isHighSurrogate()) 254 else 255) + "…"

    // The wire format omits fields entirely when their disclosure is disabled.
    private fun encode(snapshot: Snapshot, mode: WidgetPrivacy): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { data ->
            data.writeLong(snapshot.window.from.toEpochDay())
            data.writeLong(snapshot.window.until.toEpochDay())
            data.writeUTF(snapshot.zone.id)
            data.writeInt(snapshot.entries.size)
            for (item in snapshot.entries) {
                data.writeLong(item.firstDay.toEpochDay())
                if (mode == WidgetPrivacy.INDICATORS) continue
                data.writeLong(item.start.toLocalTime().toNanoOfDay())
                data.writeLong(item.end.toLocalDate().toEpochDay())
                data.writeLong(item.end.toLocalTime().toNanoOfDay())
                data.writeBoolean(item.allDay)
                data.writeUTF(checkNotNull(item.token))
                if (mode != WidgetPrivacy.BUSY) data.writeUTF(item.title)
                if (mode == WidgetPrivacy.FULL) {
                    data.writeUTF(item.location)
                    data.writeBoolean(item.color != null)
                    item.color?.let { data.writeInt(it) }
                }
                check(bytes.size() <= MAX_BYTES)
            }
        }
        return bytes.toByteArray()
    }

    private fun decode(bytes: ByteArray, mode: WidgetPrivacy): Snapshot =
        DataInputStream(bytes.inputStream()).use { data ->
            fun date() = LocalDate.ofEpochDay(data.readLong())
            fun time() = LocalTime.ofNanoOfDay(data.readLong())
            val window = DateWindow(date(), date())
            val zone = ZoneId.of(data.readUTF())
            val count = data.readInt()
            require(count in 0..MAX_ENTRIES)
            val entries = List(count) {
                val day = date()
                if (mode == WidgetPrivacy.INDICATORS) {
                    WidgetEntry(day.atStartOfDay(), day.plusDays(1).atStartOfDay(), true, ENCRYPTED_LABEL)
                } else {
                    val start = LocalDateTime.of(day, time())
                    val end = LocalDateTime.of(date(), time())
                    val allDay = data.readBoolean()
                    val token = data.readUTF()
                    val title = if (mode == WidgetPrivacy.BUSY) ENCRYPTED_LABEL else data.readUTF()
                    val location = if (mode == WidgetPrivacy.FULL) data.readUTF() else ""
                    val color = if (mode == WidgetPrivacy.FULL && data.readBoolean()) data.readInt() else null
                    WidgetEntry(start, end, allDay, title, location, color, token = token)
                }
            }
            require(data.read() == -1)
            Snapshot(window, zone, entries)
        }

    private companion object {
        const val ENCRYPTED_LABEL = "Encrypted event"
        const val CIPHER = "AES/GCM/NoPadding"
        const val HMAC = "HmacSHA256"
        const val IV_SIZE = 12
        const val OVERHEAD = IV_SIZE + 16
        const val MAX_CALENDARS = 25_000
        const val MAX_BYTES = 4 * 1024 * 1024
        const val MAX_ENTRIES = 16_384
    }
}
