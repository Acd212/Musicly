package com.alvaro.musicly.ui.downloads

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.data.download.DownloadItem
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class DownloadsViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).downloadRepository

    val downloads: StateFlow<List<DownloadItem>> = repository.downloads.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    init {
        viewModelScope.launch { repository.recoverInterrupted() }
    }

    fun cancel(id: Long) = viewModelScope.launch { repository.cancel(id) }

    fun pause(id: Long) = viewModelScope.launch { repository.pause(id) }

    fun resume(id: Long) = viewModelScope.launch { repository.resume(id) }

    fun pauseAll() = viewModelScope.launch { repository.pauseAll() }

    fun resumeAll() = viewModelScope.launch { repository.resumeAll() }

    fun retry(id: Long) = viewModelScope.launch { repository.retry(id) }

    fun remove(id: Long) = viewModelScope.launch { repository.remove(id) }

    fun clearFinished() = viewModelScope.launch { repository.clearFinished() }
}
