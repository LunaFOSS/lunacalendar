package com.lunacalendar.app.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.provider.DocumentsContract
import com.lunacalendar.app.AppGraph
import com.lunacalendar.app.canUseCalendar
import com.lunacalendar.app.model.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class ExportIssue(val reason: String) : Exception(reason)

internal interface ExportDestination {
    fun retain(folder: String)
    fun release(folder: String)
    fun write(plan: ExportPlan, password: CharArray?, active: () -> Boolean)
}

private const val FOLDER_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

internal fun ContentResolver.releaseExportFolder(folder: String) =
    releasePersistableUriPermission(folder.toUri(), FOLDER_FLAGS)

internal class ExportFiles(private val context: Context, private val graph: AppGraph) : ExportDestination {
    private val resolver = context.contentResolver

    override fun retain(folder: String) {
        val uri = folder.toUri()
        try {
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission && it.isWritePermission }) {
                resolver.takePersistableUriPermission(uri, FOLDER_FLAGS)
            }
        } catch (_: SecurityException) {
            throw ExportIssue("Choose a folder with permanent write access")
        }
    }

    override fun release(folder: String) = resolver.releaseExportFolder(folder)

    override fun write(plan: ExportPlan, password: CharArray?, active: () -> Boolean) {
        val settings = plan.format == TransferFile.SETTINGS
        val access = context.canUseCalendar()
        if (!settings && plan.options.includesSystem && !access) throw ExportIssue("Allow calendar access")
        val prefs = graph.settings.load()
        val tree = plan.folder.toUri()
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd-HHmmss", Locale.ROOT))
        val name = checkNotNull(plan.format.nameHint("$stamp-${plan.id.take(6)}"))
        check(active())
        val uri = try {
            DocumentsContract.createDocument(resolver, parent, plan.format.mimeType, name)
        } catch (_: Exception) { null } ?: throw ExportIssue("Check the destination folder")
        // Only touch this run's newly created document, never an earlier successful export.
        try {
            if (settings) {
                val calendars = graph.settingsCalendars(access)
                resolver.writeDocument(uri, active) { writeSettings(it, prefs, calendars) }
            } else graph.exportCalendar(resolver, uri, prefs, plan.options, password, active)
            check(active())
        } catch (failure: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw failure
        }
    }
}
