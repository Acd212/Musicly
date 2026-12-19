package com.alvaro.musicly

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.alvaro.musicly.ui.common.BaseActivity
import com.alvaro.musicly.ui.common.MiniPlayerController
import com.alvaro.musicly.ui.playlists.PlaylistActions
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.alvaro.musicly.databinding.ActivityPlaylistsBinding
import com.alvaro.musicly.databinding.DialogEditTextBinding
import com.alvaro.musicly.ui.playlists.PlaylistAdapter
import com.alvaro.musicly.ui.playlists.PlaylistsViewModel
import com.alvaro.musicly.util.M3u
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlaylistsActivity : BaseActivity() {

    private lateinit var binding: ActivityPlaylistsBinding
    private val viewModel: PlaylistsViewModel by viewModels()
    private lateinit var adapter: PlaylistAdapter
    private lateinit var miniPlayer: MiniPlayerController

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri ?: return@registerForActivityResult
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) {
                    val resolver = applicationContext.contentResolver
                    val displayName = M3u.displayName(applicationContext, uri)
                        ?.substringBeforeLast('.')
                        ?.ifBlank { null }
                        ?: getString(R.string.imported_playlist)
                    val entries = runCatching {
                        resolver.openInputStream(uri)?.use { M3u.readLimited(it) }
                    }
                    if (entries.isFailure) {
                        null
                    } else {
                        viewModel.importM3u(displayName, entries.getOrNull().orEmpty())
                    }
                }
                if (imported == null) {
                    Snackbar.make(
                        binding.root,
                        R.string.import_m3u_error,
                        Snackbar.LENGTH_LONG,
                    ).show()
                } else {
                    Snackbar.make(
                        binding.root,
                        getString(R.string.imported_songs, imported),
                        Snackbar.LENGTH_LONG,
                    ).show()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaylistsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        miniPlayer = MiniPlayerController(this, binding.miniPlayer)
        miniPlayer.connect()

        adapter = PlaylistAdapter(
            onClick = { summary ->
                startActivity(
                    Intent(this, PlaylistDetailActivity::class.java)
                        .putExtra(PlaylistDetailActivity.EXTRA_ID, summary.playlist.id)
                        .putExtra(PlaylistDetailActivity.EXTRA_NAME, summary.playlist.name),
                )
            },
            onMore = ::showPlaylistMenu,
        )
        binding.playlistList.adapter = adapter
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_playlists)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_import) {
                importLauncher.launch(
                    arrayOf("audio/x-mpegurl", "audio/mpegurl", "text/plain", "application/octet-stream"),
                )
                true
            } else {
                false
            }
        }
        binding.fabNewPlaylist.setOnClickListener { showEditDialog(null) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.playlists.collect { playlists ->
                    adapter.submitList(playlists)
                    binding.emptyPlaylists.visibility =
                        if (playlists.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun showPlaylistMenu(summary: com.alvaro.musicly.data.local.PlaylistSummary, anchor: View) {
        PopupMenu(this, anchor).apply {
            menuInflater.inflate(R.menu.menu_playlist_item, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_play_playlist -> {
                        playPlaylist(summary)
                        true
                    }
                    R.id.action_add_playlist_to_queue -> {
                        addPlaylistToQueue(summary)
                        true
                    }
                    R.id.action_rename -> {
                        showEditDialog(summary)
                        true
                    }
                    R.id.action_delete -> {
                        confirmDelete(summary)
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun playPlaylist(summary: com.alvaro.musicly.data.local.PlaylistSummary) {
        lifecycleScope.launch {
            val entries = viewModel.entriesOf(summary.playlist.id)
            val outcome = PlaylistActions.play(
                miniPlayer.controller,
                entries,
                (application as MusiclyApp).youTubeRepository,
            )
            showPlaylistOutcome(outcome, queued = false)
        }
    }

    private fun addPlaylistToQueue(summary: com.alvaro.musicly.data.local.PlaylistSummary) {
        lifecycleScope.launch {
            val entries = viewModel.entriesOf(summary.playlist.id)
            val outcome = PlaylistActions.addToQueue(
                miniPlayer.controller,
                entries,
                (application as MusiclyApp).youTubeRepository,
            )
            showPlaylistOutcome(outcome, queued = true)
        }
    }

    private fun showPlaylistOutcome(outcome: PlaylistActions.Outcome, queued: Boolean) {
        val message = when {
            outcome.nothing && outcome.skipped > 0 ->
                getString(R.string.play_all_skipped, outcome.skipped)
            outcome.nothing -> getString(R.string.empty_playlist_songs)
            queued -> getString(R.string.playlist_added_to_queue)
            else -> getString(R.string.playlist_playing)
        }
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    private fun showEditDialog(existing: com.alvaro.musicly.data.local.PlaylistSummary?) {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        dialogBinding.editText.setText(existing?.playlist?.name.orEmpty())
        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) R.string.new_playlist else R.string.rename_playlist)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = dialogBinding.editText.text?.toString().orEmpty()
                if (existing == null) viewModel.create(name) else viewModel.rename(existing.playlist.id, name)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(summary: com.alvaro.musicly.data.local.PlaylistSummary) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_playlist)
            .setMessage(getString(R.string.delete_playlist_message, summary.playlist.name))
            .setPositiveButton(R.string.delete) { _, _ -> viewModel.delete(summary.playlist.id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroy() {
        miniPlayer.release()
        super.onDestroy()
    }
}
