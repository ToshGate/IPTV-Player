package com.tosh.iptvplayer.data

/**
 * Strips known quality-tier suffixes ("HD", "Full HD", "Low", stylized unicode variants, etc.)
 * from a channel's display name, so all quality variants of the same channel group together
 * under one base name. Shared by every screen that lists/groups channels (main list, favorites)
 * so they all agree on what "the same channel" means.
 */
object ChannelGrouping {

    private val suffixes = listOf(
        "Full HD", "FullHD", "FHD", "HD", "SD", "Low", "UHD", "4K",
        "2160p", "1440p", "1080p", "1080i", "720p", "576p", "480p", "360p", "240p",
        "FHD+", "HD+", "QHD", "8K", "HDR", "HEVC", "H265", "H.265", "x265", "H264", "H.264",
        "50fps", "60fps", "50 fps", "60 fps", "LQ",
        // Stylized unicode variants some playlists use instead of plain ASCII
        // (small-caps "LOW" and superscript-style "hevc").
        "ᴸᴼᵂ", "ʰᵉᵛᶜ", "ᴴᴱᵛᶜ", "ᴴᴰ", "ᶠᴴᴰ", "ᵁᴴᴰ", "ˢᴰ", "⁴ᴷ"
    )

    // Compiled once: baseName() runs for every channel each time a list is grouped, and building
    // ~20 regexes per call froze the main thread for seconds with playlists of 10k+ channels.
    private val suffixRegexes = suffixes.map { suffix ->
        Regex("\\s+[(\\[]?${Regex.escape(suffix)}[)\\]]?\\s*$", RegexOption.IGNORE_CASE)
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun baseName(name: String): String = cache.getOrPut(name) {
        var base = name.trim()
        // Repeated until nothing changes: names carry several tags in any order ("X FHD HEVC").
        do {
            val before = base
            suffixRegexes.forEach { regex -> base = base.replace(regex, "").trim() }
            // "RTP 1 | HD" leaves a dangling separator behind.
            if (base != before) base = base.trimEnd(' ', '|', '-', '–', ':', '·').ifEmpty { before }
        } while (base != before)
        base
    }
}
