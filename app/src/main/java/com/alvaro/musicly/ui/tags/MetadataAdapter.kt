package com.alvaro.musicly.ui.tags

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.alvaro.musicly.R
import com.alvaro.musicly.data.metadata.MetadataCandidate
import com.alvaro.musicly.databinding.ItemMetadataResultBinding

class MetadataAdapter(
    private val onClick: (MetadataCandidate) -> Unit,
) : ListAdapter<MetadataCandidate, MetadataAdapter.CandidateViewHolder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CandidateViewHolder {
        val binding = ItemMetadataResultBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return CandidateViewHolder(binding, onClick)
    }

    override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class CandidateViewHolder(
        private val binding: ItemMetadataResultBinding,
        private val onClick: (MetadataCandidate) -> Unit,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(candidate: MetadataCandidate) {
            val context = binding.root.context
            binding.resultTitle.text = candidate.title
            binding.resultArtist.text = candidate.artist.ifBlank {
                context.getString(R.string.unknown_artist)
            }
            val details = buildList {
                candidate.album?.let(::add)
                candidate.year?.let { add(it.toString()) }
                candidate.trackNumber?.let { add(context.getString(R.string.metadata_field_track) + " " + it) }
            }.joinToString(" · ")
            binding.resultDetails.text = details
            binding.resultDetails.visibility = if (details.isEmpty()) View.GONE else View.VISIBLE
            binding.resultSource.text = context.getString(R.string.metadata_source, candidate.source)

            binding.resultCoverFallback.visibility = View.VISIBLE
            val url = candidate.coverUrl
            if (url == null) {
                binding.resultCover.setImageDrawable(null)
            } else {
                binding.resultCover.load(url) {
                    crossfade(false)
                    listener(
                        onSuccess = { _, _ ->
                            binding.resultCoverFallback.visibility = View.GONE
                        },
                        onError = { _, _ ->
                            binding.resultCoverFallback.visibility = View.VISIBLE
                        },
                    )
                }
            }
            binding.root.setOnClickListener { onClick(candidate) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<MetadataCandidate>() {
        override fun areItemsTheSame(oldItem: MetadataCandidate, newItem: MetadataCandidate): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: MetadataCandidate, newItem: MetadataCandidate): Boolean =
            oldItem == newItem
    }
}
