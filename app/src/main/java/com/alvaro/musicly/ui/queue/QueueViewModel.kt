package com.alvaro.musicly.ui.queue

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.data.local.PlaylistAppend
import com.alvaro.musicly.data.local.PlaylistSummary
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class QueueViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).playlistRepository

    val playlists: StateFlow<List<PlaylistSummary>> = repository.summaries.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList(),
    )

    /** Añade la cola a una lista existente conservando el orden mixto. */
    fun saveToPlaylist(playlistId: Long, entries: List<PlaylistAppend>) {
        if (entries.isEmpty()) return
        viewModelScope.launch { repository.appendEntries(playlistId, entries) }
    }

    /** Listas actuales leídas de una vez (para el diálogo de guardado). */
    suspend fun playlistsOnce(): List<PlaylistSummary> = repository.summariesOnce()

    /** Crea una lista nueva y vuelca la cola en orden. */
    fun createAndSave(name: String, entries: List<PlaylistAppend>) {
        if (name.isBlank() || entries.isEmpty()) return
        viewModelScope.launch {
            val id = repository.create(name)
            repository.appendEntries(id, entries)
        }
    }
}
