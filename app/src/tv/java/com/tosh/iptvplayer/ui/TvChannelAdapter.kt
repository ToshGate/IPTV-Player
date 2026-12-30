package com.tosh.iptvplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.tosh.iptvplayer.data.SourceRepository
import com.tosh.iptvplayer.databinding.ItemTvChannelBinding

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
    private val onClick: (TvChannel) -> Unit,
    private val onToggleFavorite: (String) -> Unit,
    private val favoriteNamesProvider: () -> Set<String>,
    private val epgIdProvider: (TvChannel) -> String?,
    private val isNowPlaying: (TvChannel) -> Boolean
) : ListAdapter<TvChannel, TvChannelAdapter.VH>(DIFF) {

    /** Redraws every row in place (favorite marks, EPG, sizes). Unlike notifyDataSetChanged(), which
     * throws the row views away and with them the remote's focus, sending it up to the header. */
    fun refreshRows() = notifyItemRangeChanged(0, itemCount, REFRESH)

    /** Split view: the list is a third of the screen, so give the width to the channel names.
     * Takes effect on the next bind (every caller rebinds right after changing the layout). */
    var compact = false

    private fun applyDensity(b: ItemTvChannelBinding) {
        val dp = b.root.resources.displayMetrics.density
        fun px(value: Int) = (value * dp).toInt()
        b.root.setPadding(px(if (compact) 10 else 16), b.root.paddingTop, px(if (compact) 10 else 16), b.root.paddingBottom)
        b.channelNumber.layoutParams = b.channelNumber.layoutParams.apply { width = px(if (compact) 30 else 40) }
        val logo = px(if (compact) 36 else 56)
        b.channelLogo.layoutParams = (b.channelLogo.layoutParams as ViewGroup.MarginLayoutParams).apply {
            width = logo
            height = logo
            marginStart = px(if (compact) 0 else 8)
        }
        b.channelName.textSize = if (compact) 16f else 18f
    }

    inner class VH(val binding: ItemTvChannelBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTvChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val channel = getItem(position)
        val b = holder.binding
        applyDensity(b)

        b.channelNumber.text = channel.number.toString()
        b.channelName.text = channel.baseName
        b.channelLogo.load(channel.variants.firstNotNullOfOrNull { it.logoUrl?.ifBlank { null } }) { crossfade(true) }

        val now = repository.currentProgramme(epgIdProvider(channel))
        b.channelEpg.text = now?.title ?: "EPG indisponível"

        val baseName = channel.baseName
        b.channelFavoriteMark.visibility =
            if (favoriteNamesProvider().contains(baseName)) android.view.View.VISIBLE else android.view.View.GONE

        b.root.isSelected = isNowPlaying(channel)

        b.root.setOnClickListener { onClick(channel) }
        b.root.setOnLongClickListener { onToggleFavorite(baseName); true }
    }

    companion object {
        private val REFRESH = Any()
        private val DIFF = object : DiffUtil.ItemCallback<TvChannel>() {
            override fun areItemsTheSame(oldItem: TvChannel, newItem: TvChannel) = oldItem.baseName == newItem.baseName
            override fun areContentsTheSame(oldItem: TvChannel, newItem: TvChannel) = oldItem == newItem
        }
    }
}
