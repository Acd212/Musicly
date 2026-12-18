package com.alvaro.musicly.ui.youtube

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alvaro.musicly.MusiclyApp
import com.alvaro.musicly.R
import com.alvaro.musicly.data.youtube.YouTubeVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException

sealed interface YouTubeUiState {
    data object Idle : YouTubeUiState
    data class Loading(val query: String) : YouTubeUiState
    data class Success(val query: String, val videos: List<YouTubeVideo>) : YouTubeUiState
    data class Error(val query: String, val message: String) : YouTubeUiState
}

class YouTubeViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = (application as MusiclyApp).youTubeRepository

    private val _state = MutableStateFlow<YouTubeUiState>(YouTubeUiState.Idle)
    val state: StateFlow<YouTubeUiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.value = YouTubeUiState.Loading(trimmed)
            try {
                val videos = repository.search(trimmed)
                _state.value = YouTubeUiState.Success(trimmed, videos)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = YouTubeUiState.Error(trimmed, errorMessage(e))
            }
        }
    }

    fun cancelSearch() {
        searchJob?.cancel()
        searchJob = null
        _state.value = YouTubeUiState.Idle
    }

    private fun errorMessage(e: Exception): String {
        val app = getApplication<Application>()
        return when (e) {
            is ReCaptchaException -> app.getString(R.string.youtube_error_captcha)
            is ContentNotAvailableException -> app.getString(R.string.youtube_error_unavailable)
            is ExtractionException -> app.getString(
                R.string.youtube_error_extraction,
                e.message ?: e.javaClass.simpleName,
            )
            is IOException -> app.getString(R.string.youtube_error_network)
            else -> app.getString(
                R.string.youtube_error_extraction,
                e.message ?: e.javaClass.simpleName,
            )
        }
    }
}
