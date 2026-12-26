package com.sohel.tubemagic

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.sohel.tubemagic.databinding.ItemVideoCardBinding

class VideoAdapter(
    private val items: MutableList<VideoItem>,
    private val onPlayClick: (VideoItem) -> Unit,
    private val onDownloadClick: (VideoItem) -> Unit
) : RecyclerView.Adapter<VideoAdapter.VideoViewHolder>() {

    inner class VideoViewHolder(val binding: ItemVideoCardBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = ItemVideoCardBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VideoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        val item = items[position]
        holder.binding.tvTitle.text = item.title
        holder.binding.tvChannel.text = item.channel
        holder.binding.tvDuration.text = item.duration

        if (item.thumbnailUrl.isNotEmpty()) {
            Glide.with(holder.itemView.context)
                .load(item.thumbnailUrl)
                .into(holder.binding.ivThumb)
        }

        holder.itemView.setOnClickListener { onPlayClick(item) }
        holder.binding.btnCardPlay.setOnClickListener { onPlayClick(item) }
        holder.binding.btnCardDownload.setOnClickListener { onDownloadClick(item) }
    }

    override fun getItemCount(): Int = items.size

    fun updateData(newItems: List<VideoItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }
}
