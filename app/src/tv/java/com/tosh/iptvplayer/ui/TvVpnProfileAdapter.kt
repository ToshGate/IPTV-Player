package com.tosh.iptvplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.tosh.iptvplayer.databinding.ItemTvVpnProfileBinding
import com.tosh.iptvplayer.model.VpnProfile

/** Tap/OK selects a profile as active; long-press (held OK on a remote) deletes it — same
 * short-press/long-press split as TvChannelAdapter's favorite toggle, for the same reason: one
 * focusable target per row, no intra-row left/right navigation to build and test. */
class TvVpnProfileAdapter(
    private var profiles: List<VpnProfile>,
    private val selectedIdProvider: () -> String?,
    private val onSelect: (VpnProfile) -> Unit,
    private val onDelete: (VpnProfile) -> Unit
) : RecyclerView.Adapter<TvVpnProfileAdapter.VH>() {

    inner class VH(val binding: ItemTvVpnProfileBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(newProfiles: List<VpnProfile>) {
        profiles = newProfiles
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTvVpnProfileBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun getItemCount() = profiles.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val profile = profiles[position]
        val b = holder.binding
        b.profileName.text = profile.name
        val isSelected = profile.id == selectedIdProvider()
        b.profileSelectedMark.visibility = if (isSelected) android.view.View.VISIBLE else android.view.View.INVISIBLE
        b.root.isSelected = isSelected
        b.root.setOnClickListener { onSelect(profile) }
        b.root.setOnLongClickListener { onDelete(profile); true }
    }
}
