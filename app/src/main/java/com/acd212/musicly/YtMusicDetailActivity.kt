package com.acd212.musicly

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.media3.session.MediaController
import com.acd212.musicly.data.youtube.YouTubeRepository
import com.acd212.musicly.data.youtube.YouTubeVideo
import com.acd212.musicly.data.ytmusic.YtMusicCard
import com.acd212.musicly.data.ytmusic.YtMusicSong
import com.acd212.musicly.databinding.ActivityYtmusicDetailBinding
import com.acd212.musicly.playback.QueueMarkers
import com.acd212.musicly.ui.common.BaseActivity
import com.acd212.musicly.ui.common.MiniPlayerController
import com.acd212.musicly.ui.common.Navigator
import com.acd212.musicly.ui.downloads.DownloadRequestDialog
import com.acd212.musicly.ui.youtube.YtMusicListAdapter
import com.acd212.musicly.ui.youtube.YtMusicRow
import com.acd212.musicly.ui.youtube.YouTubePlayback
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException

/** Ficha de álbum, lista o artista de YouTube Music con sus pistas. */
class YtMusicDetailActivity : BaseActivity() {

    private lateinit var binding: ActivityYtmusicDetailBinding
    private lateinit var adapter: YtMusicListAdapter
    private lateinit var miniPlayer: MiniPlayerController

    private val settings by lazy { (application as MusiclyApp).settings }
    private val downloadRepository by lazy { (application as MusiclyApp).downloadRepository }
    private val youTubeRepository: YouTubeRepository by lazy { (application as MusiclyApp).youTubeRepository }
    private val repository by lazy { (application as MusiclyApp).ytMusicRepository }

    private var controller: MediaController? = null
    private var browseId: String = ""
    private var params: String? = null
    private var fallbackTitle: String = ""
    private var songs: List<YtMusicSong> = emptyList()
    private var pendingDownloadVideo: YouTubeVideo? = null

    private var loadJob: Job? = null
    private var resolveJob: Job? = null
    private var playAllJob: Job? = null

