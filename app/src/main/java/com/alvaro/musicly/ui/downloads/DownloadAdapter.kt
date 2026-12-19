package com.alvaro.musicly.ui.downloads

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.alvaro.musicly.R
import com.alvaro.musicly.data.download.DownloadItem
import com.alvaro.musicly.data.download.DownloadStatus
import com.alvaro.musicly.data.download.DownloadStatusFormatter
import com.alvaro.musicly.data.download.isActive
import com.alvaro.musicly.databinding.ItemDownloadBinding

class DownloadAdapter(
    private val onAction: (DownloadItem) -> Unit,
    private val onPause: (DownloadItem) -> Unit,
) : ListAdapter<DownloadItem, DownloadAdapter.ViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemDownloadBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding, onAction, onPause)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        private val binding: ItemDownloadBinding,
        private val onAction: (DownloadItem) -> Unit,
        private val onPause: (DownloadItem) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DownloadItem) {
            val context = binding.root.context
            binding.title.text = item.title
            binding.uploader.text = item.uploader
            binding.status.text = DownloadStatusFormatter.format(context, item)
            binding.thumbnail.load(item.thumbnailUrl) {
                crossfade(false)
                placeholder(R.drawable.bg_cover_placeholder)
                error(R.drawable.bg_cover_placeholder)
            }

            val active = item.status.isActive()
            binding.progress.visibility = if (active) View.VISIBLE else View.GONE
            binding.progress.progress = item.progress

            val (icon, description) = when {
                active -> R.drawable.ic_close to context.getString(R.string.cancel_download)
                item.status == DownloadStatus.PAUSED ->
                    R.drawable.ic_play to context.getString(R.string.resume_download)
                item.status == DownloadStatus.FAILED || item.status == DownloadStatus.CANCELLED ->
                    R.drawable.ic_refresh to context.getString(R.string.retry_download)
                else -> R.drawable.ic_delete to context.getString(R.string.remove_download)
            }
            binding.action.setImageResource(icon)
            binding.action.contentDescription = description
            binding.action.setOnClickListener { onAction(item) }

            val canPause = item.status == DownloadStatus.PENDING ||
                item.status == DownloadStatus.DOWNLOADING ||
                item.status == DownloadStatus.CONVERTING ||
                item.status == DownloadStatus.TAGGING
            binding.pause.visibility = if (canPause) View.VISIBLE else View.GONE
            binding.pause.contentDescription = context.getString(R.string.pause_download)
            binding.pause.setOnClickListener { onPause(item) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<DownloadItem>() {
        override fun areItemsTheSame(oldItem: DownloadItem, newItem: DownloadItem) =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: DownloadItem, newItem: DownloadItem) =
            oldItem == newItem
    }
}
