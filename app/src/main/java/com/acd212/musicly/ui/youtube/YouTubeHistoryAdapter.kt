package com.acd212.musicly.ui.youtube

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.acd212.musicly.R
import com.acd212.musicly.data.local.YouTubeHistoryEntry
import com.acd212.musicly.databinding.ItemYoutubeHistoryBinding

/** Filas del historial de YouTube: miniatura, título, canal, contador y fecha. */
class YouTubeHistoryAdapter(
    private val onPlay: (YouTubeHistoryEntry) -> Unit,
    private val onRemove: (YouTubeHistoryEntry) -> Unit,
) : ListAdapter<YouTubeHistoryEntry, YouTubeHistoryAdapter.ViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemYoutubeHistoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding, onPlay, onRemove)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val binding: ItemYoutubeHistoryBinding,
        private val onPlay: (YouTubeHistoryEntry) -> Unit,
        private val onRemove: (YouTubeHistoryEntry) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: YouTubeHistoryEntry) {
            val context = binding.root.context
            binding.thumbnail.load(entry.thumbnailUrl) {
                crossfade(false)
                placeholder(R.drawable.bg_cover_placeholder)
                error(R.drawable.bg_cover_placeholder)
            }
            binding.title.text = entry.title
            binding.artist.text = entry.artist
            binding.playCount.text = context.resources.getQuantityString(
                R.plurals.youtube_history_play_count,
                entry.playCount,
                entry.playCount,
            )
            binding.lastPlayed.text = DateUtils.formatDateTime(
                context,
                entry.lastPlayedAt,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or
                    DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_ABBREV_RELATIVE,
            )
            binding.removeItem.contentDescription = context.getString(
                R.string.youtube_history_remove_item,
                entry.title,
            )
            binding.removeItem.setOnClickListener { onRemove(entry) }
            binding.root.setOnClickListener { onPlay(entry) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<YouTubeHistoryEntry>() {
        override fun areItemsTheSame(oldItem: YouTubeHistoryEntry, newItem: YouTubeHistoryEntry) =
            oldItem.videoId == newItem.videoId

        override fun areContentsTheSame(
            oldItem: YouTubeHistoryEntry,
            newItem: YouTubeHistoryEntry,
        ) = oldItem == newItem
    }
}
