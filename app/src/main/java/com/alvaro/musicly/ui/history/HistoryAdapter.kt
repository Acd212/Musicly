package com.alvaro.musicly.ui.history

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.data.local.HistoryEntry
import com.alvaro.musicly.data.local.Song
import com.alvaro.musicly.databinding.ItemHistoryBinding

class HistoryAdapter(
    private val onPlay: (Song) -> Unit,
) : ListAdapter<HistoryEntry, HistoryAdapter.ViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding, onPlay)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val binding: ItemHistoryBinding,
        private val onPlay: (Song) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: HistoryEntry) {
            val context = binding.root.context
            binding.title.text = entry.song.title
            binding.artist.text = entry.song.artist
            binding.playCount.text = context.resources.getQuantityString(
                com.alvaro.musicly.R.plurals.history_play_count,
                entry.playCount,
                entry.playCount,
            )
            binding.lastPlayed.text = DateUtils.formatDateTime(
                context,
                entry.lastPlayedAt,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or
                    DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_ABBREV_RELATIVE,
            )
            binding.root.setOnClickListener { onPlay(entry.song) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<HistoryEntry>() {
        override fun areItemsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry) =
            oldItem.song.mediaId == newItem.song.mediaId

        override fun areContentsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry) =
            oldItem == newItem
    }
}
