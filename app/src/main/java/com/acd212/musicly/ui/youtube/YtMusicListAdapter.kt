package com.acd212.musicly.ui.youtube

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.acd212.musicly.R
import com.acd212.musicly.data.metadata.AlbumArtLoader
import com.acd212.musicly.data.ytmusic.YtMusicCard
import com.acd212.musicly.data.ytmusic.YtMusicDownloaded
import com.acd212.musicly.data.ytmusic.YtMusicSong
import com.acd212.musicly.databinding.ItemYtmCardBinding
import com.acd212.musicly.databinding.ItemYtmCardRowBinding
import com.acd212.musicly.databinding.ItemYtmCarouselBinding
import com.acd212.musicly.databinding.ItemYtmDetailHeaderBinding
import com.acd212.musicly.databinding.ItemYtmHeaderBinding
import com.acd212.musicly.databinding.ItemYtmSongRowBinding
import com.acd212.musicly.util.formatDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Lista única para Inicio, Explorar, Buscar, Biblioteca y el detalle: cabeceras
 * de sección, carruseles horizontales, canciones, tarjetas y descargadas.
 */
class YtMusicListAdapter(
    private val onSongClick: (YtMusicSong) -> Unit,
    private val onSongQueue: (YtMusicSong) -> Unit,
    private val onSongDownload: (YtMusicSong) -> Unit,
    private val onCardClick: (YtMusicCard) -> Unit,
    private val onDownloadedClick: (YtMusicDownloaded) -> Unit,
    private val onPlayAll: () -> Unit,
    private val scope: CoroutineScope? = null,
    private val albumArtLoader: AlbumArtLoader? = null,
    private val onDownloadedQueue: (YtMusicDownloaded) -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<YtMusicRow> = emptyList()
    private var stableIds: List<Long> = emptyList()
    private var resolvingVideoId: String? = null

    init {
        setHasStableIds(true)
    }

    /**
     * Sustituye la lista aplicando solo los cambios (DiffUtil sobre
     * [YtMusicRow.stableKey]): al añadir una página solo se notifican las
     * inserciones del final, sin reenlazar el resto. La firma se mantiene para
     * no romper a los llamadores de Inicio, Explorar, Biblioteca y detalle.
     */
    fun submit(newRows: List<YtMusicRow>) {
        val oldRows = rows
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size

            override fun getNewListSize(): Int = newRows.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldRow = oldRows[oldItemPosition]
                val newRow = newRows[newItemPosition]
                return oldRow::class == newRow::class && oldRow.stableKey == newRow.stableKey
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldRows[oldItemPosition] == newRows[newItemPosition]

            override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? = null
        })
        rows = newRows
        stableIds = computeStableIds(newRows)
        diff.dispatchUpdatesTo(this)
    }

    fun setResolving(videoId: String?) {
        if (resolvingVideoId == videoId) return
        val previousPosition = resolvingVideoId?.let { previousId ->
            rows.indexOfFirst { row ->
                row is YtMusicRow.Song && row.song.videoId == previousId
            }
        } ?: -1
        resolvingVideoId = videoId
        val newPosition = videoId?.let { newId ->
            rows.indexOfFirst { row ->
                row is YtMusicRow.Song && row.song.videoId == newId
            }
        } ?: -1
        if (previousPosition >= 0) notifyItemChanged(previousPosition)
        if (newPosition >= 0 && newPosition != previousPosition) {
            notifyItemChanged(newPosition)
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long =
        stableIds.getOrNull(position) ?: RecyclerView.NO_ID

    /**
     * IDS estables derivados de la clave de cada fila. Si una clave se repite
     * (p. ej. la misma canción en dos secciones de Inicio), el número de
     * aparición desambigua las filas posteriores sin cambiar el ID de la
     * primera en envíos sucesivos.
     */
    private fun computeStableIds(items: List<YtMusicRow>): List<Long> {
        val occurrences = mutableMapOf<String, Int>()
        return items.map { row ->
            val occurrence = occurrences.getOrDefault(row.stableKey, 0)
            occurrences[row.stableKey] = occurrence + 1
            row.stableKey.hashCode().toLong() * 31L + occurrence.toLong()
        }
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is YtMusicRow.Header -> TYPE_HEADER
        is YtMusicRow.Carousel -> TYPE_CAROUSEL
        is YtMusicRow.Song -> TYPE_SONG
        is YtMusicRow.Card -> TYPE_CARD
        is YtMusicRow.Downloaded -> TYPE_DOWNLOADED
        is YtMusicRow.DetailHeader -> TYPE_DETAIL_HEADER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(ItemYtmHeaderBinding.inflate(inflater, parent, false))
            TYPE_CAROUSEL -> CarouselHolder(ItemYtmCarouselBinding.inflate(inflater, parent, false))
            TYPE_SONG -> SongHolder(ItemYtmSongRowBinding.inflate(inflater, parent, false))
            TYPE_CARD -> CardHolder(ItemYtmCardRowBinding.inflate(inflater, parent, false))
            TYPE_DOWNLOADED -> DownloadedHolder(ItemYtmSongRowBinding.inflate(inflater, parent, false))
            else -> DetailHeaderHolder(ItemYtmDetailHeaderBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is YtMusicRow.Header -> (holder as HeaderHolder).bind(row)
            is YtMusicRow.Carousel -> (holder as CarouselHolder).bind(row)
            is YtMusicRow.Song -> (holder as SongHolder).bind(row)
            is YtMusicRow.Card -> (holder as CardHolder).bind(row)
            is YtMusicRow.Downloaded -> (holder as DownloadedHolder).bind(row)
            is YtMusicRow.DetailHeader -> (holder as DetailHeaderHolder).bind(row)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        (holder as? DownloadedHolder)?.recycle()
    }

    private class HeaderHolder(private val binding: ItemYtmHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: YtMusicRow.Header) {
            binding.sectionTitle.text = row.title
        }
    }

    private inner class CarouselHolder(private val binding: ItemYtmCarouselBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: YtMusicRow.Carousel) {
            binding.carouselList.layoutManager =
                LinearLayoutManager(binding.root.context, LinearLayoutManager.HORIZONTAL, false)
            binding.carouselList.adapter = CarouselAdapter(row.cards)
        }
    }

    private inner class CarouselAdapter(private val cards: List<YtMusicCard>) :
        RecyclerView.Adapter<CarouselAdapter.Holder>() {

        inner class Holder(val binding: ItemYtmCardBinding) :
            RecyclerView.ViewHolder(binding.root) {
            fun bind(card: YtMusicCard) {
                binding.cardTitle.text = card.title
                binding.cardSubtitle.text = card.subtitle
                binding.cardArt.load(card.thumbnailUrl) {
                    crossfade(false)
                    placeholder(R.drawable.bg_cover_placeholder)
                    error(R.drawable.bg_cover_placeholder)
                }
                binding.cardRoot.setOnClickListener { onCardClick(card) }
            }
        }

        override fun getItemCount(): Int = cards.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemYtmCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(cards[position])
    }

    private inner class SongHolder(private val binding: ItemYtmSongRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: YtMusicRow.Song) {
            val song = row.song
            val resolving = song.videoId == resolvingVideoId
            binding.title.text = song.title
            binding.subtitle.text = listOfNotNull(
                song.artists.takeIf { it.isNotBlank() },
                song.album?.takeIf { it.isNotBlank() },
            ).joinToString(" • ").ifBlank {
                binding.root.context.getString(R.string.unknown_artist)
            }
            binding.duration.text = if (song.durationSeconds > 0) {
                formatDuration(song.durationSeconds * 1000)
            } else {
                ""
            }
            binding.thumbnail.load(song.thumbnailUrl) {
                crossfade(false)
                placeholder(R.drawable.bg_cover_placeholder)
                error(R.drawable.bg_cover_placeholder)
            }
            binding.resolving.visibility = if (resolving) View.VISIBLE else View.GONE
            binding.row.alpha = if (resolving) 0.6f else 1f
            binding.row.isEnabled = !resolving
            binding.row.setOnClickListener { if (!resolving) onSongClick(song) }
            binding.addToQueue.isEnabled = !resolving
            binding.addToQueue.setOnClickListener { if (!resolving) onSongQueue(song) }
            binding.download.isEnabled = !resolving
            binding.download.setOnClickListener { if (!resolving) onSongDownload(song) }
        }
    }

    private inner class CardHolder(private val binding: ItemYtmCardRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: YtMusicRow.Card) {
            val card = row.card
            binding.title.text = card.title
            binding.subtitle.text = card.subtitle
            binding.thumbnail.load(card.thumbnailUrl) {
                crossfade(false)
                placeholder(R.drawable.bg_cover_placeholder)
                error(R.drawable.bg_cover_placeholder)
            }
            binding.cardRow.setOnClickListener { onCardClick(card) }
        }
    }

    private inner class DownloadedHolder(private val binding: ItemYtmSongRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        private var coverJob: Job? = null
        private var boundKey: Long = Long.MIN_VALUE

        fun bind(row: YtMusicRow.Downloaded) {
            val item = row.item
            binding.title.text = item.title
            binding.subtitle.text = item.artist.ifBlank {
                binding.root.context.getString(R.string.unknown_artist)
            }
            binding.duration.text = if (item.durationSeconds > 0) {
                formatDuration(item.durationSeconds * 1000)
            } else {
                ""
            }

            val key = item.mediaId ?: item.filePath.hashCode().toLong()
            boundKey = key
            coverJob?.cancel()
            binding.thumbnail.setImageDrawable(null)
            val artScope = scope
            val loader = albumArtLoader
            if (artScope != null && loader != null) {
                coverJob = artScope.launch {
                    val bitmap = loader.load(
                        mediaId = key,
                        contentUri = item.contentUri
                            ?: YouTubePlayback.savedUri(item.filePath).toString(),
                        thumbnailUrl = null,
                    )
                    if (boundKey != key) return@launch
                    if (bitmap != null) {
                        binding.thumbnail.setImageBitmap(bitmap)
                    } else if (!item.thumbnailUrl.isNullOrEmpty()) {
                        binding.thumbnail.load(item.thumbnailUrl) {
                            crossfade(false)
                            placeholder(R.drawable.bg_cover_placeholder)
                            error(R.drawable.bg_cover_placeholder)
                        }
                    } else {
                        binding.thumbnail.setImageResource(R.drawable.bg_cover_placeholder)
                    }
                }
            } else if (!item.thumbnailUrl.isNullOrEmpty()) {
                binding.thumbnail.load(item.thumbnailUrl) {
                    crossfade(false)
                    placeholder(R.drawable.bg_cover_placeholder)
                    error(R.drawable.bg_cover_placeholder)
                }
            } else {
                binding.thumbnail.setImageResource(R.drawable.bg_cover_placeholder)
            }

            binding.resolving.visibility = View.GONE
            binding.addToQueue.visibility = View.VISIBLE
            binding.addToQueue.setOnClickListener { onDownloadedQueue(item) }
            binding.download.visibility = View.GONE
            binding.row.setOnClickListener { onDownloadedClick(item) }
        }

        fun recycle() {
            coverJob?.cancel()
            coverJob = null
        }
    }

    private inner class DetailHeaderHolder(private val binding: ItemYtmDetailHeaderBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(row: YtMusicRow.DetailHeader) {
            binding.detailTitle.text = row.title
            binding.detailSubtitle.text = row.subtitle
            binding.detailCover.load(row.thumbnailUrl) {
                crossfade(false)
                placeholder(R.drawable.bg_cover_placeholder)
                error(R.drawable.bg_cover_placeholder)
            }
            binding.playAllButton.visibility = if (row.playable) View.VISIBLE else View.GONE
            binding.playAllButton.setOnClickListener { onPlayAll() }
        }
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_CAROUSEL = 1
        const val TYPE_SONG = 2
        const val TYPE_CARD = 3
        const val TYPE_DOWNLOADED = 4
        const val TYPE_DETAIL_HEADER = 5
    }
}
