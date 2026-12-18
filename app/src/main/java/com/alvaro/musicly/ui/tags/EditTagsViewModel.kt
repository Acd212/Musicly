package com.alvaro.musicly.ui.tags

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import com.alvaro.musicly.data.metadata.EditableTags
import com.alvaro.musicly.data.metadata.SongFileAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class EditTagsViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).libraryRepository

    suspend fun loadSong(songId: Long): Song? = repository.songById(songId)

    suspend fun loadTags(song: Song): EditableTags = withContext(Dispatchers.IO) {
        val tag = SongFileAccess.readTags(getApplication(), song)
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
                artist = tag.artist.ifBlank { "" },
                album = tag.album.ifBlank { "" },
                genre = tag.genre.ifBlank { song.genre },
                year = tag.year.ifBlank { song.year.takeIf { it > 0 }?.toString().orEmpty() },
                trackNumber = tag.trackNumber.ifBlank {
                    song.trackNumber.takeIf { it > 0 }?.toString().orEmpty()
                },
            )
        }
    }

    suspend fun save(
        song: Song,
        tags: EditableTags,
        newArtwork: ByteArray?,
        removeArtwork: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val path = song.filePath
        if (path.isNullOrBlank()) {
            return@withContext Result.failure(
                IllegalStateException(getApplication<Application>().getString(R.string.no_file_path)),
            )
        }
        val result = SongFileAccess.save(
            getApplication(),
            song,
            tags,
            newArtwork,
            removeArtwork,
        )
        if (result.isSuccess) {
            val app = getApplication<Application>()
            AlbumArtLoader.invalidate(app, song.mediaId)
            repository.updateSongInfo(
                song = song,
                title = tags.title.trim().ifEmpty { app.getString(R.string.untitled_song) },
                artist = tags.artist.trim().ifEmpty { app.getString(R.string.unknown_artist) },
                album = tags.album.trim().ifEmpty { app.getString(R.string.unknown_album) },
                trackNumber = tags.trackNumber.trim().toIntOrNull() ?: 0,
                year = tags.year.trim().toIntOrNull() ?: 0,
                genre = tags.genre.trim(),
            )
        }
        result
    }
}
