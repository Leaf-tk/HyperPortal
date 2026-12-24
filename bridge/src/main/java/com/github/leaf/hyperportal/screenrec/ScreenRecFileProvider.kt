// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.github.leaf.hyperportal.util.PortalLog
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.UUID

/**
 * Private non-exported ContentProvider for staging cropped or original images
 * shared or copied from [ScreenRecognitionActivity]. Third-party apps only
 * receive access via explicit temporary URI grants.
 */
class ScreenRecFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        val file = resolveSafeFile(uri) ?: return null
        val lower = file.name.lowercase()
        return when {
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".heic") || lower.endsWith(".heif") -> "image/heif"
            lower.endsWith(".png") -> "image/png"
            else -> "application/octet-stream"
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val file = resolveSafeFile(uri) ?: return null
        if (!file.exists()) return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { index ->
            when (cols[index]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode.contains('w', ignoreCase = true)) {
            throw SecurityException("ScreenRecFileProvider is read-only")
        }
        val file = resolveSafeFile(uri) ?: throw FileNotFoundException("Invalid URI: $uri")
        if (!file.isFile) {
            throw FileNotFoundException("Missing staged file: ${file.name}")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private fun resolveSafeFile(uri: Uri): File? {
        val ctx = context ?: return null
        val name = uri.lastPathSegment ?: return null
        if (!isSafeFileName(name)) return null
        val dir = shareDir(ctx)
        val file = File(dir, name)
        return try {
            val canonicalDir = dir.canonicalPath + File.separator
            if (file.canonicalPath.startsWith(canonicalDir)) file else null
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val TAG = "HyperPortal/ScreenRecFile"
        private const val SHARE_DIR_NAME = "screenrec_share"
        private const val MAX_AGE_MS = 5 * 60 * 1000L

        private fun shareDir(context: Context): File =
            File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }

        private fun isSafeFileName(name: String): Boolean {
            if (name.isEmpty() || name.length > 128) return false
            if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
            return name.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
        }

        @JvmStatic
        fun extensionForMime(mimeType: String?): String =
            when (mimeType?.lowercase()?.trim()) {
                "image/gif" -> ".gif"
                "image/webp" -> ".webp"
                "image/jpeg", "image/jpg" -> ".jpg"
                "image/heif", "image/heic" -> ".heif"
                else -> ".png"
            }

        @JvmStatic
        @JvmOverloads
        fun stageFile(
            context: Context,
            sourceFile: File,
            mimeType: String?,
            namePrefix: String = "orig",
        ): Uri? {
            if (!sourceFile.isFile || sourceFile.length() <= 0L) return null
            return try {
                cleanupOldFiles(context)
                val ext = extensionForMime(mimeType)
                val prefix = namePrefix.filter { it.isLetterOrDigit() || it == '_' }.ifBlank { "orig" }
                val fileName = "${prefix}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}$ext"

                val dest = File(shareDir(context), fileName)
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(dest).use { out ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                        out.flush()
                    }
                }
                Uri.Builder()
                    .scheme("content")
                    .authority(ScreenRecognitionContract.SCREENREC_FILE_AUTHORITY)
                    .appendPath(fileName)
                    .build()
            } catch (t: Throwable) {
                PortalLog.w(TAG, "stageFile failed", t)
                null
            }
        }

        @JvmStatic
        fun stagePng(context: Context, bitmap: Bitmap): Uri? {
            return try {
                cleanupOldFiles(context)
                val fileName = "crop_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.png"
                val file = File(shareDir(context), fileName)
                FileOutputStream(file).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        file.delete()
                        return null
                    }
                    out.flush()
                }
                Uri.Builder()
                    .scheme("content")
                    .authority(ScreenRecognitionContract.SCREENREC_FILE_AUTHORITY)
                    .appendPath(fileName)
                    .build()
            } catch (t: Throwable) {
                PortalLog.w(TAG, "stagePng failed", t)
                null
            }
        }

        @JvmStatic
        fun cleanupOldFiles(context: Context) {
            try {
                val dir = File(context.cacheDir, SHARE_DIR_NAME)
                if (!dir.isDirectory) return
                val cutoff = System.currentTimeMillis() - MAX_AGE_MS
                dir.listFiles()?.forEach { f ->
                    if (f.isFile && f.lastModified() < cutoff) {
                        f.delete()
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }
}
