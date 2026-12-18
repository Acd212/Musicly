package com.alvaro.musicly

import android.content.ComponentName
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.data.local.PlaylistEntry
import com.alvaro.musicly.data.local.PlaylistYouTubeItem
import com.alvaro.musicly.data.local.PlaylistSongEntry
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.data.youtube.YouTubeAudio
import com.alvaro.musicly.data.youtube.YouTubeVideo
import com.alvaro.musicly.databinding.ActivityPlaylistDetailBinding
import com.alvaro.musicly.playback.PlaybackService
import com.alvaro.musicly.ui.playlists.PlaylistDetailViewModel
import com.alvaro.musicly.ui.playlists.PlaylistEntryAdapter
import com.alvaro.musicly.util.M3u
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaylistDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "playlist_id"
        const val EXTRA_NAME = "playlist_name"
    }

    private lateinit var binding: ActivityPlaylistDetailBinding
    private val viewModel: PlaylistDetailViewModel by viewModels()
    private lateinit var entryAdapter: PlaylistEntryAdapter
    private var playlistId: Long = 0

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var songEntries: List<PlaylistSongEntry> = emptyList()
    private var youTubeItems: List<PlaylistYouTubeItem> = emptyList()

    private val youTubeRepository get() = (application as MusiclyApp).youTubeRepository

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
            uri ?: return@registerForActivityResult
            lifecycleScope.launch {
                val songs = withContext(Dispatchers.IO) { viewModel.exportSongs(playlistId) }
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { writer ->
                        writer.write(M3u.build(songs))
                    }
                }
                Snackbar.make(binding.root, R.string.export_done, Snackbar.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaylistDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        playlistId = intent.getLongExtra(EXTRA_ID, 0)
        if (playlistId == 0L) {
            finish()
            return
        }

        binding.toolbar.title = intent.getStringExtra(EXTRA_NAME).orEmpty()
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_playlist_detail)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_export) {
                exportLauncher.launch("${binding.toolbar.title}.m3u")
                true
            } else {
                false
            }
        }

        lateinit var touchHelper: ItemTouchHelper
        entryAdapter = PlaylistEntryAdapter(
            onClick = ::playEntry,
            onRemove = ::removeEntry,
            onStartDrag = { holder -> touchHelper.startDrag(holder) },
        )
        binding.playlistSongs.layoutManager = LinearLayoutManager(this)
        binding.playlistSongs.adapter = entryAdapter
        touchHelper = attachDragAndDrop()

        binding.playAllButton.setOnClickListener { playAll() }
        binding.fabAddSongs.setOnClickListener { showSongPicker() }
        connectController()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.playlist(playlistId).collect { playlist ->
                        playlist?.let { binding.toolbar.title = it.name }
                    }
                }
                launch {
                    viewModel.songEntries(playlistId).collect { entries ->
                        songEntries = entries
                        renderEntries()
                    }
                }
                launch {
                    viewModel.youTubeItems(playlistId).collect { items ->
                        youTubeItems = items
                        renderEntries()
                    }
                }
            }
        }
    }

    /** Mezcla canciones y YouTube en el orden compartido por posición. */
    private fun renderEntries() {
        val merged = (songEntries.map { PlaylistEntry.Local(it.song, it.position) } +
            youTubeItems.map { PlaylistEntry.YouTube(it, it.position) })
            .sortedWith(
                compareBy(
                    { it.position },
                    { if (it is PlaylistEntry.Local) 0 else 1 },
                ),
            )
        entryAdapter.submit(merged)
        binding.emptySongs.visibility = if (merged.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toMediaItem(song: Song): MediaItem =
        MediaItem.Builder()
            .setMediaId(song.mediaId.toString())
            .setUri(song.contentUri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .build(),
            )
            .build()

    private fun youTubeVideo(item: PlaylistYouTubeItem): YouTubeVideo = YouTubeVideo(
        videoId = item.videoId,
        url = "https://www.youtube.com/watch?v=${item.videoId}",
        title = item.title,
        uploader = item.uploader,
        durationSeconds = item.durationSeconds,
        thumbnailUrl = item.thumbnailUrl,
    )

    private fun youTubeMediaItem(item: PlaylistYouTubeItem, audio: YouTubeAudio): MediaItem =
        MediaItem.Builder()
            .setMediaId("yt:${item.videoId}")
            .setUri(audio.url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.title)
                    .setArtist(item.uploader)
                    .setDurationMs(item.durationSeconds * 1000)
                    .setArtworkUri(item.thumbnailUrl?.toUri())
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build(),
            )
            .build()

    private fun playEntry(entry: PlaylistEntry) {
        when (entry) {
            is PlaylistEntry.Local -> {
                val player = controller ?: return
                val songs = songEntries.map { it.song }
                val index = songs.indexOfFirst { it.mediaId == entry.song.mediaId }.coerceAtLeast(0)
                player.setMediaItems(songs.map(::toMediaItem), index, 0L)
                player.prepare()
                player.play()
            }
            is PlaylistEntry.YouTube -> playYouTube(entry.item)
        }
    }

    private fun playYouTube(item: PlaylistYouTubeItem) {
        lifecycleScope.launch {
            try {
                val audio = youTubeRepository.resolveAudio(youTubeVideo(item))
                val player = controller ?: return@launch
                player.setMediaItem(youTubeMediaItem(item, audio))
                player.prepare()
                player.play()
            } catch (e: Exception) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
        }
    }

    /** Prepara toda la lista en orden (resuelve cada vídeo de YouTube al vuelo). */
    private fun playAll() {
        val player = controller ?: return
        val entries = entryAdapter.entries()
        if (entries.isEmpty()) return
        lifecycleScope.launch {
            binding.playAllButton.isEnabled = false
            val items = mutableListOf<MediaItem>()
            var skipped = 0
            try {
                for (entry in entries) {
                    when (entry) {
                        is PlaylistEntry.Local -> items += toMediaItem(entry.song)
                        is PlaylistEntry.YouTube -> {
                            val audio = runCatching {
                                youTubeRepository.resolveAudio(youTubeVideo(entry.item))
                            }.getOrNull()
                            if (audio == null) skipped++ else items += youTubeMediaItem(entry.item, audio)
                        }
                    }
                }
            } finally {
                binding.playAllButton.isEnabled = true
            }
            if (items.isEmpty()) {
                Snackbar.make(binding.root, R.string.youtube_play_error_queue, Snackbar.LENGTH_LONG)
                    .show()
                return@launch
            }
            player.setMediaItems(items, 0, 0L)
            player.prepare()
            player.play()
            if (skipped > 0) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.play_all_skipped, skipped),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun removeEntry(entry: PlaylistEntry) {
        when (entry) {
            is PlaylistEntry.Local -> viewModel.removeSong(playlistId, entry.song.mediaId)
            is PlaylistEntry.YouTube -> viewModel.removeYouTube(playlistId, entry.item.videoId)
        }
    }

    private fun attachDragAndDrop(): ItemTouchHelper {
        var changed = false
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0,
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                // Se mueve en local mientras se arrastra; al soltar se guarda el orden.
                if (entryAdapter.move(from, to)) changed = true
                return true
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                if (changed) {
                    changed = false
                    viewModel.reorderEntries(playlistId, entryAdapter.entries())
                }
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        }
        val helper = ItemTouchHelper(callback)
        helper.attachToRecyclerView(binding.playlistSongs)
        return helper
    }

    private fun showSongPicker() {
        lifecycleScope.launch {
            val all = viewModel.allSongs()
            if (all.isEmpty()) {
                Snackbar.make(binding.root, R.string.no_songs, Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            val existing = entryAdapter.currentSongIds()
            val checked = BooleanArray(all.size) { all[it].mediaId in existing }
            val labels = all.map { "${it.title} · ${it.artist}" }.toTypedArray()

            MaterialAlertDialogBuilder(this@PlaylistDetailActivity)
                .setTitle(R.string.add_songs)
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton(R.string.add) { _, _ ->
                    val ids = all.filterIndexed { index, _ -> checked[index] }.map { it.mediaId }
                    viewModel.addSongs(playlistId, ids)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
