package com.alvaro.musicly.data.metadata

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.AllFilesAccess
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.local.MusicLibraryRepository
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.local.StorageAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Búsqueda automática de metadatos para canciones nuevas con campos vacíos o
 * incompletos. Nunca sobrescribe campos existentes y respeta el límite de
 * MusicBrainz (~1 petición/s). Si falla la red o no hay coincidencia fiable,
 * deja la canción intacta para que el usuario pueda usar la búsqueda manual.
 */
class AutoMetadataResolver(
    private val context: Context,
    private val libraryRepository: MusicLibraryRepository,
    private val metadataRepository: MetadataRepository,
    private val settings: AppSettings,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val unknownArtist = context.getString(R.string.unknown_artist)
    private val unknownAlbum = context.getString(R.string.unknown_album)
    private val untitledSong = context.getString(R.string.untitled_song)

    fun launchResolve(songs: List<Song>) {
        if (songs.isEmpty()) return
        scope.launch {
            val updated = resolveNow(songs)
            if (updated > 0) Log.i(TAG, "Metadatos automáticos aplicados a $updated canción(es)")
        }
    }

    suspend fun resolveNow(songs: List<Song>): Int = withContext(Dispatchers.IO) {
        if (!settings.autoMetadataEnabled) {
            Log.i(TAG, "Búsqueda automática desactivada; se omiten ${songs.size} canción(es) nuevas")
            return@withContext 0
        }
        var updated = 0
        var attempted = false
        for (song in songs) {
            if (!needsMetadata(song)) continue
            // MusicBrainz limita a ~1 petición/s; se espera entre canciones.
            if (attempted) delay(MUSICBRAINZ_INTERVAL_MS)
            attempted = true
            if (runCatching { resolve(song) }.getOrDefault(false)) updated++
        }
        updated
    }

    private suspend fun resolve(song: Song): Boolean {
        val path = song.filePath ?: return false
        val file = File(path)
        val extension = file.extension.lowercase(Locale.ROOT)
        if (extension == "aac" || extension == "wav") {
            Log.i(TAG, "Formato sin escritura de etiquetas; se omite ${file.name}")
            return false
        }
        if (StorageAccess(context).needsAccess(path)) {
            Log.i(TAG, "Sin acceso de escritura a la microSD; se omite ${file.name}")
            return false
        }
        if (AllFilesAccess.needsAccessForInternal(path)) {
            Log.i(TAG, "Sin «Acceso a todos los archivos»; se omite ${file.name}")
            return false
        }
        if (!SongFileAccess.canRead(context, song)) return false
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.i(TAG, "Sin permiso de escritura; se omite ${file.name}")
            return false
        }

        val titleMissing = isTitleMissing(song, file)
        val artistMissing = isArtistMissing(song)
        val albumMissing = isAlbumMissing(song)
        if (!titleMissing && !artistMissing && !albumMissing) return false

        val queryTitle = if (titleMissing) titleFromFile(file) else song.title.trim()
        if (queryTitle.isBlank()) return false
        val queryArtist = if (artistMissing) "" else song.artist.trim()

        val candidates = metadataRepository.search(queryTitle, queryArtist).getOrElse { error ->
            Log.i(TAG, "Sin búsqueda automática para ${file.name}: ${error.message}")
            return false
        }
        val candidate = candidates.firstOrNull { isReliable(it, queryTitle, queryArtist) }
        if (candidate == null) {
            Log.i(TAG, "Sin coincidencia fiable para ${file.name}")
            return false
        }

        val current = SongFileAccess.readTags(context, song) ?: EditableTags(
            title = if (titleMissing) "" else song.title.trim(),
            artist = if (artistMissing) "" else song.artist.trim(),
            album = if (albumMissing) "" else song.album.trim(),
            year = song.year.takeIf { it > 0 }?.toString().orEmpty(),
            trackNumber = song.trackNumber.takeIf { it > 0 }?.toString().orEmpty(),
        )
        var merged = current
        var changed = false

        // Solo se rellenan campos vacíos o desconocidos; nunca se pisan los existentes.
        if (titleMissing && candidate.title.isNotBlank()) {
            merged = merged.copy(title = candidate.title)
            changed = true
        }
        if (artistMissing && candidate.artist.isNotBlank()) {
            merged = merged.copy(artist = candidate.artist)
            changed = true
        }
        if (albumMissing && !candidate.album.isNullOrBlank()) {
            merged = merged.copy(album = candidate.album)
            changed = true
        }
        if (merged.year.isBlank() && candidate.year != null) {
            merged = merged.copy(year = candidate.year.toString())
            changed = true
        }
        if (merged.trackNumber.isBlank() && candidate.trackNumber != null) {
            merged = merged.copy(trackNumber = candidate.trackNumber.toString())
            changed = true
        }
        if (merged.discNumber.isBlank() && candidate.discNumber != null) {
            merged = merged.copy(discNumber = candidate.discNumber.toString())
            changed = true
        }
        if (merged.genre.isBlank() && !candidate.genre.isNullOrBlank()) {
            merged = merged.copy(genre = candidate.genre)
            changed = true
        }

        var artwork: ByteArray? = null
        if (current.artworkBytes == null && candidate.coverUrl != null) {
            val raw = runCatching { metadataRepository.fetchCover(candidate.coverUrl) }.getOrNull()
            if (raw != null) {
                artwork = CoverProcessor.process(raw)
            }
        }
        if (artwork != null) changed = true
        if (!changed) return false

        val saved = SongFileAccess.save(context, song, merged, artwork, false)
        saved.getOrElse { error ->
            Log.i(TAG, "No se pudieron guardar metadatos automáticos: ${error.message}")
            return false
        }
        AlbumArtLoader.invalidate(context, song.mediaId)
        libraryRepository.updateSongInfo(
            song = song,
            title = merged.title.trim().ifEmpty { untitledSong },
            artist = merged.artist.trim().ifEmpty { unknownArtist },
            album = merged.album.trim().ifEmpty { unknownAlbum },
            trackNumber = merged.trackNumber.trim().toIntOrNull() ?: 0,
            year = merged.year.trim().take(4).toIntOrNull() ?: 0,
            genre = merged.genre.trim(),
        )
        Log.i(TAG, "Metadatos automáticos aplicados a ${file.name} (${candidate.source})")
        return true
    }

    private fun needsMetadata(song: Song): Boolean {
        val file = song.filePath?.let(::File) ?: return false
        return isTitleMissing(song, file) || isArtistMissing(song) || isAlbumMissing(song)
    }

    private fun isTitleMissing(song: Song, file: File): Boolean {
        val title = song.title.trim()
        if (title.isEmpty() || title == untitledSong) return true
        return normalize(title) == normalize(file.nameWithoutExtension)
    }

    private fun isArtistMissing(song: Song): Boolean {
        val artist = song.artist.trim()
        return artist.isEmpty() || artist == unknownArtist
    }

    private fun isAlbumMissing(song: Song): Boolean {
        val album = song.album.trim()
        return album.isEmpty() || album == unknownAlbum
    }

    private fun titleFromFile(file: File): String =
        file.nameWithoutExtension
            .replace('_', ' ')
            .replace(Regex("^\\d{1,3}\\s*[-. ]\\s*"), "")
            .trim()

    private fun isReliable(
        candidate: MetadataCandidate,
        queryTitle: String,
        queryArtist: String,
    ): Boolean {
        if (!titlesMatch(queryTitle, candidate.title)) return false
        if (queryArtist.isNotBlank() && !artistsMatch(queryArtist, candidate.artist)) return false
        return true
    }

    private fun titlesMatch(left: String, right: String): Boolean {
        val a = normalize(left)
        val b = normalize(right)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if ((a.length >= 3 && b.contains(a)) || (b.length >= 3 && a.contains(b))) return true
        val tokensA = tokens(a)
        val tokensB = tokens(b)
        val common = tokensA.intersect(tokensB).size
        return common > 0 && common.toDouble() / minOf(tokensA.size, tokensB.size) >= 0.6
    }

    private fun artistsMatch(left: String, right: String): Boolean {
        val a = normalize(left)
        val b = normalize(right)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b || a.contains(b) || b.contains(a)) return true
        val tokensA = tokens(a)
        val tokensB = tokens(b)
        val common = tokensA.intersect(tokensB).size
        return common > 0 && common.toDouble() / minOf(tokensA.size, tokensB.size) >= 0.5
    }

    private fun tokens(value: String): Set<String> =
        value.split(' ').filter { it.length > 1 }.ifEmpty { value.split(' ') }.toSet()

    private fun normalize(value: String): String {
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private companion object {
        const val TAG = "MusiclyAutoMetadata"
        const val MUSICBRAINZ_INTERVAL_MS = 1100L
    }
}
