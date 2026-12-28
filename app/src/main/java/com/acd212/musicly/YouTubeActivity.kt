package com.acd212.musicly

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.acd212.musicly.data.metadata.AlbumArtLoader
import com.acd212.musicly.data.youtube.YouTubeRepository
import com.acd212.musicly.data.youtube.YouTubeVideo
import com.acd212.musicly.data.ytmusic.YtMusicCard
import com.acd212.musicly.data.ytmusic.YtMusicDownloaded
import com.acd212.musicly.data.ytmusic.YtMusicSearchFilter
import com.acd212.musicly.data.ytmusic.YtMusicSong
import com.acd212.musicly.databinding.ActivityYoutubeBinding
import com.acd212.musicly.playback.PlaybackService
import com.acd212.musicly.ui.common.BaseActivity
import com.acd212.musicly.ui.common.MiniPlayerCoverLoader
import com.acd212.musicly.ui.common.Navigator
import com.acd212.musicly.ui.downloads.DownloadRequestDialog
import com.acd212.musicly.ui.youtube.YtMusicContent
import com.acd212.musicly.ui.youtube.YtMusicListAdapter
import com.acd212.musicly.ui.youtube.YtMusicRow
import com.acd212.musicly.ui.youtube.SearchHistoryPopup
import com.acd212.musicly.ui.youtube.YtMusicTab
import com.acd212.musicly.ui.youtube.YouTubePlayback
import com.acd212.musicly.ui.youtube.YouTubeUiState
import com.acd212.musicly.ui.youtube.YouTubeViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * YouTube Music (modo invitado): Inicio, Explorar, Biblioteca de descargadas
 * y Buscar. La reproducción y las descargas usan la infraestructura existente.
 */
class YouTubeActivity : BaseActivity() {

    private lateinit var binding: ActivityYoutubeBinding
    private val viewModel: YouTubeViewModel by viewModels()
    private lateinit var adapter: YtMusicListAdapter
    private var searchHistoryPopup: SearchHistoryPopup? = null
    // Evita que el teclado/el foco reasignado al limpiar el foco tras buscar
    // vuelva a abrir el desplegable de búsquedas recientes.
    private var suppressSearchHistoryPopup = false
    private var lastVisibleHeight = 0

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var resolveJob: Job? = null
    private var destroyed = false

    private val settings by lazy { (application as MusiclyApp).settings }
    private val downloadRepository by lazy { (application as MusiclyApp).downloadRepository }
    private val youTubeRepository: YouTubeRepository by lazy { (application as MusiclyApp).youTubeRepository }
    private var pendingDownloadVideo: YouTubeVideo? = null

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

