package com.alvaro.musicly.data.cloud

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Guarda una canción de Drive en `Music/Musicly/Nube/Google Drive/<ruta>`. */
class CloudMediaSaver(private val context: Context) {

    data class SavedAudio(
        val path: String?,
        val contentUri: String,
        val mediaId: Long,
        val durationMs: Long = 0L,
    )

    private val resolver get() = context.contentResolver
    private val collection get() = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    private val baseSegments = listOf("Musicly", "Nube", "Google Drive")

    private fun safeRelativeDir(relativeDir: String): String =
        relativeDir.split('/')
            .map { sanitizeSegment(it) }
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .joinToString("/")

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .take(80)

    private fun sanitizeBase(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .take(120)
            .ifBlank { "Audio" }

    private fun relativePathFor(dir: String): String = buildString {
        append(Environment.DIRECTORY_MUSIC)
        baseSegments.forEach { append('/').append(it) }
        if (dir.isNotBlank()) append('/').append(dir)
    }

    fun save(
        source: File,
        relativeDir: String,
        baseName: String,
        extension: String,
        mimeType: String,
    ): SavedAudio {
        val dir = safeRelativeDir(relativeDir)
        val ext = sanitizeSegment(extension).lowercase().ifBlank { "audio" }
        val base = sanitizeBase(baseName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveScoped(source, dir, base, ext, mimeType)
        }
        return saveLegacy(source, dir, base, ext, mimeType)
    }

    private fun saveScoped(
        source: File,
        dir: String,
        base: String,
        ext: String,
        mimeType: String,
    ): SavedAudio {
        val relPath = relativePathFor(dir)
        val name = uniqueScopedName(relPath, base, ext)
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.RELATIVE_PATH, relPath)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw IOException("No se pudo crear el archivo en la carpeta de nube")
        try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("No se pudo escribir la copia de nube")
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        val mediaId = runCatching { ContentUris.parseId(uri) }.getOrDefault(0L)
        val path = queryDataPath(uri) ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "${baseSegments.joinToString("/")}/${if (dir.isBlank()) "" else "$dir/"}$name",
        ).absolutePath
        return SavedAudio(
            path = path,
            contentUri = uri.toString(),
            mediaId = mediaId,
            durationMs = queryDuration(uri),
        )
    }

    private fun saveLegacy(
        source: File,
        dir: String,
        base: String,
        ext: String,
        mimeType: String,
    ): SavedAudio {
        val root = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            baseSegments.joinToString("/"),
        )
        val targetDir = if (dir.isBlank()) root else File(root, dir)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IOException("No se pudo crear la carpeta de nube")
        }
        var name = "$base.$ext"
        var counter = 1
        while (File(targetDir, name).exists()) {
            name = "$base ($counter).$ext"
            counter++
        }
        val target = File(targetDir, name)
        source.copyTo(target, overwrite = false)
        scanAndWait(target.absolutePath, mimeType)
        val found = queryByPath(target.absolutePath)
        val mediaId = found?.first ?: CloudIds.localFallbackId(target.absolutePath)
        val contentUri = if (found != null) {
            ContentUris.withAppendedId(collection, found.first).toString()
        } else {
            Uri.fromFile(target).toString()
        }
        val durationMs = if (found != null) {
            queryDuration(ContentUris.withAppendedId(collection, found.first))
        } else {
            AudioDuration.of(target)
        }
        return SavedAudio(
            path = target.absolutePath,
            contentUri = contentUri,
            mediaId = mediaId,
            durationMs = durationMs,
        )
    }

    private fun queryDuration(uri: Uri): Long = runCatching {
        resolver.query(uri, arrayOf(MediaStore.Audio.Media.DURATION), null, null, null)?.use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }.getOrNull() ?: 0L

    private fun uniqueScopedName(relPath: String, base: String, ext: String): String {
        val existing = mutableSetOf<String>()
        runCatching {
            resolver.query(
                collection,
                arrayOf(MediaStore.Audio.Media.DISPLAY_NAME),
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("$relPath/%"),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let(existing::add)
                }
            }
        }
        var name = "$base.$ext"
        var counter = 1
        while (name in existing) {
            name = "$base ($counter).$ext"
            counter++
        }
        return name
    }

    private fun queryDataPath(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    private fun queryByPath(path: String): Pair<Long, String?>? = runCatching {
        resolver.query(
            collection,
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA),
            "${MediaStore.Audio.Media.DATA} = ?",
            arrayOf(path),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) to cursor.getString(1) else null
        }
    }.getOrNull()

    private fun scanAndWait(path: String, mimeType: String) {
        val latch = CountDownLatch(1)
        runCatching {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(path),
                arrayOf(mimeType),
            ) { _, _ -> latch.countDown() }
        }
        runCatching { latch.await(5, TimeUnit.SECONDS) }
    }

    fun freeBytes(): Long {
        val dir = Environment.getExternalStorageDirectory()
        return runCatching {
            android.os.StatFs(dir.absolutePath).availableBytes
        }.getOrDefault(Long.MAX_VALUE)
    }
}
