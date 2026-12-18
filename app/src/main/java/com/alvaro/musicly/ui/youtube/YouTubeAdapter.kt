package com.alvaro.musicly.ui.youtube

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.alvaro.musicly.R
import com.alvaro.musicly.data.youtube.YouTubeVideo
import com.alvaro.musicly.databinding.ItemYoutubeResultBinding
import com.alvaro.musicly.util.formatDuration

class YouTubeAdapter(
    private val onClick: (YouTubeVideo) -> Unit,
    private val onDownloadClick: (YouTubeVideo) -> Unit,
    private val onQueueClick: (YouTubeVideo) -> Unit,
) : ListAdapter<YouTubeVideo, YouTubeAdapter.ViewHolder>(Diff) {

    private var resolvingVideoId: String? = null

    fun setResolving(videoId: String?) {
        val previous = resolvingVideoId
        resolvingVideoId = videoId
        previous?.let { id -> indexOf(id)?.let(::notifyItemChanged) }
        videoId?.let { id -> indexOf(id)?.let(::notifyItemChanged) }
    }

    private fun indexOf(videoId: String): Int? {
        for (index in 0 until itemCount) {
            if (getItem(index).videoId == videoId) return index
        }
        return null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemYoutubeResultBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemYoutubeResultBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(video: YouTubeVideo) {
            val resolving = video.videoId == resolvingVideoId
            binding.title.text = video.title
            binding.uploader.text = video.uploader.ifBlank {
                binding.root.context.getString(R.string.unknown_artist)
            }
            binding.duration.text = if (video.durationSeconds > 0) {
                formatDuration(video.durationSeconds * 1000)
            } else {
                ""
            }
            binding.thumbnail.load(video.thumbnailUrl) {
                crossfade(false)
                placeholder(R.drawable.bg_cover_placeholder)
                error(R.drawable.bg_cover_placeholder)
            }
            binding.resolving.visibility = if (resolving) View.VISIBLE else View.GONE
            binding.row.alpha = if (resolving) 0.6f else 1f
            binding.row.isEnabled = !resolving
            binding.row.setOnClickListener { if (!resolving) onClick(video) }
            binding.download.isEnabled = !resolving
            binding.download.setOnClickListener { if (!resolving) onDownloadClick(video) }
            binding.addToQueue.isEnabled = !resolving
            binding.addToQueue.setOnClickListener { if (!resolving) onQueueClick(video) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<YouTubeVideo>() {
        override fun areItemsTheSame(oldItem: YouTubeVideo, newItem: YouTubeVideo) =
            oldItem.videoId == newItem.videoId

        override fun areContentsTheSame(oldItem: YouTubeVideo, newItem: YouTubeVideo) =
            oldItem == newItem
    }
}
