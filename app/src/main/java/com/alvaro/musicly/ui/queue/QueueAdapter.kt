package com.alvaro.musicly.ui.queue

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.alvaro.musicly.databinding.ItemQueueBinding

data class QueueEntry(
    val index: Int,
    val mediaKey: String,
    val mediaId: Long?,
    val isYouTube: Boolean,
    val videoId: String?,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
)

class QueueAdapter(
    private val onPlay: (QueueEntry) -> Unit,
    private val onRemove: (Int) -> Unit,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit,
    private val onDownload: (QueueEntry) -> Unit,
) : RecyclerView.Adapter<QueueAdapter.QueueViewHolder>() {

    private var items: List<QueueEntry> = emptyList()
    private var currentIndex: Int? = null
    private var isPlaying: Boolean = false

    fun submit(newItems: List<QueueEntry>) {
        items = newItems
        notifyDataSetChanged()
    }

    /** Marca el elemento que está sonando (por índice real) y si está en reproducción. */
    fun setNowPlaying(index: Int?, isPlaying: Boolean) {
        if (currentIndex == index && this.isPlaying == isPlaying) return
        currentIndex = index
        this.isPlaying = isPlaying
        notifyDataSetChanged()
    }

    fun move(from: Int, to: Int) {
        val mutable = items.toMutableList()
        if (from !in mutable.indices || to !in mutable.indices) return
        mutable.add(to, mutable.removeAt(from))
        items = mutable
        notifyItemMoved(from, to)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QueueViewHolder {
        val binding = ItemQueueBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return QueueViewHolder(binding)
    }

    override fun onBindViewHolder(holder: QueueViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class QueueViewHolder(
        private val binding: ItemQueueBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: QueueEntry) {
            val context = binding.root.context
            val isCurrent = entry.index == currentIndex
            // Los manuales ya reproducidos se ven atenuados, pero siguen en la cola.
            val played = currentIndex != null && entry.index < currentIndex!!
            binding.root.alpha = if (played) 0.5f else 1f
            binding.root.setOnClickListener { onPlay(entry) }
            binding.queueCurrent.visibility =
                if (isCurrent) android.view.View.VISIBLE else android.view.View.GONE
            if (isCurrent) {
                binding.queueCurrent.setImageResource(
                    if (isPlaying) com.alvaro.musicly.R.drawable.ic_equalizer
                    else com.alvaro.musicly.R.drawable.ic_play,
                )
                binding.queueCurrent.contentDescription = context.getString(
                    if (isPlaying) com.alvaro.musicly.R.string.playing
                    else com.alvaro.musicly.R.string.paused,
                )
            } else {
                binding.queueCurrent.contentDescription = null
            }
            binding.queueTitle.text = entry.title
            binding.queueArtist.text = entry.artist
            binding.queueDownload.visibility =
                if (entry.isYouTube) android.view.View.VISIBLE else android.view.View.GONE
            binding.queueDownload.contentDescription =
                context.getString(com.alvaro.musicly.R.string.download)
            binding.queueDownload.setOnClickListener { onDownload(entry) }
            // La canción actual queda fija: no se arrastra ni se quita.
            val editable = if (isCurrent) android.view.View.GONE else android.view.View.VISIBLE
            binding.queueDrag.visibility = editable
            binding.queueRemove.visibility = editable
            binding.queueRemove.contentDescription =
                binding.root.context.getString(com.alvaro.musicly.R.string.remove_from_queue)
            binding.queueRemove.setOnClickListener { onRemove(entry.index) }
            binding.queueDrag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onStartDrag(this)
                false
            }
        }
    }
}
