package com.alvaro.musicly.ui.playlists

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.data.local.PlaylistEntry
import com.alvaro.musicly.data.local.PlaylistSongEntry
import com.alvaro.musicly.data.local.PlaylistYouTubeItem
import com.alvaro.musicly.data.local.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class PlaylistDetailViewModel(application: Application) : AndroidViewModel(application) {

    private val playlistRepository = (application as MusiclyApp).playlistRepository
    private val libraryRepository = (application as MusiclyApp).libraryRepository

    fun playlist(id: Long) = playlistRepository.playlist(id)
    fun songEntries(id: Long): Flow<List<PlaylistSongEntry>> = playlistRepository.songEntries(id)
    fun youTubeItems(id: Long): Flow<List<PlaylistYouTubeItem>> =
        playlistRepository.youTubeItems(id)

    fun addSongs(playlistId: Long, songIds: List<Long>) {
        viewModelScope.launch { playlistRepository.addSongs(playlistId, songIds) }
    }

    fun removeSong(playlistId: Long, songId: Long) {
        viewModelScope.launch { playlistRepository.removeSong(playlistId, songId) }
    }

    fun removeYouTube(playlistId: Long, videoId: String) {
        viewModelScope.launch { playlistRepository.removeYouTubeItem(playlistId, videoId) }
    }

    fun reorderEntries(playlistId: Long, entries: List<PlaylistEntry>) {
        viewModelScope.launch { playlistRepository.reorderEntries(playlistId, entries) }
    }

    fun rename(playlistId: Long, name: String) {
        viewModelScope.launch { playlistRepository.rename(playlistId, name) }
    }

    fun delete(playlistId: Long) {
        viewModelScope.launch { playlistRepository.delete(playlistId) }
    }

    suspend fun allSongs(): List<Song> = libraryRepository.allSongsOnce()

    suspend fun exportSongs(playlistId: Long): List<Song> = playlistRepository.songsOf(playlistId)
}
