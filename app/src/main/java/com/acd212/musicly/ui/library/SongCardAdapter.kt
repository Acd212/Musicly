package com.acd212.musicly.ui.library

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.acd212.musicly.R
import com.acd212.musicly.data.cloud.RemoteStatus
import com.acd212.musicly.data.local.Song
import com.acd212.musicly.data.metadata.AlbumArtLoader
import com.acd212.musicly.databinding.ItemSongCardBinding
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Vista de biblioteca en tarjetas (cuadrícula de 2 columnas con carátula grande). */
class SongCardAdapter(
    private val scope: CoroutineScope,
    private val albumArtLoader: AlbumArtLoader,
    private val onClick: (Song) -> Unit,
    private val onFavoriteClick: (Song) -> Unit,
    private val onMoreClick: (Song, View) -> Unit,
) : ListAdapter<SongListItem, SongCardAdapter.CardViewHolder>(Diff) {

    private var currentMediaKey: String? = null
    private var isPlaying: Boolean = false
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty

    fun setRemoteStatus(status: RemoteStatus) {
        if (remoteStatus == status) return
        remoteStatus = status
        notifyItemRangeChanged(0, itemCount)
    }

    fun setNowPlaying(mediaKey: String?, isPlaying: Boolean) {
        if (currentMediaKey == mediaKey && this.isPlaying == isPlaying) return
        val previous = currentMediaKey
        currentMediaKey = mediaKey
        this.isPlaying = isPlaying
        previous?.let(::positionOf)?.let(::notifyItemChanged)
        mediaKey?.let(::positionOf)?.let(::notifyItemChanged)
    }

    override fun submitList(list: List<SongListItem>?) {
        super.submitList(list)
        currentMediaKey?.let { key -> positionOf(key)?.let(::notifyItemChanged) }
    }

    private fun positionOf(mediaKey: String): Int? =
        currentList.indexOfFirst { it.song.mediaId.toString() == mediaKey }.takeIf { it >= 0 }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardViewHolder {
        val binding = ItemSongCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return CardViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CardViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: CardViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    inner class CardViewHolder(
        private val binding: ItemSongCardBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var coverJob: Job? = null
        private var boundMediaId: Long = -1

        fun bind(item: SongListItem) {
            val song = item.song
            val context = binding.root.context
            boundMediaId = song.mediaId
            val isCurrent = song.mediaId.toString() == currentMediaKey
            binding.cardCurrent.visibility = if (isCurrent) View.VISIBLE else View.GONE
            if (isCurrent) {
                binding.cardCurrent.setImageResource(
                    if (isPlaying) R.drawable.ic_equalizer else R.drawable.ic_play,
                )
                binding.cardCurrent.contentDescription = context.getString(
                    if (isPlaying) R.string.playing else R.string.paused,
                )
            } else {
                binding.cardCurrent.contentDescription = null
            }
            binding.songCard.strokeColor = MaterialColors.getColor(
                binding.songCard,
                if (isCurrent) {
                    com.google.android.material.R.attr.colorPrimary
                } else {
                    com.google.android.material.R.attr.colorOutline
                },
            )
            val reason = remoteStatus.reasonFor(song)
            val unavailable = reason != null
            binding.root.alpha = if (unavailable) 0.45f else 1f
            binding.titleCard.text = song.title
            binding.titleCard.setTextColor(
                MaterialColors.getColor(
                    binding.titleCard,
                    if (isCurrent) {
                        com.google.android.material.R.attr.colorPrimary
                    } else {
                        com.google.android.material.R.attr.colorOnSurface
                    },
                ),
            )
            binding.artistCard.text = if (reason != null) {
                "${song.artist} · ${context.getString(reason.messageRes)}"
            } else {
                song.artist
            }
            val showCloud = song.showCloudIcon || unavailable
            binding.cardCloud.visibility = if (showCloud) View.VISIBLE else View.GONE
            if (showCloud) {
                binding.cardCloud.setImageResource(
                    if (unavailable) R.drawable.ic_cloud_off else R.drawable.ic_cloud,
                )
                binding.cardCloud.contentDescription = reason?.let {
                    context.getString(it.messageRes)
                } ?: context.getString(R.string.cloud_item_streaming_badge)
            }
            binding.favoriteCard.setImageResource(
                if (item.isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border,
            )
            binding.favoriteCard.contentDescription = context.getString(
                if (item.isFavorite) R.string.remove_favorite else R.string.add_favorite,
            )
            binding.root.setOnClickListener { onClick(song) }
            binding.root.setOnLongClickListener {
                onMoreClick(song, binding.root)
                true
            }
            binding.favoriteCard.setOnClickListener { onFavoriteClick(song) }

            binding.coverCard.setImageDrawable(null)
            binding.coverCard.visibility = View.GONE
            binding.coverFallbackCard.visibility = View.VISIBLE
            coverJob?.cancel()
            coverJob = scope.launch {
                val bitmap = albumArtLoader.load(song)
                if (boundMediaId == song.mediaId) {
                    if (bitmap != null) {
                        binding.coverCard.setImageBitmap(bitmap)
                        binding.coverCard.visibility = View.VISIBLE
                        binding.coverFallbackCard.visibility = View.GONE
                    } else {
                        binding.coverCard.visibility = View.GONE
                        binding.coverFallbackCard.visibility = View.VISIBLE
                    }
                }
            }
        }

        fun recycle() {
            coverJob?.cancel()
            coverJob = null
            boundMediaId = -1
        }
    }

    private object Diff : DiffUtil.ItemCallback<SongListItem>() {
        override fun areItemsTheSame(oldItem: SongListItem, newItem: SongListItem) =
            oldItem.song.mediaId == newItem.song.mediaId

        override fun areContentsTheSame(oldItem: SongListItem, newItem: SongListItem) =
            oldItem == newItem
    }
}
