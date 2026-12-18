package com.alvaro.musicly.ui.tags

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import com.alvaro.musicly.data.metadata.CoverProcessor
import com.alvaro.musicly.data.metadata.EditableTags
import com.alvaro.musicly.data.metadata.MetadataCandidate
import com.alvaro.musicly.data.metadata.SongFileAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SearchMetadataViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MusiclyApp
    private val repository = app.libraryRepository
    private val metadata = app.metadataRepository

    suspend fun loadSong(songId: Long): Song? = repository.songById(songId)

    suspend fun loadTags(song: Song): EditableTags = withContext(Dispatchers.IO) {
        val tag = SongFileAccess.readTags(app, song)
        if (tag == null) {
            EditableTags(
                title = song.title,
                artist = song.artist,
                album = song.album,
                year = song.year.takeIf { it > 0 }?.toString().orEmpty(),
                trackNumber = song.trackNumber.takeIf { it > 0 }?.toString().orEmpty(),
            )
        } else {
            tag.copy(
                title = tag.title.ifBlank { song.title },
                year = tag.year.ifBlank { song.year.takeIf { it > 0 }?.toString().orEmpty() },
                trackNumber = tag.trackNumber.ifBlank {
                    song.trackNumber.takeIf { it > 0 }?.toString().orEmpty()
                },
            )
        }
    }

    suspend fun search(title: String, artist: String): Result<List<MetadataCandidate>> =
        metadata.search(title, artist)

    suspend fun applyCandidate(
        song: Song,
        baseTags: EditableTags,
        candidate: MetadataCandidate,
        selected: Set<String>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val path = song.filePath
            if (path.isNullOrBlank()) error(getApplication<Application>().getString(R.string.no_file_path))
            var merged = baseTags
            if ("title" in selected) merged = merged.copy(title = candidate.title)
            if ("artist" in selected) merged = merged.copy(artist = candidate.artist)
            if ("album" in selected && candidate.album != null) merged = merged.copy(album = candidate.album)
            if ("year" in selected && candidate.year != null) merged = merged.copy(year = candidate.year.toString())
            if ("track" in selected && candidate.trackNumber != null) {
                merged = merged.copy(trackNumber = candidate.trackNumber.toString())
            }
            if ("disc" in selected && candidate.discNumber != null) {
                merged = merged.copy(discNumber = candidate.discNumber.toString())
            }
            if ("genre" in selected && candidate.genre != null) merged = merged.copy(genre = candidate.genre)

            var artwork: ByteArray? = null
            if ("cover" in selected && candidate.coverUrl != null) {
                val raw = metadata.fetchCover(candidate.coverUrl)
                    ?: error(getApplication<Application>().getString(R.string.cover_download_error))
                artwork = CoverProcessor.process(raw)
                    ?: error(getApplication<Application>().getString(R.string.cover_process_error))
            }

            SongFileAccess.save(app, song, merged, artwork, false).getOrThrow()
            AlbumArtLoader.invalidate(getApplication(), song.mediaId)
            repository.updateSongInfo(
                song = song,
                title = merged.title.trim().ifEmpty { getApplication<Application>().getString(R.string.untitled_song) },
                artist = merged.artist.trim().ifEmpty { getApplication<Application>().getString(R.string.unknown_artist) },
                album = merged.album.trim().ifEmpty { getApplication<Application>().getString(R.string.unknown_album) },
                trackNumber = merged.trackNumber.trim().toIntOrNull() ?: 0,
                year = merged.year.trim().take(4).toIntOrNull() ?: 0,
                genre = merged.genre.trim(),
            )
        }
    }
}
