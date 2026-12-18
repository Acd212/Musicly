package com.alvaro.musicly.ui.library

import com.alvaro.musicly.data.local.Song

data class SongListItem(
    val song: Song,
    val isFavorite: Boolean,
)
