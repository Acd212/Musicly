package com.alvaro.musicly.data.metadata

import android.content.Context
import android.media.MediaScannerConnection
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.AllFilesAccess
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.local.StorageAccess
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StorageAccessRequiredException(message: String) : IllegalStateException(message)

class AllFilesAccessRequiredException(message: String) : IllegalStateException(message)

/**
 * Lectura y escritura de etiquetas/carátula resolviendo el almacenamiento:
 * archivos internos directamente y microSD mediante copia temporal + SAF.
 */
object SongFileAccess {

    fun canRead(context: Context, song: Song): Boolean {
        val path = song.filePath ?: return false
        return if (StorageAccess.isRemovablePath(path)) {
            StorageAccess(context).documentUriFor(path) != null
        } else {
            val file = File(path)
            file.isFile && file.canRead()
        }
    }

    fun readTags(context: Context, song: Song): EditableTags? {
        val path = song.filePath ?: return null
        if (!StorageAccess.isRemovablePath(path)) {
            return TagEditor.read(File(path))
        }
        val storage = StorageAccess(context)
        val uri = storage.documentUriFor(path) ?: return null
        val temp = tempFile(context, song, path)
        return try {
            if (!storage.copyToFile(uri, temp)) null else TagEditor.read(temp)
        } finally {
            runCatching { temp.delete() }
        }
    }

    fun save(
        context: Context,
        song: Song,
        tags: EditableTags,
        newArtwork: ByteArray?,
        removeArtwork: Boolean,
    ): Result<Unit> {
        val path = song.filePath ?: return Result.failure(
            IllegalStateException(context.getString(R.string.no_file_path)),
        )
        if (!StorageAccess.isRemovablePath(path)) {
            if (AllFilesAccess.needsAccessForInternal(path)) {
                return Result.failure(
                    AllFilesAccessRequiredException(
                        context.getString(R.string.all_files_access_save_needed),
                    ),
                )
            }
            return TagEditor.save(context, File(path), tags, newArtwork, removeArtwork)
        }
        val storage = StorageAccess(context)
        val uri = storage.documentUriFor(path) ?: return Result.failure(
            StorageAccessRequiredException(context.getString(R.string.sd_access_needed)),
        )
        return runCatching {
            val temp = tempFile(context, song, path)
            try {
                if (!storage.copyToFile(uri, temp)) {
                    error("No se pudo leer el archivo de la microSD")
                }
                TagEditor.save(context, temp, tags, newArtwork, removeArtwork).getOrThrow()
                storage.writeFromFile(uri, temp).getOrThrow()

                // Releer desde la tarjeta para confirmar que quedó bien escrito.
                val check = File(temp.parentFile, "check_${temp.name}")
                try {
                    if (!storage.copyToFile(uri, check)) {
                        error("No se pudo verificar el archivo escrito")
                    }
                    val readBack = TagEditor.read(check)
                        ?: error("No se pudo releer la etiqueta escrita")
                    verify(tags, newArtwork, readBack)
                } finally {
                    runCatching { check.delete() }
                }
                scanFileAndWait(context, path)
            } finally {
                runCatching { temp.delete() }
            }
        }
    }

    private fun tempFile(context: Context, song: Song, path: String): File {
        val dir = File(context.cacheDir, "tagwork").apply { mkdirs() }
        val extension = path.substringAfterLast('.', "audio").ifBlank { "audio" }
        return File(dir, "tag_${song.mediaId}_${System.currentTimeMillis()}.$extension")
    }

    private fun verify(expected: EditableTags, newArtwork: ByteArray?, check: EditableTags) {
        val title = expected.title.trim()
        val artist = expected.artist.trim()
        val album = expected.album.trim()
        if (title.isNotEmpty() && check.title != title) error("La verificación del título falló")
        if (artist.isNotEmpty() && check.artist != artist) error("La verificación del artista falló")
        if (album.isNotEmpty() && check.album != album) error("La verificación del álbum falló")
        if (newArtwork != null && check.artworkBytes == null) {
            error("La verificación de la carátula falló")
        }
    }

    private fun scanFileAndWait(context: Context, path: String) {
        val latch = CountDownLatch(1)
        MediaScannerConnection.scanFile(
            context.applicationContext,
            arrayOf(path),
            null,
        ) { _, _ -> latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
    }
}
