package com.acd212.musicly.ui.library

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
import com.acd212.musicly.databinding.ItemSongBinding
import com.acd212.musicly.util.formatDuration
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class SongAdapter(
    private val scope: CoroutineScope,
    private val albumArtLoader: AlbumArtLoader,
    private val onClick: (Song) -> Unit,
    private val onFavoriteClick: (Song) -> Unit,
    private val onMoreClick: (Song, View) -> Unit,
) : ListAdapter<SongListItem, SongAdapter.SongViewHolder>(Diff) {

    private var currentMediaKey: String? = null
    private var isPlaying: Boolean = false
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty

    /** Actualiza el atenuado/indicador de pistas remotas sin cambiar el orden. */
    fun setRemoteStatus(status: RemoteStatus) {
        if (remoteStatus == status) return
        remoteStatus = status
        notifyItemRangeChanged(0, itemCount)
    }

    /** Marca la canción actual del reproductor (marco + icono de reproducción/pausa). */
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
        // Evita que el indicador desaparezca al refrescar la biblioteca.
        currentMediaKey?.let { key -> positionOf(key)?.let(::notifyItemChanged) }
    }

    private fun positionOf(mediaKey: String): Int? =
        currentList.indexOfFirst { it.song.mediaId.toString() == mediaKey }.takeIf { it >= 0 }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SongViewHolder {
        val binding = ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return SongViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SongViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: SongViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    inner class SongViewHolder(
        private val binding: ItemSongBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var coverJob: Job? = null
        private var boundMediaId: Long = -1

        fun bind(item: SongListItem) {
            val song = item.song
            boundMediaId = song.mediaId
            val isCurrent = song.mediaId.toString() == currentMediaKey
            // isSelected activa el marco del selector y expone el estado "seleccionado" a TalkBack.
            binding.root.isSelected = isCurrent
            binding.songCurrent.visibility = if (isCurrent) View.VISIBLE else View.GONE
            if (isCurrent) {
                binding.songCurrent.setImageResource(
                    if (isPlaying) R.drawable.ic_equalizer else R.drawable.ic_play,
                )
                binding.songCurrent.contentDescription = binding.root.context.getString(
                    if (isPlaying) R.string.playing else R.string.paused,
                )
            } else {
                binding.songCurrent.contentDescription = null
            }
            val titleColor = MaterialColors.getColor(
                binding.root,
                if (isCurrent) com.google.android.material.R.attr.colorOnSecondaryContainer
                else com.google.android.material.R.attr.colorOnSurface,
            )
            val secondaryColor = MaterialColors.getColor(
                binding.root,
                if (isCurrent) com.google.android.material.R.attr.colorOnSecondaryContainer
                else com.google.android.material.R.attr.colorOnSurfaceVariant,
            )
            val reason = remoteStatus.reasonFor(song)
            val unavailable = reason != null
            binding.root.alpha = if (unavailable) 0.45f else 1f
            binding.songTitle.text = song.title
            binding.songTitle.setTextColor(titleColor)
            binding.songSubtitle.text = buildString {
                append(song.artist).append(" · ").append(song.album)
                if (reason != null) {
                    append(" · ").append(binding.root.context.getString(reason.messageRes))
                }
            }
            binding.songSubtitle.setTextColor(secondaryColor)
            val showCloud = song.showCloudIcon || unavailable
            binding.songCloud.visibility = if (showCloud) View.VISIBLE else View.GONE
            if (showCloud) {
                binding.songCloud.setImageResource(
                    if (unavailable) R.drawable.ic_cloud_off else R.drawable.ic_cloud,
                )
                binding.songCloud.contentDescription = reason?.let {
                    binding.root.context.getString(it.messageRes)
                } ?: binding.root.context.getString(R.string.cloud_item_streaming_badge)
            }
            binding.songDuration.text = formatDuration(song.durationMs)
            binding.songDuration.setTextColor(secondaryColor)
            binding.songMore.imageTintList = android.content.res.ColorStateList.valueOf(secondaryColor)
            binding.songFavorite.alpha = if (unavailable) 0.5f else 1f
            binding.songFavorite.setImageResource(
                if (item.isFavorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border,
            )
            binding.songFavorite.contentDescription = binding.root.context.getString(
                if (item.isFavorite) R.string.remove_favorite else R.string.add_favorite,
            )
            binding.root.setOnClickListener { onClick(song) }
            binding.songFavorite.setOnClickListener { onFavoriteClick(song) }
            binding.songMore.setOnClickListener { anchor -> onMoreClick(song, anchor) }

            binding.songCover.setImageDrawable(null)
            binding.songCover.visibility = View.GONE
            binding.songCoverFallback.visibility = View.VISIBLE
            coverJob?.cancel()
            coverJob = scope.launch {
                val bitmap = albumArtLoader.load(song)
                if (boundMediaId == song.mediaId) {
                    if (bitmap != null) {
                        binding.songCover.setImageBitmap(bitmap)
                        binding.songCover.visibility = View.VISIBLE
                        binding.songCoverFallback.visibility = View.GONE
                    } else {
                        binding.songCover.visibility = View.GONE
                        binding.songCoverFallback.visibility = View.VISIBLE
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
