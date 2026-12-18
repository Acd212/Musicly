package com.alvaro.musicly.ui.playlists

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.PlaylistSummary
import com.alvaro.musicly.databinding.ItemPlaylistBinding

class PlaylistAdapter(
    private val onClick: (PlaylistSummary) -> Unit,
    private val onMore: (PlaylistSummary, android.view.View) -> Unit,
) : ListAdapter<PlaylistSummary, PlaylistAdapter.PlaylistViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlaylistViewHolder {
        val binding = ItemPlaylistBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PlaylistViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PlaylistViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PlaylistViewHolder(
        private val binding: ItemPlaylistBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(summary: PlaylistSummary) {
            binding.playlistName.text = summary.playlist.name
            binding.playlistCount.text = binding.root.context.resources.getQuantityString(
                R.plurals.songs_count,
                summary.songCount,
                summary.songCount,
            )
            binding.root.setOnClickListener { onClick(summary) }
            binding.playlistMore.setOnClickListener { onMore(summary, it) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<PlaylistSummary>() {
        override fun areItemsTheSame(oldItem: PlaylistSummary, newItem: PlaylistSummary) =
            oldItem.playlist.id == newItem.playlist.id

        override fun areContentsTheSame(oldItem: PlaylistSummary, newItem: PlaylistSummary) =
            oldItem == newItem
    }
}
