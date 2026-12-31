package com.tosh.iptvplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Which country the internet sees this TV in — the quickest way to tell whether the VPN is really
 * being used. Asks Cloudflare's public "trace" page, which needs no account or key and answers
 * with the country of the address that called it. Nothing but that plain request is sent.
 */
object PublicLocation {

    internal var endpoint = "https://www.cloudflare.com/cdn-cgi/trace"

    /** Country name in the TV's language, or null if there was no usable answer. */
    suspend fun lookUp(): String? = withContext(Dispatchers.IO) {
        // A new client without kept-alive connections every time: a connection opened before the
        // VPN was switched would keep using the old route and report the old country.
        val client = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
        try {
            client.newCall(Request.Builder().url(endpoint).build()).execute().use { response ->
                if (response.isSuccessful) parse(response.body.string()) else null
            }
        } catch (e: Exception) {
            null
        } finally {
            client.dispatcher.executorService.shutdown()
        }
    }

    internal fun parse(text: String): String? {
        val code = text.lineSequence().firstOrNull { it.startsWith("loc=") }
            ?.removePrefix("loc=")?.trim()?.uppercase(Locale.ROOT) ?: return null
        // "XX" means unknown and "T1" the Tor network.
        if (!code.matches(Regex("[A-Z]{2}")) || code == "XX") return null
        return Locale.Builder().setRegion(code).build().displayCountry.ifBlank { code }
    }
}
