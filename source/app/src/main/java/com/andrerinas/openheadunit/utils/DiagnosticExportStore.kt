package com.andrerinas.openheadunit.utils

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/** Saves an app-owned report without depending on an OEM's document-picker activity. */
internal object DiagnosticExportStore {

    /**
     * Folder under the app's own external files directory, used on Android 9 and older.
     * Visible to a file manager as `Android/data/<pkg>/files/DiAuto/`.
     */
    const val LEGACY_SUB_DIR = "DiAuto"

    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveToDownloads(resolver: ContentResolver, fileName: String, report: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DiAuto")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Downloads could not create the report")
        try {
            write(resolver, uri, report)
            val published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }, null, null)
            if (published != 1) throw IOException("Downloads could not publish the report")
            return uri
        } catch (error: Exception) {
            // Only remove the entry created by this call; never leave a partial report behind.
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    /**
     * Android 9 and older.
     *
     * `MediaStore.Downloads` and `RELATIVE_PATH` are API 29+, and an OEM head unit often ships no
     * document picker at all, so neither of the two Android 10 paths exists here. Write into the
     * app's own external files directory instead: it needs no runtime permission, survives
     * without WRITE_EXTERNAL_STORAGE, and the result is still reachable from any file manager.
     */
    fun saveToAppStorage(context: Context, fileName: String, report: String): SavedReport {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, LEGACY_SUB_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Report directory is unavailable: ${dir.absolutePath}")
        }
        val file = File(dir, fileName)
        file.writeText(report, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return SavedReport(file, uri)
    }

    /** A report on disk together with the Uri the share flow needs. */
    data class SavedReport(val file: File, val uri: Uri)

    fun write(resolver: ContentResolver, uri: Uri, report: String) {
        val stream = resolver.openOutputStream(uri, "wt")
            ?: throw IOException("Report destination is unavailable")
        stream.bufferedWriter(Charsets.UTF_8).use { it.write(report) }
    }
}
