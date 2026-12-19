package com.alvaro.musicly.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.data.metadata.AlbumArtLoader
import com.alvaro.musicly.databinding.ItemGroupBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class GroupAdapter(
    private val scope: CoroutineScope,
    private val albumArtLoader: AlbumArtLoader,
    private val onClick: (GroupEntry) -> Unit,
) : ListAdapter<GroupEntry, GroupAdapter.ViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemGroupBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding, onClick, scope, albumArtLoader)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.recycle()
        super.onViewRecycled(holder)
    }

    class ViewHolder(
        private val binding: ItemGroupBinding,
        private val onClick: (GroupEntry) -> Unit,
        private val scope: CoroutineScope,
        private val albumArtLoader: AlbumArtLoader,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var coverJob: Job? = null
        private var boundKey: String? = null

        fun bind(entry: GroupEntry) {
            boundKey = entry.key
            binding.groupIcon.setImageResource(entry.iconRes)
            binding.groupIcon.visibility = View.VISIBLE
            binding.groupCover.setImageDrawable(null)
            binding.groupCover.visibility = View.GONE
            binding.groupTitle.text = entry.title
            binding.groupSubtitle.text = entry.subtitle
            binding.groupSubtitle.visibility =
                if (entry.subtitle.isBlank()) View.GONE else View.VISIBLE
            binding.groupCount.text = entry.count.toString()
            binding.groupCloud.visibility = if (entry.hasCloud) View.VISIBLE else View.GONE
            binding.root.setOnClickListener { onClick(entry) }

            coverJob?.cancel()
            val coverSong = entry.coverSong ?: return
            coverJob = scope.launch {
                val bitmap = albumArtLoader.load(coverSong)
                if (boundKey == entry.key && bitmap != null) {
                    binding.groupCover.setImageBitmap(bitmap)
                    binding.groupCover.visibility = View.VISIBLE
                    binding.groupIcon.visibility = View.GONE
                }
            }
        }

        fun recycle() {
            coverJob?.cancel()
            coverJob = null
            boundKey = null
        }
    }

    private object Diff : DiffUtil.ItemCallback<GroupEntry>() {
        override fun areItemsTheSame(oldItem: GroupEntry, newItem: GroupEntry) =
            oldItem.key == newItem.key && oldItem.iconRes == newItem.iconRes

        override fun areContentsTheSame(oldItem: GroupEntry, newItem: GroupEntry) =
            oldItem == newItem
    }
}
