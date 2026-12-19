package com.alvaro.musicly.data.local

import kotlinx.coroutines.flow.Flow

class PlaylistRepository(
    private val playlistDao: PlaylistDao,
    private val songDao: SongDao,
) {

    val summaries: Flow<List<PlaylistSummary>> = playlistDao.observeSummaries()

    suspend fun summariesOnce(): List<PlaylistSummary> = playlistDao.summariesOnce()

    fun playlist(id: Long): Flow<Playlist?> = playlistDao.observePlaylist(id)
    fun songEntries(id: Long): Flow<List<PlaylistSongEntry>> = playlistDao.observeSongEntries(id)

    /** Orden mixto (canciones + YouTube): posición = índice en la lista mostrada. */
    suspend fun reorderEntries(playlistId: Long, entries: List<PlaylistEntry>) {
        entries.forEachIndexed { index, entry ->
            when (entry) {
                is PlaylistEntry.Local ->
                    playlistDao.updatePosition(playlistId, entry.song.mediaId, index)
                is PlaylistEntry.YouTube ->
                    playlistDao.updateYouTubePosition(playlistId, entry.item.videoId, index)
            }
        }
    }

    suspend fun create(name: String): Long =
        playlistDao.insert(Playlist(name = name.trim(), createdAt = System.currentTimeMillis()))

    suspend fun rename(id: Long, name: String) = playlistDao.rename(id, name.trim())

    suspend fun delete(id: Long) = playlistDao.delete(id)

    suspend fun addSongs(playlistId: Long, songIds: List<Long>) {
        songIds.forEach { playlistDao.addSong(playlistId, it) }
    }

    /** Devuelve true si la canción se añadió; false si ya estaba en la lista. */
    suspend fun addSong(playlistId: Long, songId: Long): Boolean =
        playlistDao.addSongChecked(playlistId, songId)

    suspend fun removeSong(playlistId: Long, songId: Long) =
        playlistDao.removeSong(playlistId, songId)

    suspend fun move(playlistId: Long, from: Int, to: Int) {
        val ids = playlistDao.songIds(playlistId).toMutableList()
        if (from !in ids.indices || to !in ids.indices) return
        val moved = ids.removeAt(from)
        ids.add(to, moved)
        playlistDao.reorderSongs(playlistId, ids)
    }

    suspend fun reorder(playlistId: Long, songIds: List<Long>) {
        val current = playlistDao.songIds(playlistId)
        if (songIds.size != current.size || songIds.toSet() != current.toSet()) return
        playlistDao.reorderSongs(playlistId, songIds)
    }

    suspend fun songsOf(playlistId: Long): List<Song> = playlistDao.songsOf(playlistId)

    fun youTubeItems(playlistId: Long): Flow<List<PlaylistYouTubeItem>> =
        playlistDao.observeYouTubeItems(playlistId)

    suspend fun addYouTubeItem(playlistId: Long, item: PlaylistYouTubeItem) =
        playlistDao.addYouTubeItem(item.copy(playlistId = playlistId))

    suspend fun removeYouTubeItem(playlistId: Long, videoId: String) =
        playlistDao.removeYouTubeItem(playlistId, videoId)

    /** Entradas de una lista en orden mixto (canciones y YouTube por posición). */
    suspend fun entriesOf(playlistId: Long): List<PlaylistEntry> {
        val songs = playlistDao.songEntriesOnce(playlistId)
            .map { PlaylistEntry.Local(it.song, it.position) }
        val videos = playlistDao.youTubeItemsOnce(playlistId)
            .map { PlaylistEntry.YouTube(it, it.position) }
        return (songs + videos).sortedWith(
            compareBy({ it.position }, { if (it is PlaylistEntry.Local) 0 else 1 }),
        )
    }

    /** Añade entradas al final conservando el orden de inserción. */
    suspend fun appendEntries(playlistId: Long, entries: List<PlaylistAppend>) {
        entries.forEach { entry ->
            when (entry) {
                is PlaylistAppend.Song -> playlistDao.addSong(playlistId, entry.songId)
                is PlaylistAppend.YouTube ->
                    playlistDao.addYouTubeItem(entry.item.copy(playlistId = playlistId))
            }
        }
    }

    /**
     * Importa un M3U: resuelve cada ruta/URI contra la biblioteca y crea la lista.
     * Devuelve cuántas canciones se pudieron emparejar.
     */
    suspend fun importM3u(name: String, entries: List<String>): Int {
        val playlistId = create(name)
        val library = songDao.allOnce()
        val byPath = library.mapNotNull { song -> song.filePath?.let { it to song } }.toMap()
        val byUri = library.associateBy { it.contentUri }

        val resolved = entries.mapNotNull { raw ->
            val line = raw.trim()
            byPath[line] ?: byUri[line] ?: library.firstOrNull { song ->
                song.filePath?.endsWith(line.substringAfterLast('/')) == true
            }
        }.distinctBy { it.mediaId }

        playlistDao.replaceSongs(playlistId, resolved.map { it.mediaId })
        return resolved.size
    }
}
