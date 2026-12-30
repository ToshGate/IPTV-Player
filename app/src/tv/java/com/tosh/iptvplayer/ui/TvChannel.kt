package com.tosh.iptvplayer.ui

import com.tosh.iptvplayer.data.ChannelGrouping
import com.tosh.iptvplayer.model.Channel

/** One row of the TV list: a channel with every quality the playlist has of it. */
data class TvChannel(val baseName: String, val number: Int, val variants: List<Channel>) {

    /** What tells the variants apart ("Normal", "HD", "FHD"…), in the same order as [variants].
     * Always unique: the same quality twice (e.g. from two sources) becomes "HD", "HD (2)". */
    val qualityLabels: List<String> by lazy {
        val seen = HashMap<String, Int>()
        variants.map { variant ->
            val label = variant.name.removePrefix(baseName).trim(' ', '(', ')', '[', ']', '|', '-', '–', ':', '·')
                .ifEmpty { "Normal" }
            val count = (seen[label] ?: 0) + 1
            seen[label] = count
            if (count == 1) label else "$label ($count)"
        }
    }

    fun labelOf(channel: Channel): String? =
        variants.indexOfFirst { it.streamUrl == channel.streamUrl && it.name == channel.name }
            .takeIf { it >= 0 }?.let { qualityLabels[it] }

    companion object {
        fun group(channels: List<Channel>): List<TvChannel> =
            channels.groupBy { ChannelGrouping.baseName(it.name) }.entries
                .mapIndexed { index, (baseName, variants) -> TvChannel(baseName, index + 1, variants) }
    }
}
