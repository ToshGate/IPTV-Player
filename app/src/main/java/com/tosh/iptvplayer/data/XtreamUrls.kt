package com.tosh.iptvplayer.data

import android.net.Uri

/** Builds the playlist and EPG addresses of an Xtream Codes account from its three fields. */
object XtreamUrls {

    data class Urls(val playlist: String, val epg: String)

    fun build(rawHost: String, username: String, password: String): Urls {
        // Accept the host with or without a scheme (people often paste just "servidor:8080").
        val host = rawHost.trim().trimEnd('/')
        val baseUrl = if (host.startsWith("http://") || host.startsWith("https://")) host else "http://$host"
        // Encoded: a password with "&", "#" or "+" would otherwise break the address.
        val credentials = "username=${Uri.encode(username.trim())}&password=${Uri.encode(password.trim())}"
        return Urls(
            playlist = "$baseUrl/get.php?$credentials&type=m3u_plus&output=ts",
            epg = "$baseUrl/xmltv.php?$credentials"
        )
    }
}