    private val writePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val video = pendingDownloadVideo
        pendingDownloadVideo = null
        if (video == null) return@registerForActivityResult
        if (granted) {
            showDownloadDialog(video)
        } else {
            Snackbar.make(
                binding.root,
                R.string.download_needs_write_permission,
                Snackbar.LENGTH_LONG,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYtmusicDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        browseId = intent.getStringExtra(EXTRA_BROWSE_ID).orEmpty()
        if (browseId.isBlank()) {
            finish()
            return
        }
        params = intent.getStringExtra(EXTRA_PARAMS)
        fallbackTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        binding.toolbar.title = fallbackTitle.ifBlank { getString(R.string.youtube_title) }
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_ytmusic_actions)
        binding.toolbar.menu.findItem(R.id.action_add_all_to_queue)?.isVisible = false
        binding.toolbar.menu.findItem(R.id.action_timer)?.isVisible = false
        binding.toolbar.menu.findItem(R.id.action_effects)?.isVisible = false
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_queue -> {
                    Navigator.openQueue(this)
                    true
                }
                R.id.action_downloads -> {
                    startActivity(Intent(this, DownloadsActivity::class.java))
                    true
                }
                R.id.action_history -> {
                    startActivity(Intent(this, YouTubeHistoryActivity::class.java))
                    true
                }
                else -> false
            }
        }

        adapter = YtMusicListAdapter(
            onSongClick = ::resolveAndPlay,
            onSongQueue = ::resolveAndEnqueue,
            onSongDownload = { onDownloadClick(it.toYouTubeVideo()) },
            onCardClick = ::openDetail,
            onDownloadedClick = {},
            onPlayAll = ::playAll,
        )
        binding.resultList.adapter = adapter
        binding.retryButton.setOnClickListener { load() }

        miniPlayer = MiniPlayerController(this, binding.miniPlayer) { connected ->
            controller = connected
        }
        miniPlayer.connect()

        load()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        resolveJob?.cancel()
        playAllJob?.cancel()
        if (::miniPlayer.isInitialized) miniPlayer.release()
        controller = null
        super.onDestroy()
    }

    private fun load() {
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            binding.progress.visibility = View.VISIBLE
            binding.statusState.visibility = View.GONE
            adapter.submit(emptyList())
            try {
                val detail = repository.detail(browseId, params)
                songs = detail.songs.map { song ->
                    song.copy(
                        artists = song.artists.ifBlank { detail.artist.orEmpty() },
                        thumbnailUrl = song.thumbnailUrl ?: detail.thumbnailUrl,
                    )
                }
                val title = detail.title.ifBlank { fallbackTitle }
                if (title.isNotBlank()) binding.toolbar.title = title

                val rows = mutableListOf<YtMusicRow>()
                rows += YtMusicRow.DetailHeader(
                    title = title,
                    subtitle = detail.subtitle,
                    thumbnailUrl = detail.thumbnailUrl ?: songs.firstOrNull()?.thumbnailUrl,
                    playable = songs.isNotEmpty(),
                )
                songs.forEach { rows += YtMusicRow.Song(it) }
                detail.sections.forEachIndexed { index, section ->
                    rows += YtMusicRow.Header("s:$index:${section.title}", section.title)
                    if (section.cards.isNotEmpty()) {
                        rows += YtMusicRow.Carousel("sc:$index", section.cards)
                    }
                    section.songs.forEach { rows += YtMusicRow.Song(it) }
                }

                binding.progress.visibility = View.GONE
                if (detail.songs.isEmpty() && detail.sections.isEmpty()) {
                    binding.resultList.visibility = View.GONE
                    showStatus(
                        getString(R.string.ytmusic_detail_empty_title),
                        getString(R.string.ytmusic_detail_empty_body),
                        showRetry = true,
                    )
                } else {
                    binding.statusState.visibility = View.GONE
                    binding.resultList.visibility = View.VISIBLE
                    adapter.submit(rows)
                    binding.resultList.scrollToPosition(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                binding.progress.visibility = View.GONE
                binding.resultList.visibility = View.GONE
                showStatus(
                    getString(R.string.ytmusic_error_title),
                    errorMessage(e),
                    showRetry = true,
                )
            }
        }
    }

    private fun showStatus(title: String, body: String, showRetry: Boolean) {
        binding.statusState.visibility = View.VISIBLE
        binding.statusTitle.text = title
        binding.statusBody.text = body
        binding.retryButton.visibility = if (showRetry) View.VISIBLE else View.GONE
    }

    private fun openDetail(card: YtMusicCard) {
        startActivity(intent(this, card.browseId, card.params, card.title))
    }

    private fun resolveAndPlay(song: YtMusicSong) {
        val video = song.toYouTubeVideo()
        resolveJob?.cancel()
        playAllJob?.cancel()
        adapter.setResolving(video.videoId)
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val player = controller
                if (player == null) return@launch
                val started = YouTubePlayback.play(player, youTubeRepository, video)
                if (!started) {
                    Snackbar.make(
                        binding.root,
                        R.string.youtube_error_playback,
                        Snackbar.LENGTH_LONG,
                    ).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            } finally {
                if (resolveJob === coroutineContext[Job]) adapter.setResolving(null)
            }
        }
        resolveJob = job
        job.start()
    }

    private fun resolveAndEnqueue(song: YtMusicSong) {
        val video = song.toYouTubeVideo()
        resolveJob?.cancel()
        playAllJob?.cancel()
        adapter.setResolving(video.videoId)
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val player = controller
                if (player == null) {
                    Snackbar.make(binding.root, R.string.youtube_error_playback, Snackbar.LENGTH_LONG).show()
                    return@launch
                }
                if (player.shuffleModeEnabled) {
                    player.shuffleModeEnabled = false
                    Snackbar.make(
                        binding.root,
                        R.string.shuffle_off_for_queue,
                        Snackbar.LENGTH_SHORT,
                    ).show()
                }
                val started = YouTubePlayback.enqueue(player, youTubeRepository, video)
                if (!started) {
                    Snackbar.make(
                        binding.root,
                        R.string.youtube_added_to_queue,
                        Snackbar.LENGTH_SHORT,
                    ).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            } finally {
                if (resolveJob === coroutineContext[Job]) adapter.setResolving(null)
            }
        }
        resolveJob = job
        job.start()
    }

    /** Resuelve todas las pistas de la ficha en orden y las reproduce como lista. */
    private fun playAll() {
        if (songs.isEmpty()) return
        val player = controller ?: return
        if (playAllJob?.isActive == true) return
        resolveJob?.cancel()
        adapter.setResolving(null)
        playAllJob = lifecycleScope.launch {
            binding.progress.visibility = View.VISIBLE
            Snackbar.make(binding.root, R.string.ytmusic_preparing_all, Snackbar.LENGTH_SHORT).show()
            try {
                val result = YouTubePlayback.buildQueue(
                    songs.map { it.toYouTubeVideo() },
                    youTubeRepository,
                )
                if (!isActive) {
                    binding.progress.visibility = View.GONE
                    return@launch
                }
                binding.progress.visibility = View.GONE
                if (result.items.isEmpty()) {
                    Snackbar.make(
                        binding.root,
                        R.string.youtube_play_error_queue,
                        Snackbar.LENGTH_LONG,
                    ).show()
                    return@launch
                }
                if (controller === player) {
                    player.setMediaItems(result.items.map(QueueMarkers::markExplicit), 0, 0L)
                    player.prepare()
                    player.play()
                }
                if (result.skipped > 0) {
                    Snackbar.make(
                        binding.root,
                        getString(R.string.play_all_skipped, result.skipped),
                        Snackbar.LENGTH_LONG,
                    ).show()
                }
            } catch (e: CancellationException) {
                binding.progress.visibility = View.GONE
                throw e
            } catch (e: Exception) {
                binding.progress.visibility = View.GONE
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun onDownloadClick(video: YouTubeVideo) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadVideo = video
            writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        showDownloadDialog(video)
    }

    private fun showDownloadDialog(video: YouTubeVideo) {
        DownloadRequestDialog.show(this, video.title, settings) { format, bitrate ->
            lifecycleScope.launch {
                try {
                    downloadRepository.enqueue(video, format, bitrate)
                    Snackbar.make(
                        binding.root,
                        R.string.download_enqueued,
                        Snackbar.LENGTH_SHORT,
                    ).show()
                } catch (e: Exception) {
                    Snackbar.make(
                        binding.root,
                        getString(
                            R.string.download_prepare_error,
                            e.message ?: e.javaClass.simpleName,
                        ),
                        Snackbar.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun errorMessage(e: Exception): String {
        return when (e) {
            is ReCaptchaException -> getString(R.string.youtube_error_captcha)
            is ContentNotAvailableException -> getString(R.string.youtube_error_unavailable)
            is ExtractionException -> getString(
                R.string.youtube_error_extraction,
                e.message ?: e.javaClass.simpleName,
            )
            is IOException -> getString(R.string.ytmusic_error_network)
            else -> getString(
                R.string.ytmusic_error_load,
                e.message ?: e.javaClass.simpleName,
            )
        }
    }

    companion object {
        private const val EXTRA_BROWSE_ID = "ytmusic.browse_id"
        private const val EXTRA_PARAMS = "ytmusic.params"
        private const val EXTRA_TITLE = "ytmusic.title"

        fun intent(
            context: Context,
            browseId: String,
            params: String?,
            title: String,
        ): Intent = Intent(context, YtMusicDetailActivity::class.java)
            .putExtra(EXTRA_BROWSE_ID, browseId)
            .putExtra(EXTRA_PARAMS, params)
            .putExtra(EXTRA_TITLE, title)
    }
}
