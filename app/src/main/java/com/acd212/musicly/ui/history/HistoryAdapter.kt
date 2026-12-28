package com.acd212.musicly.ui.history

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.acd212.musicly.data.cloud.RemoteStatus
import com.acd212.musicly.data.local.HistoryEntry
import com.acd212.musicly.data.local.Song
import com.acd212.musicly.databinding.ItemHistoryBinding

class HistoryAdapter(
    private val onPlay: (Song) -> Unit,
) : ListAdapter<HistoryEntry, HistoryAdapter.ViewHolder>(Diff) {

    private var remoteStatus: RemoteStatus = RemoteStatus.Empty

    fun setRemoteStatus(status: RemoteStatus) {
        if (remoteStatus == status) return
        remoteStatus = status
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistoryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding, onPlay)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), remoteStatus)
    }

    class ViewHolder(
        private val binding: ItemHistoryBinding,
        private val onPlay: (Song) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: HistoryEntry, remoteStatus: RemoteStatus) {
            val context = binding.root.context
            val reason = remoteStatus.reasonFor(entry.song)
            binding.title.text = entry.song.title
            binding.artist.text = if (reason != null) {
                "${entry.song.artist} · ${context.getString(reason.messageRes)}"
            } else {
                entry.song.artist
            }
            binding.playCount.text = context.resources.getQuantityString(
                com.acd212.musicly.R.plurals.history_play_count,
                entry.playCount,
                entry.playCount,
            )
            binding.lastPlayed.text = DateUtils.formatDateTime(
                context,
                entry.lastPlayedAt,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or
                    DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_ABBREV_RELATIVE,
            )
            val showCloud = entry.song.isCloudStreaming || entry.song.showCloudIcon
            binding.historyCloud.visibility =
                if (showCloud) android.view.View.VISIBLE else android.view.View.GONE
            if (showCloud) {
                binding.historyCloud.setImageResource(
                    if (reason != null) {
                        com.acd212.musicly.R.drawable.ic_cloud_off
                    } else {
                        com.acd212.musicly.R.drawable.ic_cloud
                    },
                )
                binding.historyCloud.contentDescription = reason?.let {
                    context.getString(it.messageRes)
                } ?: context.getString(com.acd212.musicly.R.string.cloud_item_streaming_badge)
            }
            binding.root.alpha = if (reason != null) 0.4f else 1f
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
