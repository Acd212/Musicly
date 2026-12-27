package com.acd212.musicly.ui.youtube

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.acd212.musicly.MusiclyApp
import com.acd212.musicly.data.local.YouTubeHistoryEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Vista del historial de YouTube: recientes o más reproducidos. */
enum class YouTubeHistoryMode { RECENT, MOST_PLAYED }

/**
 * Historial de reproducciones de YouTube, separado del offline de
 * [com.acd212.musicly.ui.history.HistoryViewModel]. Room es la única fuente
 * de verdad a través de `MusiclyApp.youTubeHistoryRepository`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeHistoryViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).youTubeHistoryRepository

    private val _mode = MutableStateFlow(YouTubeHistoryMode.RECENT)
    val mode: StateFlow<YouTubeHistoryMode> = _mode.asStateFlow()

    val history: StateFlow<List<YouTubeHistoryEntry>> = _mode
        .flatMapLatest { mode ->
            when (mode) {
                YouTubeHistoryMode.RECENT -> repository.observeRecent()
                YouTubeHistoryMode.MOST_PLAYED -> repository.observeMostPlayed()
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList(),
        )

    fun setMode(mode: YouTubeHistoryMode) {
        _mode.value = mode
    }

    fun remove(videoId: String) = viewModelScope.launch { repository.remove(videoId) }

    fun clear() = viewModelScope.launch { repository.clearAll() }
}
