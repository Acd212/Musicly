package com.acd212.musicly.ui.playlists

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.acd212.musicly.R
import com.acd212.musicly.data.cloud.RemoteStatus
import com.acd212.musicly.data.local.PlaylistEntry
import com.acd212.musicly.databinding.ItemPlaylistSongBinding
import com.acd212.musicly.util.formatDuration

/**
 * Lista unificada del detalle de una lista: canciones locales y vídeos de
 * YouTube en un único orden reordenable.
 */
class PlaylistEntryAdapter(
    private val onClick: (PlaylistEntry) -> Unit,
    private val onRemove: (PlaylistEntry) -> Unit,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
) : RecyclerView.Adapter<PlaylistEntryAdapter.ViewHolder>() {

    private val items = mutableListOf<PlaylistEntry>()
    private var currentMediaKey: String? = null
    private var isPlaying: Boolean = false
    private var remoteStatus: RemoteStatus = RemoteStatus.Empty

    fun setRemoteStatus(status: RemoteStatus) {
        if (remoteStatus == status) return
        remoteStatus = status
        notifyItemRangeChanged(0, itemCount)
    }

    fun submit(newItems: List<PlaylistEntry>) {
        if (items == newItems) return
        val oldItems = items.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size

            override fun getNewListSize(): Int = newItems.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                mediaKey(oldItems[oldItemPosition]) == mediaKey(newItems[newItemPosition])

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldItems[oldItemPosition] == newItems[newItemPosition]
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    /** Marca la entrada actual. Local: id; YouTube: `yt:<videoId>`. */
    fun setNowPlaying(mediaKey: String?, isPlaying: Boolean) {
        if (currentMediaKey == mediaKey && this.isPlaying == isPlaying) return
        val previousKey = currentMediaKey
        val wasPlaying = this.isPlaying
        currentMediaKey = mediaKey
        this.isPlaying = isPlaying
        if (angleKey(previousKey) != angleKey(mediaKey) || wasPlaying != isPlaying) {
            items.forEachIndexed { index, entry ->
                val key = mediaKey(entry)
                if (key == previousKey || key == mediaKey) {
                    notifyItemChanged(index, PAYLOAD_NOW_PLAYING)
                }
            }
        }
    }

    override fun onBindViewHolder(
        holder: ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_NOW_PLAYING }) {
            holder.bindNowPlaying(items.getOrNull(position))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    companion object {
        private const val PAYLOAD_NOW_PLAYING = "now_playing"
    }

    private fun angleKey(key: String?): String? = key

    private fun mediaKey(entry: PlaylistEntry): String = when (entry) {
        is PlaylistEntry.Local -> entry.song.mediaId.toString()
        is PlaylistEntry.YouTube -> "yt:${entry.item.videoId}"
    }

    fun move(from: Int, to: Int): Boolean {
        if (from !in items.indices || to !in items.indices || from == to) return false
        items.add(to, items.removeAt(from))
        notifyItemMoved(from, to)
        return true
    }

    fun entries(): List<PlaylistEntry> = items.toList()

    fun currentSongIds(): Set<Long> =
        items.mapNotNullTo(hashSetOf()) { (it as? PlaylistEntry.Local)?.song?.mediaId }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPlaylistSongBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class ViewHolder(
        private val binding: ItemPlaylistSongBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bindNowPlaying(entry: PlaylistEntry?) {
            val context = binding.root.context
            val isCurrent = entry != null && mediaKey(entry) == currentMediaKey
            binding.songCurrent.visibility = if (isCurrent) android.view.View.VISIBLE else android.view.View.GONE
            if (isCurrent) {
                binding.songCurrent.setImageResource(
                    if (isPlaying) R.drawable.ic_equalizer else R.drawable.ic_play,
                )
                binding.songCurrent.contentDescription = context.getString(
                    if (isPlaying) R.string.playing else R.string.paused,
                )
            } else {
                binding.songCurrent.contentDescription = null
            }
        }

        fun bind(entry: PlaylistEntry) {
            val context = binding.root.context
            bindNowPlaying(entry)
            var reason: com.acd212.musicly.data.cloud.UnavailableReason? = null
            when (entry) {
                is PlaylistEntry.Local -> {
                    val song = entry.song
                    reason = remoteStatus.reasonFor(song)
                    binding.songTitle.text = song.title
                    binding.songSubtitle.text = buildString {
                        append("${song.artist} · ${song.album}")
                        reason?.let { append(" · ").append(context.getString(it.messageRes)) }
                    }
                    binding.songDuration.text = formatDuration(song.durationMs)
                    val showCloud = song.isCloudStreaming || song.showCloudIcon
                    binding.songCloud.visibility =
                        if (showCloud) android.view.View.VISIBLE else android.view.View.GONE
                    if (showCloud) {
                        binding.songCloud.setImageResource(
                            if (reason != null) R.drawable.ic_cloud_off else R.drawable.ic_cloud,
                        )
                        binding.songCloud.contentDescription = reason?.let {
                            context.getString(it.messageRes)
                        } ?: context.getString(R.string.cloud_item_streaming_badge)
                    }
                }
                is PlaylistEntry.YouTube -> {
                    val item = entry.item
                    reason = if (remoteStatus.online) {
                        null
                    } else {
                        com.acd212.musicly.data.cloud.UnavailableReason.OFFLINE
                    }
                    binding.songTitle.text = item.title
                    binding.songSubtitle.text = buildString {
                        append(
                            context.getString(
                                R.string.playlist_youtube_subtitle,
                                item.uploader.ifBlank { context.getString(R.string.youtube_title) },
                            ),
                        )
                        reason?.let { append(" · ").append(context.getString(it.messageRes)) }
                    }
                    binding.songDuration.text = if (item.durationSeconds > 0) {
                        formatDuration(item.durationSeconds * 1000)
                    } else {
                        ""
                    }
                    binding.songCloud.visibility = android.view.View.GONE
                }
            }
            binding.root.alpha = if (reason != null) 0.4f else 1f
            binding.songDrag.visibility = android.view.View.VISIBLE
            binding.songRemove.setOnClickListener { onRemove(entry) }
            binding.root.setOnClickListener { onClick(entry) }
            binding.songDrag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onStartDrag(this)
                false
            }
        }
    }
}