    private val albumArtLoader by lazy { AlbumArtLoader(this) }
    private val miniCoverLoader by lazy {
        MiniPlayerCoverLoader(
            lifecycleScope,
            albumArtLoader,
            binding.miniPlayer.miniCover,
            binding.miniPlayer.miniCoverFallback,
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = updateMiniPlayer()
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updateMiniPlayer()
        override fun onPlaybackStateChanged(playbackState: Int) = updateMiniPlayer()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = updateMiniPlayer()
        override fun onRepeatModeChanged(repeatMode: Int) = updateMiniPlayer()

        override fun onPlayerError(error: PlaybackException) {
            // Durante la resolución ya se gestiona el error con reintento/aviso.
            if (resolveJob?.isActive == true) return
            val message = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                -> getString(R.string.youtube_error_network)

                else -> getString(R.string.youtube_error_playback)
            }
            Toast.makeText(this@YouTubeActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // El IME solo empuja el contenedor de resultados (weight=1); la barra
        // inferior y el mini reproductor quedan tapados por el teclado.
        val resultContainer = binding.resultContainer
        val resultPaddingBottom = resultContainer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(resultContainer) { view, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.updatePadding(bottom = if (imeBottom > 0) imeBottom else resultPaddingBottom)
            insets
        }
        ViewCompat.requestApplyInsets(resultContainer)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.inflateMenu(R.menu.menu_ytmusic_actions)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_queue -> {
                    Navigator.openQueue(this)
                    true
                }
                R.id.action_add_all_to_queue -> {
                    addAllLibraryToQueue()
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
                R.id.action_effects -> {
                    startActivity(Intent(this, EffectsActivity::class.java))
                    true
                }
                R.id.action_timer -> {
                    showSleepTimerDialog()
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
            onDownloadedClick = ::playDownloaded,
            onPlayAll = {},
            scope = lifecycleScope,
            albumArtLoader = albumArtLoader,
            onDownloadedQueue = ::enqueueDownloaded,
        )
        binding.resultList.adapter = adapter

        // Historial de búsqueda: anclado al contenedor del buscador. Al tocar
        // una sugerencia se rellena el campo y se busca esa consulta.
        searchHistoryPopup = SearchHistoryPopup(
            anchor = binding.searchContainer,
            onSelect = { query ->
                searchHistoryPopup?.dismiss()
                binding.searchInput.setText(query)
                binding.searchInput.setSelection(query.length)
                search()
            },
            onRemove = { query ->
                viewModel.removeRecentSearch(query)
                refreshSearchHistoryPopup()
            },
            onClear = {
                viewModel.clearSearchHistory()
                searchHistoryPopup?.dismiss()
            },
        )
        binding.searchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && !suppressSearchHistoryPopup) {
                showSearchHistoryPopup()
            } else if (!hasFocus) {
                searchHistoryPopup?.dismiss()
            }
        }
        binding.searchInput.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                suppressSearchHistoryPopup = false
                showSearchHistoryPopup()
            }
            false
        }
        // Si el teclado se oculta (p. ej. con Atrás), se cierra el desplegable
        // para que no quede flotando sobre la lista de resultados.
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val visibleHeight = binding.root.height - binding.root.paddingBottom
            if (lastVisibleHeight > 0 && visibleHeight > lastVisibleHeight + dp(80) &&
                searchHistoryPopup?.isShowing == true
            ) {
                suppressSearchHistoryPopup = true
                searchHistoryPopup?.dismiss()
            }
            lastVisibleHeight = visibleHeight
        }
        binding.resultList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val state = viewModel.state.value
                if (state.tab != YtMusicTab.HOME || state.searchQuery.isBlank()) return
                val total = layoutManager.itemCount
                if (total == 0) return
                val lastVisible = layoutManager.findLastVisibleItemPosition()
                if (lastVisible >= total - LOAD_MORE_THRESHOLD) {
                    viewModel.loadMore()
                }
            }
        })

        binding.searchButton.setOnClickListener { search() }
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search()
                true
            } else {
                false
            }
        }
        binding.searchInput.doAfterTextChanged { text ->
            if (text.isNullOrBlank() && viewModel.state.value.searchQuery.isNotEmpty()) {
                viewModel.cancelSearch()
            }
            if (binding.searchInput.hasFocus()) {
                refreshSearchHistoryPopup()
            }
        }
        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val filter = when (checkedIds.firstOrNull()) {
                R.id.chipAlbums -> YtMusicSearchFilter.ALBUMS
                R.id.chipPlaylists -> YtMusicSearchFilter.PLAYLISTS
                R.id.chipArtists -> YtMusicSearchFilter.ARTISTS
                R.id.chipSongs -> YtMusicSearchFilter.SONGS
                else -> return@setOnCheckedStateChangeListener
            }
            viewModel.setFilter(filter)
        }
        binding.retryButton.setOnClickListener { viewModel.retry() }

        binding.bottomNav.setOnItemSelectedListener { item ->
            if (item.itemId == R.id.nav_settings) {
                startActivity(Intent(this, SettingsActivity::class.java))
                return@setOnItemSelectedListener false
            }
            val tab = when (item.itemId) {
                R.id.nav_explore -> YtMusicTab.EXPLORE
                R.id.nav_library -> YtMusicTab.LIBRARY
                else -> YtMusicTab.HOME
            }
            viewModel.selectTab(tab)
            if (tab != YtMusicTab.HOME) searchHistoryPopup?.dismiss()
            true
        }

        binding.miniPlayer.miniPlayPause.setOnClickListener {
            val player = controller ?: return@setOnClickListener
            when {
                player.isPlaying -> player.pause()
                player.playbackState == Player.STATE_IDLE -> {
                    player.prepare()
                    player.play()
                }
                else -> player.play()
            }
        }
        binding.miniPlayer.miniPrevious.setOnClickListener {
            controller?.let { player ->
                if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem()
                else player.seekTo(0)
            }
        }
        binding.miniPlayer.miniNext.setOnClickListener {
            controller?.let { player ->
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            }
        }
        binding.miniPlayer.miniClose.setOnClickListener {
            val player = controller ?: return@setOnClickListener
            player.pause()
            player.clearMediaItems()
            binding.miniPlayer.root.visibility = View.GONE
            miniCoverLoader.clear()
        }
        binding.miniPlayer.root.setOnClickListener {
            Navigator.openPlayer(this)
        }

        // El buscador no debe entrar enfocado: sin cursor parpadeando ni
        // teclado visible al abrir el modo YouTube o al volver a Inicio.
        binding.searchInput.clearFocus()

        observeState()
        connectController()
    }

    override fun onDestroy() {
        destroyed = true
        searchHistoryPopup?.dismiss()
        searchHistoryPopup = null
        resolveJob?.cancel()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            if (destroyed) {
                runCatching { MediaController.releaseFuture(future) }
                return@addListener
            }
            controller = future.get()?.also { it.addListener(playerListener) }
            updateMiniPlayer()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun updateMiniPlayer() {
        val player = controller
        val item = player?.currentMediaItem
        if (player == null || item == null) {
            binding.miniPlayer.root.visibility = View.GONE
            miniCoverLoader.clear()
            return
        }
        binding.miniPlayer.root.visibility = View.VISIBLE
        binding.miniPlayer.miniTitle.text = item.mediaMetadata.title
        binding.miniPlayer.miniArtist.text = item.mediaMetadata.artist
        miniCoverLoader.load(item)

        val playing = player.isPlaying
        binding.miniPlayer.miniPlayPause.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play,
        )
        binding.miniPlayer.miniPlayPause.contentDescription =
            getString(if (playing) R.string.pause else R.string.play)
    }

    private fun search() {
        val query = binding.searchInput.text?.toString().orEmpty().trim()
        if (query.isEmpty()) {
            suppressSearchHistoryPopup = false
            binding.searchInput.requestFocus()
            if (binding.searchInput.hasFocus()) showSearchHistoryPopup()
            return
        }
        suppressSearchHistoryPopup = true
        searchHistoryPopup?.dismiss()
        hideKeyboard()
        viewModel.search(query)
    }

    private fun hideKeyboard() {
        suppressSearchHistoryPopup = true
        searchHistoryPopup?.dismiss()
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

    /** Sugerencias actuales del historial para el texto del campo (vacío → todas). */
    private fun searchHistorySuggestions(): List<String> =
        viewModel.searchSuggestions(binding.searchInput.text?.toString().orEmpty())

    /** Muestra el popup de historial si estamos en Inicio y hay sugerencias. */
    private fun showSearchHistoryPopup() {
        val popup = searchHistoryPopup ?: return
        if (suppressSearchHistoryPopup) return
        if (viewModel.state.value.tab != YtMusicTab.HOME) return
        popup.show(searchHistorySuggestions())
    }

    /**
     * Refresca el popup de historial con el texto actual: si hay sugerencias
     * lo muestra o actualiza, y si no quedan lo cierra.
     */
    private fun refreshSearchHistoryPopup() {
        val popup = searchHistoryPopup ?: return
        if (suppressSearchHistoryPopup) return
        if (viewModel.state.value.tab != YtMusicTab.HOME) return
        popup.update(searchHistorySuggestions())
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val popup = searchHistoryPopup
            if (popup?.isShowing == true) {
                val location = IntArray(2)
                binding.searchContainer.getLocationOnScreen(location)
                val x = ev.rawX
                val y = ev.rawY
                val inside = x >= location[0] &&
                    x < location[0] + binding.searchContainer.width &&
                    y >= location[1] &&
                    y < location[1] + binding.searchContainer.height
                if (!inside) popup.dismiss()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun showSleepTimerDialog() {
        val service = PlaybackService.instance
        if (service == null) {
            Toast.makeText(this, R.string.timer_needs_playback, Toast.LENGTH_SHORT).show()
            return
        }
        val minutes = intArrayOf(5, 10, 15, 30, 60)
        val active = service.sleepTimerRemainingMs() > 0
        val options = buildList {
            if (active) add(getString(R.string.timer_disable))
            minutes.forEach { add(getString(R.string.timer_minutes, it)) }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer)
            .setItems(options.toTypedArray()) { _, which ->
                if (active && which == 0) {
                    service.cancelSleepTimer()
                    Toast.makeText(this, R.string.timer_cancelled, Toast.LENGTH_SHORT).show()
                } else {
                    val index = if (active) which - 1 else which
                    val selected = minutes[index.coerceIn(0, minutes.lastIndex)]
                    service.setSleepTimer(selected)
                    Toast.makeText(
                        this,
                        getString(R.string.timer_set, selected),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect(::render)
            }
        }
    }

    private fun render(state: YouTubeUiState) {
        val menuId = when (state.tab) {
            YtMusicTab.HOME -> R.id.nav_home
            YtMusicTab.EXPLORE -> R.id.nav_explore
            YtMusicTab.LIBRARY -> R.id.nav_library
        }
        if (binding.bottomNav.selectedItemId != menuId) {
            binding.bottomNav.selectedItemId = menuId
        }
        binding.searchContainer.visibility =
            if (state.tab == YtMusicTab.HOME) View.VISIBLE else View.GONE
        binding.loadingMoreContainer.visibility =
            if (state.loadingMore) View.VISIBLE else View.GONE
        if (state.tab != YtMusicTab.HOME) {
            // Al salir de Inicio, el buscador pierde el foco, se oculta el
            // teclado y se cierra el desplegable de sugerencias.
            hideKeyboard()
        }

        val chipId = when (state.searchFilter) {
            YtMusicSearchFilter.SONGS -> R.id.chipSongs
            YtMusicSearchFilter.ALBUMS -> R.id.chipAlbums
            YtMusicSearchFilter.PLAYLISTS -> R.id.chipPlaylists
            YtMusicSearchFilter.ARTISTS -> R.id.chipArtists
        }
        if (binding.filterChips.checkedChipId != chipId) {
            binding.filterChips.check(chipId)
        }

        val searching = state.searchQuery.isNotBlank()
        val content = when (state.tab) {
            YtMusicTab.HOME -> if (searching) state.search else state.home
            YtMusicTab.EXPLORE -> state.explore
            YtMusicTab.LIBRARY -> state.library
        }
        val hasLibrarySongs = state.tab == YtMusicTab.LIBRARY &&
            (state.library as? YtMusicContent.Ready)?.rows?.any { it is YtMusicRow.Downloaded } == true
        binding.toolbar.menu.findItem(R.id.action_add_all_to_queue)?.isVisible = hasLibrarySongs
        val inLibrary = state.tab == YtMusicTab.LIBRARY
        binding.toolbar.menu.findItem(R.id.action_timer)?.isVisible = inLibrary
        binding.toolbar.menu.findItem(R.id.action_effects)?.isVisible = inLibrary
        renderContent(state, content)
    }

    private fun renderContent(state: YouTubeUiState, content: YtMusicContent) {
        when (content) {
            is YtMusicContent.Idle -> {
                binding.progress.visibility = View.GONE
                binding.resultList.visibility = View.GONE
                adapter.submit(emptyList())
                showStatus(
                    title = getString(R.string.ytmusic_search_idle_title),
                    body = getString(R.string.ytmusic_search_idle_body),
                    showRetry = false,
                )
            }
            is YtMusicContent.Loading -> {
                binding.progress.visibility = View.VISIBLE
                binding.resultList.visibility = View.GONE
                binding.statusState.visibility = View.GONE
                adapter.submit(emptyList())
            }
            is YtMusicContent.Ready -> {
                binding.progress.visibility = View.GONE
                if (content.rows.isEmpty()) {
                    binding.resultList.visibility = View.GONE
                    adapter.submit(emptyList())
                    when (state.tab) {
                        YtMusicTab.LIBRARY -> showStatus(
                            title = getString(R.string.ytmusic_library_empty_title),
                            body = getString(R.string.ytmusic_library_empty_body),
                            showRetry = false,
                        )
                        YtMusicTab.HOME -> if (state.searchQuery.isNotBlank()) {
                            showStatus(
                                title = getString(R.string.youtube_no_results_title),
                                body = getString(R.string.ytmusic_search_no_results, state.searchQuery),
                                showRetry = false,
                            )
                        } else {
                            showStatus(
                                title = getString(R.string.ytmusic_empty_title),
                                body = getString(R.string.ytmusic_empty_body),
                                showRetry = true,
                            )
                        }
                        else -> showStatus(
                            title = getString(R.string.ytmusic_empty_title),
                            body = getString(R.string.ytmusic_empty_body),
                            showRetry = true,
                        )
                    }
                } else {
                    binding.statusState.visibility = View.GONE
                    binding.resultList.visibility = View.VISIBLE
                    adapter.submit(content.rows)
                }
            }
            is YtMusicContent.Error -> {
                binding.progress.visibility = View.GONE
                binding.resultList.visibility = View.GONE
                adapter.submit(emptyList())
                showStatus(
                    title = getString(R.string.ytmusic_error_title),
                    body = content.message,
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
        startActivity(
            YtMusicDetailActivity.intent(this, card.browseId, card.params, card.title),
        )
    }

    private fun resolveAndPlay(song: YtMusicSong) {
        val video = song.toYouTubeVideo()
        resolveJob?.cancel()
        adapter.setResolving(video.videoId)
        var currentJob: Job? = null
        currentJob = lifecycleScope.launch {
            try {
                val player = controller
                if (player == null) {
                    clearResolving(currentJob)
                    return@launch
                }
                val started = YouTubePlayback.play(player, youTubeRepository, video)
                clearResolving(currentJob)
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
                clearResolving(currentJob)
                Snackbar.make(
                    binding.root,
                    getString(R.string.youtube_play_error, e.message ?: e.javaClass.simpleName),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
        }
        resolveJob = currentJob
    }

    /** Añade una canción de YouTube Music a la cola sin cortar la reproducción actual. */
    private fun resolveAndEnqueue(song: YtMusicSong) {
        val video = song.toYouTubeVideo()
        resolveJob?.cancel()
        adapter.setResolving(video.videoId)
        var currentJob: Job? = null
        currentJob = lifecycleScope.launch {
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
                clearResolving(currentJob)
            }
        }
        resolveJob = currentJob
    }

    /**
     * Limpia el spinner de resolución solo si el job que termina es el vigente:
     * cancelar un job viejo no debe apagar el spinner de uno nuevo.
     */
    private fun clearResolving(job: Job?) {
        if (resolveJob === job || resolveJob?.isActive != true) {
            adapter.setResolving(null)
        }
    }

    private fun playDownloaded(item: YtMusicDownloaded) {
        val player = controller ?: return
        if (!YouTubePlayback.savedExists(this, item.filePath)) {
            Snackbar.make(binding.root, R.string.ytmusic_library_missing_file, Snackbar.LENGTH_LONG).show()
            return
        }
        // Una resolución de streaming pendiente no debe sobrescribir la reproducción local.
        resolveJob?.cancel()
        adapter.setResolving(null)
        player.setMediaItem(YouTubePlayback.localMediaItem(item))
        player.prepare()
        player.play()
    }

    /** Añade una canción descargada a la cola sin cortar la reproducción actual. */
    private fun enqueueDownloaded(item: YtMusicDownloaded) {
        val player = controller
        if (player == null) {
            Snackbar.make(
                binding.root,
                R.string.youtube_error_playback,
                Snackbar.LENGTH_LONG,
            ).show()
            return
        }
        if (player.shuffleModeEnabled) {
            player.shuffleModeEnabled = false
            Snackbar.make(
                binding.root,
                R.string.shuffle_off_for_queue,
                Snackbar.LENGTH_SHORT,
            ).show()
        }
        val started = YouTubePlayback.enqueueLocal(player, item)
        if (!started) {
            Snackbar.make(
                binding.root,
                R.string.song_added_to_queue,
                Snackbar.LENGTH_SHORT,
            ).show()
        }
    }

    /** Añade todas las canciones de la Biblioteca a la cola en el orden mostrado. */
    private fun addAllLibraryToQueue() {
        val player = controller
        if (player == null) {
            Snackbar.make(binding.root, R.string.youtube_error_playback, Snackbar.LENGTH_LONG).show()
            return
        }
        val items = (viewModel.state.value.library as? YtMusicContent.Ready)?.rows.orEmpty()
            .filterIsInstance<YtMusicRow.Downloaded>()
            .map { it.item }
        if (items.isEmpty()) return
        if (player.shuffleModeEnabled) {
            player.shuffleModeEnabled = false
            Snackbar.make(
                binding.root,
                R.string.shuffle_off_for_queue,
                Snackbar.LENGTH_SHORT,
            ).show()
        }
        YouTubePlayback.enqueueAllLocal(player, items)
        Snackbar.make(
            binding.root,
            getString(R.string.group_added_to_queue, items.size),
            Snackbar.LENGTH_SHORT,
        ).show()
    }

    private fun onDownloadClick(video: YouTubeVideo) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(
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

    companion object {
        private const val LOAD_MORE_THRESHOLD = 5

        fun intent(context: android.content.Context): Intent =
            Intent(context, YouTubeActivity::class.java)
    }
}
