package com.acd212.musicly

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.app.RecoverableSecurityException
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.acd212.musicly.ui.common.BaseActivity
import com.acd212.musicly.ui.common.Navigator
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.acd212.musicly.data.cloud.CloudDownloadService
import com.acd212.musicly.data.cloud.RemoteStatus
import com.acd212.musicly.data.cloud.UnavailableReason
import com.acd212.musicly.data.local.AllFilesAccess
import com.acd212.musicly.data.local.AppSettings
import com.acd212.musicly.data.local.PlaylistSummary
import com.acd212.musicly.data.local.Song
import com.acd212.musicly.data.local.StorageAccess
import com.acd212.musicly.data.metadata.AlbumArtLoader
import com.acd212.musicly.databinding.ActivityMainBinding
import com.acd212.musicly.databinding.DialogEditTextBinding
import com.acd212.musicly.playback.PlaybackService
import com.acd212.musicly.playback.QueueMarkers
import com.acd212.musicly.playback.SongMediaItems
import com.acd212.musicly.ui.common.MiniPlayerCoverLoader
import com.acd212.musicly.ui.library.CloudLocation
import com.acd212.musicly.ui.playlists.PlaylistActions
import com.acd212.musicly.ui.library.GroupAdapter
import com.acd212.musicly.ui.library.GroupEntry
import com.acd212.musicly.ui.library.GroupSelection
import com.acd212.musicly.ui.library.LibraryFilter
import com.acd212.musicly.ui.library.LibraryTab
import com.acd212.musicly.ui.library.LibraryViewModel
import com.acd212.musicly.ui.library.SongAdapter
import com.acd212.musicly.ui.library.SongCardAdapter
import com.acd212.musicly.ui.library.SongListItem
import com.acd212.musicly.ui.playlists.PlaylistAdapter
import com.acd212.musicly.ui.playlists.PlaylistsViewModel
import com.acd212.musicly.ui.queue.QueueEditor
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : BaseActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: LibraryViewModel by viewModels()
    private val albumArtLoader by lazy { AlbumArtLoader(this) }
    private val storageAccess by lazy { StorageAccess(this) }
    private lateinit var adapter: SongAdapter
    private lateinit var cardAdapter: SongCardAdapter
    private lateinit var groupAdapter: GroupAdapter
    private lateinit var cloudSubfolderAdapter: GroupAdapter
    private lateinit var cloudConcatAdapter: ConcatAdapter
    private lateinit var playlistAdapter: PlaylistAdapter
    private val playlistsViewModel: PlaylistsViewModel by viewModels()
    private var currentGroups: List<GroupEntry> = emptyList()
    private var cloudSubfolders: List<GroupEntry> = emptyList()
    private var librarySongsList: List<SongListItem> = emptyList()
    private var cloudSongsList: List<SongListItem> = emptyList()
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty
    private var cloudBackCallback: OnBackPressedCallback? = null

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var currentSongs: List<SongListItem> = emptyList()
    private val miniCoverLoader by lazy {
        MiniPlayerCoverLoader(
            lifecycleScope,
            albumArtLoader,
            binding.miniPlayer.miniCover,
            binding.miniPlayer.miniCoverFallback,
        )
    }
    private var pendingDeleteSong: Song? = null
    private var pendingSdDeleteSong: Song? = null

    // Evita reescanear y redibujar en exceso al volver a la pantalla.
    private var lastScanStartedAt: Long = 0L
    private var lastRenderedSignature: Any? = null

    private val sdTreeDeleteLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val song = pendingSdDeleteSong
            pendingSdDeleteSong = null
            if (uri == null || song == null) return@registerForActivityResult
            storageAccess.rememberTree(uri)
            if (storageAccess.needsAccess(song.filePath)) {
                Toast.makeText(this, R.string.sd_access_wrong_folder, Toast.LENGTH_LONG).show()
            } else {
                deleteSong(song)
            }
        }

    private val deleteRequestLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val song = pendingDeleteSong
            pendingDeleteSong = null
            if (song != null && result.resultCode == RESULT_OK) {
                finishSongDeletion(song)
            } else if (song != null) {
                Toast.makeText(this, R.string.song_delete_cancelled, Toast.LENGTH_SHORT).show()
            }
        }

    private val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result[audioPermission] == true) onPermissionGranted() else showPermissionDenied()
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateMiniPlayer()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                mediaItem?.mediaId?.toLongOrNull()?.let(viewModel::recordPlay)
            }
            updateMiniPlayer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateMiniPlayer()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            updateMiniPlayer()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            updateMiniPlayer()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // El splash del tema de arranque se sustituye por el tema normal.
        setTheme(R.style.Theme_Musicly)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // El foco inicial queda en el root (focusableInTouchMode en el layout):
        // evita que el buscador arranque enfocado con el cursor parpadeando.
        binding.searchInput.clearFocus()

        adapter = SongAdapter(
            scope = lifecycleScope,
            albumArtLoader = albumArtLoader,
            onClick = ::onSongTap,
            onFavoriteClick = viewModel::toggleFavorite,
            onMoreClick = { song, anchor -> showSongMenu(anchor, song) },
        )
        binding.songList.adapter = adapter
        cardAdapter = SongCardAdapter(
            scope = lifecycleScope,
            albumArtLoader = albumArtLoader,
            onClick = ::onSongTap,
            onFavoriteClick = viewModel::toggleFavorite,
            onMoreClick = { song, anchor -> showSongMenu(anchor, song) },
        )

        groupAdapter = GroupAdapter(
            scope = lifecycleScope,
            albumArtLoader = albumArtLoader,
            onClick = { entry ->
                viewModel.openGroup(entry)
                binding.searchInput.text?.clear()
                hideKeyboard()
            },
        )
        cloudSubfolderAdapter = GroupAdapter(
            scope = lifecycleScope,
            albumArtLoader = albumArtLoader,
            onClick = { entry -> viewModel.openGroup(entry) },
        )
        cloudConcatAdapter = ConcatAdapter(cloudSubfolderAdapter, adapter)
        binding.groupList.adapter = groupAdapter
        playlistAdapter = PlaylistAdapter(
            onClick = { summary ->
                startActivity(
                    Intent(this, PlaylistDetailActivity::class.java)
                        .putExtra(PlaylistDetailActivity.EXTRA_ID, summary.playlist.id)
                        .putExtra(PlaylistDetailActivity.EXTRA_NAME, summary.playlist.name),
                )
            },
            onMore = ::showPlaylistMenu,
        )
        binding.playlistList.adapter = playlistAdapter
        binding.fabNewPlaylist.setOnClickListener { showPlaylistEditDialog(null) }
        binding.groupBack.setOnClickListener {
            if (viewModel.cloudLocation.value != null) {
                viewModel.navigateCloudUp()
            } else {
                viewModel.clearGroup()
            }
        }
        binding.groupMore.setOnClickListener { showGroupMenu(it) }
        cloudBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (viewModel.cloudLocation.value != null) {
                    viewModel.navigateCloudUp()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }.also { onBackPressedDispatcher.addCallback(this, it) }
        binding.libraryTabs.addOnTabSelectedListener(
            object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    val newTab = when (tab.position) {
                        1 -> LibraryTab.PLAYLISTS
                        2 -> LibraryTab.ALBUMS
                        3 -> LibraryTab.ARTISTS
                        4 -> LibraryTab.GENRES
                        5 -> LibraryTab.FOLDERS
                        else -> LibraryTab.SONGS
                    }
                    // La sincronización programática del tab no debe limpiar el grupo abierto.
                    if (viewModel.tab.value != newTab) viewModel.setTab(newTab)
                }

                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
            },
        )

        binding.scanButton.setOnClickListener { ensurePermissionAndScan() }
        binding.searchInput.doAfterTextChanged { text ->
            viewModel.setQuery(text?.toString().orEmpty())
        }
        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val filter = when {
                checkedIds.contains(R.id.chipFavorites) -> LibraryFilter.FAVORITES
                checkedIds.contains(R.id.chipRecent) -> LibraryFilter.RECENT
                checkedIds.contains(R.id.chipMostPlayed) -> LibraryFilter.MOST_PLAYED
                else -> LibraryFilter.ALL
            }
            viewModel.setFilter(filter)
        }
        binding.toolbar.inflateMenu(R.menu.menu_main)
        updateViewModeMenuItem()
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_youtube -> {
                    startActivity(Intent(this, YouTubeActivity::class.java))
                    true
                }
                R.id.action_queue -> {
                    Navigator.openQueue(this)
                    true
                }
                R.id.action_downloads -> {
                    startActivity(Intent(this, DownloadsActivity::class.java))
                    true
                }
                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }
                R.id.action_history -> {
                    startActivity(Intent(this, HistoryActivity::class.java))
                    true
                }
                R.id.action_view_mode -> {
                    toggleViewMode()
                    true
                }
                else -> false
            }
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
        binding.miniPlayer.miniPrevious.setOnClickListener { seekPrevious() }
        binding.miniPlayer.miniNext.setOnClickListener { seekNext() }
        binding.miniPlayer.miniClose.setOnClickListener { closeMiniPlayer() }
        binding.miniPlayer.root.setOnClickListener {
            Navigator.openPlayer(this)
        }

        requestNotificationPermissionIfNeeded()
        connectController()
        observeLibrary()
        handleOpenGroupIntent(intent)
        ensurePermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenGroupIntent(intent)
    }

    private fun handleOpenGroupIntent(intent: Intent?) {
        val artist = intent?.getStringExtra(EXTRA_OPEN_ARTIST)
        val album = intent?.getStringExtra(EXTRA_OPEN_ALBUM)
        when {
            artist != null -> viewModel.openGroup(LibraryTab.ARTISTS, artist, artist)
            album != null -> viewModel.openGroup(LibraryTab.ALBUMS, album, album)
        }
        intent?.removeExtra(EXTRA_OPEN_ARTIST)
        intent?.removeExtra(EXTRA_OPEN_ALBUM)
    }

    private fun requestScan() {
        val now = System.currentTimeMillis()
        val recently = now - lastScanStartedAt in 0 until SCAN_DEBOUNCE_MS
        if (viewModel.scanning.value || recently) return
        lastScanStartedAt = now
        viewModel.scan()
    }

    private fun requestScanForce() {
        val now = System.currentTimeMillis()
        if (viewModel.scanning.value) return
        lastScanStartedAt = now
        viewModel.scan()
    }

    override fun onResume() {
        super.onResume()
        // Refresca la biblioteca al volver a la app para detectar música nueva o eliminada.
        if (hasAudioPermission()) {
            requestScan()
            maybeRequestAllFilesAccess()
        }
    }

    private fun maybeRequestAllFilesAccess() {
        if (!AllFilesAccess.isRequired() || AllFilesAccess.isGranted()) return
        val app = application as MusiclyApp
        if (app.settings.allFilesPromptShown) return
        app.settings.allFilesPromptShown = true
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.all_files_access_title)
            .setMessage(R.string.all_files_access_message)
            .setPositiveButton(R.string.all_files_access_open_settings) { _, _ ->
                if (!AllFilesAccess.openSettings(this)) {
                    Toast.makeText(
                        this,
                        R.string.all_files_access_settings_error,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton(R.string.all_files_access_later, null)
            .show()
    }

    override fun onDestroy() {
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onDestroy()
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED

    private fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun ensurePermission() {
        if (hasAudioPermission()) onPermissionGranted() else permissionLauncher.launch(requiredPermissions())
    }

    private fun ensurePermissionAndScan() {
        if (hasAudioPermission()) requestScanForce() else permissionLauncher.launch(requiredPermissions())
    }

    private fun onPermissionGranted() {
        binding.permissionMessage.visibility = View.GONE
        requestScanForce()
    }

    private fun showPermissionDenied() {
        binding.permissionMessage.visibility = View.VISIBLE
        binding.permissionMessage.text = getString(R.string.permission_audio_denied)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture?.addListener({
            controller = controllerFuture?.get()?.also { it.addListener(playerListener) }
            updateMiniPlayer()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun refreshDisplayedSongs() {
        val inCloud = viewModel.cloudLocation.value != null
        val list = if (inCloud) cloudSongsList else librarySongsList
        if (currentSongs !== list) {
            currentSongs = list
            adapter.submitList(list)
            cardAdapter.submitList(list)
        }
        renderMode()
    }

    private fun observeLibrary() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.songs.collect { songs ->
                        librarySongsList = songs
                        refreshDisplayedSongs()
                    }
                }
                launch {
                    viewModel.cloudFolderSongs.collect { songs ->
                        cloudSongsList = songs
                        refreshDisplayedSongs()
                    }
                }
                launch {
                    viewModel.cloudSubfolders.collect { entries ->
                        cloudSubfolders = entries
                        cloudSubfolderAdapter.submitList(entries)
                        renderMode()
                    }
                }
                launch {
                    viewModel.cloudLocation.collect { location ->
                        cloudBackCallback?.isEnabled = location != null
                        refreshDisplayedSongs()
                    }
                }
                launch {
                    viewModel.groups.collect { groups ->
                        currentGroups = groups
                        groupAdapter.submitList(groups)
                        renderMode()
                    }
                }
                launch {
                    ((application as MusiclyApp).remoteStatus).collect { status ->
                        remoteStatus = status
                        adapter.setRemoteStatus(status)
                        cardAdapter.setRemoteStatus(status)
                    }
                }
                launch {
                    playlistsViewModel.playlists.collect { playlists ->
                        playlistAdapter.submitList(playlists)
                        renderMode()
                    }
                }
                launch { viewModel.filter.collect { renderMode() } }
                launch { viewModel.queryText.collect { renderMode() } }
                launch {
                    viewModel.tab.collect { tab ->
                        binding.libraryTabs.getTabAt(tab.ordinal)?.let { if (!it.isSelected) it.select() }
                        renderMode()
                    }
                }
                launch { viewModel.selection.collect { renderMode() } }
                launch {
                    viewModel.scanning.collect { scanning ->
                        binding.scanProgress.visibility = if (scanning) View.VISIBLE else View.GONE
                        binding.scanButton.isEnabled = !scanning
                    }
                }
            }
        }
    }

    private fun renderMode() {
        val tab = viewModel.tab.value
        val selection = viewModel.selection.value
        val cloud = viewModel.cloudLocation.value
        val inCloud = cloud != null
        val songsMode = tab == LibraryTab.SONGS
        val playlistsMode = tab == LibraryTab.PLAYLISTS
        val showingGroups = !songsMode && !playlistsMode && selection == null && !inCloud

        // Si nada de lo que pinta el modo actual ha cambiado, no se redibuja.
        val cards = songsMode && selection == null && !inCloud &&
            (application as MusiclyApp).settings.libraryViewMode == AppSettings.VIEW_CARDS
        val signature = RenderSignature(
            tab = tab,
            selection = selection,
            cloud = cloud,
            cards = cards,
            filter = viewModel.filter.value,
            query = viewModel.queryText.value,
            currentSongs = currentSongs,
            librarySongsSize = librarySongsList.size,
            cloudSongsSize = cloudSongsList.size,
            groupCount = currentGroups.size,
            cloudSubfolderCount = cloudSubfolders.size,
            playlistCount = playlistsViewModel.playlists.value.size,
        )
        if (lastRenderedSignature == signature) return
        lastRenderedSignature = signature

        binding.filterChipsScroll.visibility =
            if (songsMode && selection == null) View.VISIBLE else View.GONE
        binding.searchLayout.visibility =
            if (playlistsMode || inCloud) View.GONE else View.VISIBLE
        // Al ocultar la barra de búsqueda, quitarle el foco y cerrar el teclado
        // para que al volver a mostrarse no quede enfocada automáticamente.
        if (playlistsMode || inCloud) {
            binding.searchInput.clearFocus()
            hideKeyboard()
        }
        binding.fabNewPlaylist.visibility = if (playlistsMode) View.VISIBLE else View.GONE
        binding.groupHeader.visibility =
            if (selection != null || inCloud) View.VISIBLE else View.GONE
        binding.groupHeaderTitle.text = when {
            inCloud -> cloud?.breadcrumb.orEmpty()
            selection != null -> selection.title
            else -> ""
        }
        binding.groupHeaderCount.text =
            if (inCloud || selection != null) currentSongs.size.toString() else ""

        // Lista o tarjetas (solo en la pestaña Canciones sin grupo abierto).
        val targetAdapter: androidx.recyclerview.widget.RecyclerView.Adapter<*> = when {
            inCloud -> cloudConcatAdapter
            cards -> cardAdapter
            else -> adapter
        }
        if (binding.songList.adapter !== targetAdapter) {
            binding.songList.layoutManager =
                if (cards) GridLayoutManager(this, 2) else LinearLayoutManager(this)
            binding.songList.adapter = targetAdapter
        }

        updateEmptyState(
            songs = currentSongs,
            filter = viewModel.filter.value,
            query = viewModel.queryText.value,
            showingGroups = showingGroups,
            selection = selection,
            showingPlaylists = playlistsMode,
            cloudLocation = cloud,
            cloudSubfoldersCount = cloudSubfolders.size,
        )
    }

    private fun toggleViewMode() {
        val app = application as MusiclyApp
        app.settings.libraryViewMode =
            if (app.settings.libraryViewMode == AppSettings.VIEW_CARDS) {
                AppSettings.VIEW_LIST
            } else {
                AppSettings.VIEW_CARDS
            }
        updateViewModeMenuItem()
        renderMode()
    }

    private fun updateViewModeMenuItem() {
        val cards = (application as MusiclyApp).settings.libraryViewMode == AppSettings.VIEW_CARDS
        binding.toolbar.menu.findItem(R.id.action_view_mode)?.apply {
            title = getString(if (cards) R.string.view_as_list else R.string.view_as_cards)
            setIcon(if (cards) R.drawable.ic_view_list else R.drawable.ic_grid)
        }
    }

    private fun updateEmptyState(
        songs: List<SongListItem>,
        filter: LibraryFilter,
        query: String,
        showingGroups: Boolean = false,
        selection: GroupSelection? = null,
        showingPlaylists: Boolean = false,
        cloudLocation: CloudLocation? = null,
        cloudSubfoldersCount: Int = 0,
    ) {
        val inCloud = cloudLocation != null
        val playlistCount = playlistsViewModel.playlists.value.size
        val itemCount = when {
            showingPlaylists -> playlistCount
            showingGroups -> currentGroups.size
            inCloud -> songs.size + cloudSubfoldersCount
            else -> songs.size
        }
        val empty = itemCount == 0
        // El botón de escanear solo se oculta con el estado vacío; se restaura al haber contenido.
        if (!empty) {
            binding.scanButton.visibility = View.VISIBLE
        }
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.songList.visibility = if (inCloud) {
            if (itemCount > 0) View.VISIBLE else View.GONE
        } else {
            if (!showingGroups && !showingPlaylists && songs.isNotEmpty()) View.VISIBLE else View.GONE
        }
        binding.groupList.visibility =
            if (showingGroups && currentGroups.isNotEmpty()) View.VISIBLE else View.GONE
        binding.playlistList.visibility =
            if (showingPlaylists && playlistCount > 0) View.VISIBLE else View.GONE
        if (!empty) return

        binding.scanButton.visibility =
            if (showingPlaylists || inCloud) View.GONE else View.VISIBLE
        when {
            showingPlaylists -> {
                binding.emptyTitle.setText(R.string.empty_playlists_title)
                binding.emptyBody.setText(R.string.empty_playlists_body)
            }
            inCloud -> {
                binding.emptyTitle.text = cloudLocation?.folderName.orEmpty()
                binding.emptyBody.setText(R.string.cloud_folder_empty)
            }
            showingGroups -> {
                val plural = getString(
                    when (viewModel.tab.value) {
                        LibraryTab.ALBUMS -> R.string.group_empty_albums
                        LibraryTab.ARTISTS -> R.string.group_empty_artists
                        LibraryTab.GENRES -> R.string.group_empty_genres
                        else -> R.string.group_empty_folders
                    },
                )
                binding.emptyTitle.text = getString(R.string.group_empty_title, plural)
                binding.emptyBody.setText(R.string.group_empty_body)
            }
            selection != null -> {
                binding.emptyTitle.setText(R.string.group_no_songs)
                binding.emptyBody.setText(R.string.group_empty_body)
            }
            query.isNotBlank() -> {
                binding.emptyTitle.setText(R.string.search_empty_title)
                binding.emptyBody.text = getString(R.string.search_empty_body, query.trim())
            }
            else -> {
                val (title, body) = when (filter) {
                    LibraryFilter.FAVORITES ->
                        R.string.favorites_empty_title to R.string.favorites_empty_body
                    LibraryFilter.RECENT ->
                        R.string.recent_empty_title to R.string.recent_empty_body
                    LibraryFilter.MOST_PLAYED ->
                        R.string.most_played_empty_title to R.string.most_played_empty_body
                    LibraryFilter.ALL ->
                        R.string.library_empty_title to R.string.library_empty_body
                }
                binding.emptyTitle.setText(title)
                binding.emptyBody.setText(body)
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_ARTIST = "open_artist"
        const val EXTRA_OPEN_ALBUM = "open_album"
        private const val SCAN_DEBOUNCE_MS = 3_000L
    }

    private data class RenderSignature(
        val tab: LibraryTab,
        val selection: GroupSelection?,
        val cloud: CloudLocation?,
        val cards: Boolean,
        val filter: LibraryFilter,
        val query: String,
        val currentSongs: List<SongListItem>,
        val librarySongsSize: Int,
        val cloudSongsSize: Int,
        val groupCount: Int,
        val cloudSubfolderCount: Int,
        val playlistCount: Int,
    )

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        imm.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

    private fun onSongTap(song: Song) {
        if (showUnavailableIfNeeded(song)) return
        val index = currentSongs.indexOfFirst { it.song.mediaId == song.mediaId }.coerceAtLeast(0)
        play(currentSongs.map { it.song }, index)
    }

    private fun showUnavailableIfNeeded(song: Song): Boolean {
        val reason = remoteStatus.reasonFor(song) ?: return false
        showUnavailable(reason)
        return true
    }

    private fun showUnavailable(reason: UnavailableReason) {
        Snackbar.make(binding.root, reason.messageRes, Snackbar.LENGTH_SHORT).show()
    }

    private fun play(songs: List<Song>, index: Int) {
        val player = controller ?: return
        if (songs.isEmpty()) return

        // La lista completa se carga como contexto (cola invisible): siguiente y
        // anterior funcionan en la app, la notificación y el Bluetooth. La cola
        // visible (manuales) se mantiene encima y tiene prioridad al navegar.
        val pendingManual = QueueEditor.pendingManual(player)
        val start = index.coerceIn(0, songs.lastIndex)
        val items = songs.map { toMediaItem(it) }
        player.setMediaItems(items, start, 0L)
        // Lo añadido a mano se conserva detrás de la nueva canción actual.
        if (pendingManual.isNotEmpty()) {
            player.addMediaItems((start + 1).coerceAtMost(player.mediaItemCount), pendingManual)
        }
        player.prepare()
        player.play()
        updateMiniPlayer()
    }

    private fun toMediaItem(song: Song, manual: Boolean = false): MediaItem =
        SongMediaItems.mediaItem(song, manual)

    private fun updateMiniPlayer() {
        val player = controller
        val item = player?.currentMediaItem
        if (player == null || item == null) {
            binding.miniPlayer.root.visibility = View.GONE
            adapter.setNowPlaying(null, false)
            cardAdapter.setNowPlaying(null, false)
            miniCoverLoader.clear()
            return
        }
        binding.miniPlayer.root.visibility = View.VISIBLE
        adapter.setNowPlaying(item.mediaId, player.isPlaying)
        cardAdapter.setNowPlaying(item.mediaId, player.isPlaying)
        binding.miniPlayer.miniTitle.text = item.mediaMetadata.title
        binding.miniPlayer.miniArtist.text = item.mediaMetadata.artist
        miniCoverLoader.load(item)

        val playing = player.isPlaying
        binding.miniPlayer.miniPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        binding.miniPlayer.miniPlayPause.contentDescription =
            getString(if (playing) R.string.pause else R.string.play)
    }

    /** Cierra el mini-reproductor: detiene la música y vacía la cola activa. */
    private fun closeMiniPlayer() {
        val player = controller ?: return
        player.pause()
        player.clearMediaItems()
        binding.miniPlayer.root.visibility = View.GONE
        adapter.setNowPlaying(null, false)
        cardAdapter.setNowPlaying(null, false)
        miniCoverLoader.clear()
    }

    /** Anterior: reinicia si llevas >3 s o no hay anterior en la cola. */
    private fun seekPrevious() {
        val player = controller ?: return
        if (player.currentPosition > 3_000 || !player.hasPreviousMediaItem()) {
            player.seekTo(0)
        } else {
            player.seekToPreviousMediaItem()
        }
    }

    /** Siguiente dentro de la cola (contexto o manuales). */
    private fun seekNext() {
        val player = controller ?: return
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
    }

    private fun showSongMenu(anchor: View, song: Song) {
        val popup = androidx.appcompat.widget.PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.menu_song_options, popup.menu)
        val favorite = viewModel.favoriteIds.value.contains(song.mediaId)
        popup.menu.findItem(R.id.action_favorite)?.title =
            getString(if (favorite) R.string.remove_favorite else R.string.add_favorite)
        val streaming = song.isCloudStreaming
        popup.menu.findItem(R.id.action_cloud_download)?.isVisible = streaming
        popup.menu.findItem(R.id.action_search_metadata)?.isVisible = !streaming
        popup.menu.findItem(R.id.action_edit_tags)?.isVisible = !streaming
        popup.menu.findItem(R.id.action_delete)?.isVisible = !streaming
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_play -> {
                    if (!showUnavailableIfNeeded(song)) playFromMenu(song)
                    true
                }
                R.id.action_cloud_download -> {
                    downloadCloudSong(song)
                    true
                }
                R.id.action_play_next -> {
                    playNext(song)
                    true
                }
                R.id.action_add_to_queue -> {
                    addToQueue(song)
                    true
                }
                R.id.action_add_to_playlist -> {
                    showAddToPlaylistDialog(listOf(song))
                    true
                }
                R.id.action_favorite -> {
                    val nowFavorite = !viewModel.favoriteIds.value.contains(song.mediaId)
                    viewModel.toggleFavorite(song)
                    Snackbar.make(
                        binding.root,
                        if (nowFavorite) R.string.favorite_added else R.string.favorite_removed,
                        Snackbar.LENGTH_SHORT,
                    ).show()
                    true
                }
                R.id.action_search_metadata -> {
                    startActivity(
                        Intent(this, SearchMetadataActivity::class.java)
                            .putExtra(SearchMetadataActivity.EXTRA_SONG_ID, song.mediaId),
                    )
                    true
                }
                R.id.action_edit_tags -> {
                    startActivity(
                        Intent(this, EditTagsActivity::class.java)
                            .putExtra(EditTagsActivity.EXTRA_SONG_ID, song.mediaId),
                    )
                    true
                }
                R.id.action_file_info -> {
                    showFileInfoDialog(song)
                    true
                }
                R.id.action_delete -> {
                    confirmDeleteSong(song)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showGroupMenu(anchor: View) {
        val cloud = viewModel.cloudLocation.value
        if (cloud != null) {
            showCloudFolderMenu(anchor, cloud)
            return
        }
        val songs = currentSongs.map { it.song }
        if (songs.isEmpty()) return
        androidx.appcompat.widget.PopupMenu(this, anchor).apply {
            menuInflater.inflate(R.menu.menu_group_options, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_group_play_all -> {
                        play(songs, 0)
                        true
                    }
                    R.id.action_group_add_queue -> {
                        addAllToQueue(songs)
                        true
                    }
                    R.id.action_group_add_playlist -> {
                        showAddToPlaylistDialog(songs)
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun showCloudFolderMenu(anchor: View, location: CloudLocation) {
        val songs = currentSongs.map { it.song }
        androidx.appcompat.widget.PopupMenu(this, anchor).apply {
            menuInflater.inflate(R.menu.menu_cloud_folder_options, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_cloud_play_folder -> {
                        if (songs.isEmpty()) {
                            Snackbar.make(binding.root, R.string.group_no_songs, Snackbar.LENGTH_SHORT).show()
                        } else {
                            play(songs, 0)
                        }
                        true
                    }
                    R.id.action_cloud_add_queue -> {
                        if (songs.isEmpty()) {
                            Snackbar.make(binding.root, R.string.group_no_songs, Snackbar.LENGTH_SHORT).show()
                        } else {
                            addAllToQueue(songs)
                        }
                        true
                    }
                    R.id.action_cloud_download_folder -> {
                        downloadCloudFolder(location)
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun downloadCloudSong(song: Song) {
        if (!song.isCloudStreaming) return
        if (!remoteStatus.isCloudDownloadAllowed()) {
            val message = if (!remoteStatus.cloudReady) {
                R.string.cloud_download_requires_ready
            } else {
                R.string.cloud_download_cancelled_offline
            }
            Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
            return
        }
        CloudDownloadService.enqueueSong(this, song.mediaId)
        Snackbar.make(binding.root, R.string.cloud_download_started, Snackbar.LENGTH_SHORT).show()
    }

    private fun downloadCloudFolder(location: CloudLocation) {
        if (!remoteStatus.isCloudDownloadAllowed()) {
            val message = if (!remoteStatus.cloudReady) {
                R.string.cloud_download_requires_ready
            } else {
                R.string.cloud_download_cancelled_offline
            }
            Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val targets = withContext(Dispatchers.IO) {
                (application as MusiclyApp).cloudRepository.streamingTargets(
                    location.linkId,
                    location.folderId,
                )
            }
            if (targets.isEmpty()) {
                Snackbar.make(binding.root, R.string.cloud_download_nothing, Snackbar.LENGTH_SHORT).show()
            } else {
                CloudDownloadService.enqueueFolder(this@MainActivity, location.linkId, location.folderId)
                Snackbar.make(
                    binding.root,
                    getString(R.string.cloud_download_folder_started, targets.size),
                    Snackbar.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun showPlaylistMenu(summary: PlaylistSummary, anchor: View) {
        androidx.appcompat.widget.PopupMenu(this, anchor).apply {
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
                        showPlaylistEditDialog(summary)
                        true
                    }
                    R.id.action_delete -> {
                        confirmDeletePlaylist(summary)
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun playPlaylist(summary: PlaylistSummary) {
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                (application as MusiclyApp).playlistRepository.entriesOf(summary.playlist.id)
            }
            val outcome = PlaylistActions.play(
                controller,
                entries,
                (application as MusiclyApp).youTubeRepository,
            )
            showPlaylistOutcome(outcome, queued = false)
        }
    }

    private fun addPlaylistToQueue(summary: PlaylistSummary) {
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                (application as MusiclyApp).playlistRepository.entriesOf(summary.playlist.id)
            }
            val outcome = PlaylistActions.addToQueue(
                controller,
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

    private fun showPlaylistEditDialog(existing: PlaylistSummary?) {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        dialogBinding.editText.setText(existing?.playlist?.name.orEmpty())
        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) R.string.new_playlist else R.string.rename_playlist)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = dialogBinding.editText.text?.toString().orEmpty()
                if (existing == null) {
                    playlistsViewModel.create(name)
                } else {
                    playlistsViewModel.rename(existing.playlist.id, name)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeletePlaylist(summary: PlaylistSummary) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_playlist)
            .setMessage(getString(R.string.delete_playlist_message, summary.playlist.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                playlistsViewModel.delete(summary.playlist.id)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun playFromMenu(song: Song) {
        val list = currentSongs.map { it.song }
        val index = list.indexOfFirst { it.mediaId == song.mediaId }
        if (index >= 0) {
            play(list, index)
        } else {
            play(listOf(song), 0)
        }
    }

    private fun playNext(song: Song) {
        val player = controller ?: return
        disableShuffleForManual(player)
        val started = QueueEditor.addManual(
            player,
            listOf(toMediaItem(song, manual = true)),
            atFront = true,
        )
        if (!started) {
            Snackbar.make(binding.root, R.string.song_playing_next, Snackbar.LENGTH_SHORT).show()
        }
        updateMiniPlayer()
    }

    private fun addToQueue(song: Song) {
        val player = controller ?: return
        disableShuffleForManual(player)
        val started = QueueEditor.addManual(player, listOf(toMediaItem(song, manual = true)))
        if (!started) {
            Snackbar.make(binding.root, R.string.song_added_to_queue, Snackbar.LENGTH_SHORT).show()
        }
        updateMiniPlayer()
    }

    /** Con aleatorio activo no se puede garantizar la prioridad de lo manual. */
    private fun disableShuffleForManual(player: MediaController) {
        if (!player.shuffleModeEnabled) return
        player.shuffleModeEnabled = false
        Snackbar.make(
            binding.root,
            R.string.shuffle_off_for_queue,
            Snackbar.LENGTH_SHORT,
        ).show()
    }

    private fun addAllToQueue(songs: List<Song>) {
        val player = controller ?: return
        if (songs.isEmpty()) return
        disableShuffleForManual(player)
        val started = QueueEditor.addManual(
            player,
            songs.map { toMediaItem(it, manual = true) },
        )
        if (!started) {
            Snackbar.make(
                binding.root,
                getString(R.string.group_added_to_queue, songs.size),
                Snackbar.LENGTH_SHORT,
            ).show()
        }
        updateMiniPlayer()
    }

    private fun showAddToPlaylistDialog(songs: List<Song>) {
        if (songs.isEmpty()) return
        lifecycleScope.launch {
            val playlists = withContext(Dispatchers.IO) {
                (application as MusiclyApp).playlistRepository.summariesOnce()
            }
            val labels = playlists.map { "${it.playlist.name} (${it.songCount})" }
                .toMutableList()
            labels += getString(R.string.new_playlist_action)
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(R.string.add_to_playlist)
                .setItems(labels.toTypedArray()) { _, which ->
                    if (which == playlists.size) {
                        showNewPlaylistDialog(songs)
                    } else {
                        addSongsToPlaylist(playlists[which], songs)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showNewPlaylistDialog(songs: List<Song>) {
        val dialogBinding = DialogEditTextBinding.inflate(layoutInflater)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.new_playlist)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.create) { _, _ ->
                val name = dialogBinding.editText.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) return@setPositiveButton
                lifecycleScope.launch {
                    val added = withContext(Dispatchers.IO) {
                        val repo = (application as MusiclyApp).playlistRepository
                        val id = repo.create(name)
                        repo.addSongs(id, songs.map { it.mediaId })
                    }
                    Snackbar.make(
                        binding.root,
                        getString(R.string.group_added_to_playlist, added, name),
                        Snackbar.LENGTH_SHORT,
                    ).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addSongsToPlaylist(summary: PlaylistSummary, songs: List<Song>) {
        lifecycleScope.launch {
            val added = withContext(Dispatchers.IO) {
                (application as MusiclyApp).playlistRepository.addSongs(
                    summary.playlist.id,
                    songs.map { it.mediaId },
                )
            }
            val message = if (added > 0) {
                getString(R.string.group_added_to_playlist, added, summary.playlist.name)
            } else {
                getString(R.string.songs_already_in_playlist, summary.playlist.name)
            }
            Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun showFileInfoDialog(song: Song) {
        val path = song.filePath ?: song.remotePath
        val file = song.filePath?.let { java.io.File(it) }
        val format = path?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() }?.uppercase()
        val size = when {
            file?.takeIf { it.exists() } != null ->
                Formatter.formatShortFileSize(this, file.length())
            song.sizeBytes > 0L -> Formatter.formatShortFileSize(this, song.sizeBytes)
            else -> null
        }
        val formatAndSize = listOfNotNull(format, size).joinToString(" · ").ifBlank { "—" }
        val location = when {
            song.isCloudStreaming -> getString(R.string.cloud_drive_label)
            path == null -> "—"
            path.startsWith("/storage/emulated") || path.startsWith("/sdcard/") ->
                getString(R.string.storage_internal)
            path.startsWith("/storage/") -> getString(R.string.storage_sdcard)
            else -> path.substringBefore('/', path)
        }
        val lines = listOf(
            getString(R.string.info_value, getString(R.string.info_title), song.title),
            getString(R.string.info_value, getString(R.string.info_artist), song.artist),
            getString(R.string.info_value, getString(R.string.info_album), song.album),
            getString(R.string.info_value, getString(R.string.info_duration), com.acd212.musicly.util.formatDuration(song.durationMs)),
            getString(R.string.info_value, getString(R.string.info_format), formatAndSize),
            getString(R.string.info_value, getString(R.string.info_location), location),
            getString(R.string.info_value, getString(R.string.info_path), path ?: song.contentUri),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.file_info)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun confirmDeleteSong(song: Song) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_song_title)
            .setMessage(getString(R.string.delete_song_message, song.title))
            .setPositiveButton(R.string.delete) { _, _ -> deleteSong(song) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteSong(song: Song) {
        val path = song.filePath
        if (storageAccess.needsAccess(path)) {
            pendingSdDeleteSong = song
            Toast.makeText(this, R.string.sd_access_needed, Toast.LENGTH_LONG).show()
            sdTreeDeleteLauncher.launch(storageAccess.initialTreeUri(path))
            return
        }
        if (StorageAccess.isRemovablePath(path)) {
            deleteSongViaSaf(song)
            return
        }
        val uri = Uri.parse(song.contentUri)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingDeleteSong = song
            val request = MediaStore.createDeleteRequest(contentResolver, listOf(uri))
            deleteRequestLauncher.launch(
                IntentSenderRequest.Builder(request.intentSender).build(),
            )
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { deleteSongNow(song, uri) }
            }
            result.onSuccess { outcome ->
                when (outcome) {
                    DeleteOutcome.DELETED -> finishSongDeletion(song)
                    DeleteOutcome.CANCELLED -> Toast.makeText(
                        this@MainActivity, R.string.song_delete_cancelled, Toast.LENGTH_SHORT,
                    ).show()
                    is DeleteOutcome.NeedsConsent -> {
                        pendingDeleteSong = song
                        deleteRequestLauncher.launch(
                            IntentSenderRequest.Builder(outcome.intentSender).build(),
                        )
                    }
                    DeleteOutcome.FAILED -> Toast.makeText(
                        this@MainActivity, R.string.song_delete_error, Toast.LENGTH_SHORT,
                    ).show()
                }
            }.onFailure {
                Toast.makeText(
                    this@MainActivity, R.string.song_delete_error, Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun deleteSongViaSaf(song: Song) {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                val path = song.filePath ?: return@withContext false
                val docUri = storageAccess.documentUriFor(path) ?: return@withContext false
                if (!storageAccess.deleteDocument(docUri)) return@withContext false
                runCatching { contentResolver.delete(Uri.parse(song.contentUri), null, null) }
                true
            }
            if (deleted) {
                finishSongDeletion(song)
            } else {
                Toast.makeText(
                    this@MainActivity, R.string.song_delete_error, Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private sealed interface DeleteOutcome {
        data object DELETED : DeleteOutcome
        data object CANCELLED : DeleteOutcome
        data object FAILED : DeleteOutcome
        data class NeedsConsent(val intentSender: IntentSender) : DeleteOutcome
    }

    private fun deleteSongNow(song: Song, uri: Uri): DeleteOutcome {
        val file = song.filePath?.let { java.io.File(it) }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            // Con permiso de escritura se borra primero la fila de MediaStore y
            // después el archivo físico. En la microSD, borrar solo vía
            // MediaStore puede quitar la fila sin borrar el archivo, y borrar
            // solo el archivo deja la fila huérfana.
            var rowDeleted = 0
            runCatching { rowDeleted = contentResolver.delete(uri, null, null) }
            if (file != null && file.exists()) {
                if (!file.delete()) {
                    if (rowDeleted > 0) {
                        android.media.MediaScannerConnection.scanFile(
                            this, arrayOf(file.absolutePath), null, null,
                        )
                    }
                    return DeleteOutcome.FAILED
                }
            }
            if (rowDeleted <= 0 && file != null) {
                android.media.MediaScannerConnection.scanFile(
                    this, arrayOf(file.absolutePath), null, null,
                )
            }
            return DeleteOutcome.DELETED
        }
        var deleted = 0
        var consent: IntentSender? = null
        try {
            deleted = contentResolver.delete(uri, null, null)
        } catch (e: RecoverableSecurityException) {
            consent = e.userAction.actionIntent.intentSender
        } catch (_: SecurityException) {
            // Se intenta con la ruta directa si el proveedor no permite borrar.
        }
        if (deleted <= 0 && consent == null && file != null && file.exists() && file.delete()) {
            deleted = 1
        }
        if (deleted > 0 && file != null && file.exists() && !file.delete()) {
            return DeleteOutcome.FAILED
        }
        return when {
            deleted > 0 -> DeleteOutcome.DELETED
            consent != null -> DeleteOutcome.NeedsConsent(consent)
            else -> DeleteOutcome.FAILED
        }
    }

    private fun finishSongDeletion(song: Song) {
        val player = controller
        if (player != null) {
            for (index in player.mediaItemCount - 1 downTo 0) {
                if (player.getMediaItemAt(index).mediaId == song.mediaId.toString()) {
                    player.removeMediaItem(index)
                }
            }
            updateMiniPlayer()
        }
        if (song.isCloudDownloaded) {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    runCatching {
                        (application as MusiclyApp).cloudRepository.deleteDownloadedCopy(song)
                    }
                }
                requestScanForce()
                Snackbar.make(binding.root, R.string.song_deleted, Snackbar.LENGTH_SHORT).show()
            }
        } else {
            requestScanForce()
            Snackbar.make(binding.root, R.string.song_deleted, Snackbar.LENGTH_SHORT).show()
        }
    }

}
