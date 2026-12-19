package com.alvaro.musicly.ui.nowplaying

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.metadata.LyricsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class NowPlayingViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MusiclyApp
    private val repository = app.libraryRepository
    private val lyricsRepository = LyricsRepository()

    val favoriteIds = repository.favoriteIds.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    fun toggleFavorite(songId: Long) {
        viewModelScope.launch { repository.toggleFavorite(songId) }
    }

    suspend fun loadLyrics(songId: Long): String? {
        val song = app.database.songDao().byId(songId) ?: return null
        // Las pistas en streaming no tienen .lrc local.
        if (song.isCloudStreaming) return null
        return lyricsRepository.load(song)
    }

    /** Biblioteca completa, para el anterior/siguiente cuando la cola no tiene vecinos. */
    suspend fun allSongs(): List<Song> = app.database.songDao().allOnceOrdered()
}
