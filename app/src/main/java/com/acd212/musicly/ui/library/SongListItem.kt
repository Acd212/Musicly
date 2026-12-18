package com.acd212.musicly.ui.library

import com.acd212.musicly.data.local.Song

data class SongListItem(
    val song: Song,
    val isFavorite: Boolean,
)
