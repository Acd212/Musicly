package com.alvaro.musicly.ui.playlists

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.R
import com.alvaro.musicly.data.cloud.RemoteStatus
import com.alvaro.musicly.data.local.PlaylistEntry
import com.alvaro.musicly.databinding.ItemPlaylistSongBinding
import com.alvaro.musicly.util.formatDuration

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
        notifyDataSetChanged()
    }

    fun submit(newItems: List<PlaylistEntry>) {
        if (items == newItems) return
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    /** Marca la entrada actual. Local: id; YouTube: `yt:<videoId>`. */
    fun setNowPlaying(mediaKey: String?, isPlaying: Boolean) {
        if (currentMediaKey == mediaKey && this.isPlaying == isPlaying) return
        currentMediaKey = mediaKey
        this.isPlaying = isPlaying
        notifyDataSetChanged()
    }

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

        fun bind(entry: PlaylistEntry) {
            val context = binding.root.context
            val isCurrent = mediaKey(entry) == currentMediaKey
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
            var reason: com.alvaro.musicly.data.cloud.UnavailableReason? = null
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
                        com.alvaro.musicly.data.cloud.UnavailableReason.OFFLINE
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
