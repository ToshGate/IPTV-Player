package com.tosh.iptvplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tosh.iptvplayer.data.ChannelGrouping
import com.tosh.iptvplayer.data.SourceRepository
import com.tosh.iptvplayer.databinding.ItemTvChannelBinding
import com.tosh.iptvplayer.model.Channel

/**
 * Shared by both TV screen states (full-width browse list and the narrow list in split view) —
 * the row layout itself doesn't change, only the RecyclerView's width around it.
 *
 * D-pad interaction: a short press (click) opens/switches to that channel; a long press (which
 * Android already turns a held DPAD_CENTER/remote OK into, for any focusable+clickable view)
 * toggles it as a favorite. This avoids needing a second focusable target inside each row, which
 * would need its own left/right focus handling within the list's up/down navigation.
 */
class TvChannelAdapter(
    private val repository: SourceRepository,
    private val onClick: (Channel) -> Unit,
    private val onToggleFavorite: (String) -> Unit,
    private val favoriteNamesProvider: () -> Set<String>,
    private val channelNumberProvider: (Channel) -> Int,
    private val nowPlayingTvgIdProvider: () -> String?
) : ListAdapter<Channel, TvChannelAdapter.VH>(DIFF) {

    inner class VH(val binding: ItemTvChannelBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTvChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val channel = getItem(position)
        val b = holder.binding

        b.channelNumber.text = channelNumberProvider(channel).toString()
        b.channelName.text = channel.name
        b.channelLogo.load(channel.logoUrl) { crossfade(true) }

        val now = repository.currentProgramme(channel.tvgId)
        b.channelEpg.text = now?.title ?: "EPG indisponível"

        val baseName = ChannelGrouping.baseName(channel.name)
        b.channelFavoriteMark.visibility =
            if (favoriteNamesProvider().contains(baseName)) android.view.View.VISIBLE else android.view.View.INVISIBLE

        b.root.isSelected = channel.tvgId != null && channel.tvgId == nowPlayingTvgIdProvider()

        b.root.setOnClickListener { onClick(channel) }
        b.root.setOnLongClickListener { onToggleFavorite(baseName); true }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Channel>() {
            override fun areItemsTheSame(oldItem: Channel, newItem: Channel) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Channel, newItem: Channel) = oldItem == newItem
        }
    }
}
