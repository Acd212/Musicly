package com.alvaro.musicly.ui.queue

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.data.local.PlaylistYouTubeItem
import kotlinx.coroutines.launch

class QueueViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).playlistRepository

    fun saveAsPlaylist(
        name: String,
        songIds: List<Long>,
        youTubeItems: List<PlaylistYouTubeItem> = emptyList(),
    ) {
        if (name.isBlank() || (songIds.isEmpty() && youTubeItems.isEmpty())) return
        viewModelScope.launch {
            val id = repository.create(name)
            repository.addSongs(id, songIds)
            youTubeItems.forEach { repository.addYouTubeItem(id, it) }
        }
    }
}
