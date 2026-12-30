package com.tosh.iptvplayer.remote

import android.content.Context
import android.net.Uri
import com.tosh.iptvplayer.data.SourceRepository
import com.tosh.iptvplayer.data.VpnRepository
import com.tosh.iptvplayer.data.XtreamUrls
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** What the phone page can ask for. Never sends addresses, passwords or VPN keys back out. */
class RemoteConfigApi(
    private val context: Context,
    private val repository: SourceRepository,
    private val vpnRepository: VpnRepository,
    /** Short note of what was just done, shown on the TV. */
    private val onEvent: (String) -> Unit
) {
    fun handle(path: String, body: ByteArray): String = try {
        val request = if (body.isEmpty()) JSONObject() else JSONObject(String(body, Charsets.UTF_8))
        when (path) {
            "/api/state" -> state()
            "/api/source" -> addSource(request)
            "/api/source/remove" -> removeSource(request.getLong("id"))
            "/api/vpn" -> addVpn(request)
            "/api/vpn/remove" -> removeVpn(request.getString("id"))
            else -> result(false, "Pedido desconhecido.")
        }
    } catch (e: Exception) {
        result(false, "Não foi possível: ${e.message ?: "erro desconhecido"}")
    }

    private fun state(): String {
        val sources = JSONArray()
        runBlocking { repository.observeSources().first() }.forEach {
            sources.put(JSONObject().put("id", it.id).put("name", it.name).put("epg", !it.epgLocation.isNullOrBlank()))
        }
        val selected = vpnRepository.getSelectedProfileId()
        val profiles = JSONArray()
        vpnRepository.getProfiles().forEach {
            profiles.put(JSONObject().put("id", it.id).put("name", it.name).put("selected", it.id == selected))
        }
        return JSONObject().put("ok", true).put("sources", sources).put("vpn", profiles).toString()
    }

    private fun addSource(request: JSONObject): String {
        val name = request.optString("name").trim().ifBlank { "Nova fonte" }.take(MAX_NAME)
        var isFile = false
        var savedFile: File? = null
        val playlist: String
        var epg: String? = request.optString("epg").trim().ifBlank { null }
        when (request.optString("type")) {
            "xtream" -> {
                val host = request.optString("host").trim()
                val user = request.optString("user").trim()
                val password = request.optString("password").trim()
                if (host.isEmpty() || user.isEmpty() || password.isEmpty()) {
                    return result(false, "Preenche o servidor, o utilizador e a palavra-passe.")
                }
                val urls = XtreamUrls.build(host, user, password)
                playlist = urls.playlist
                epg = urls.epg
            }
            "file" -> {
                val content = request.optString("content")
                if (content.isBlank()) return result(false, "Escolhe um ficheiro .m3u ou .m3u8.")
                // Kept inside the app: later syncs read the source again from its location.
                val file = File(File(context.filesDir, SourceRepository.UPLOADS_DIR).apply { mkdirs() }, "${UUID.randomUUID()}.m3u")
                file.writeText(content)
                savedFile = file
                playlist = Uri.fromFile(file).toString()
                isFile = true
            }
            else -> {
                playlist = request.optString("url").trim()
                if (!isWebAddress(playlist)) return result(false, "O endereço da lista tem de começar por http:// ou https://.")
            }
        }
        if (epg != null && !isWebAddress(epg)) {
            savedFile?.delete()
            return result(false, "O endereço do EPG tem de começar por http:// ou https://.")
        }

        onEvent("A carregar \"$name\"…")
        val epgOk = try {
            runBlocking { repository.addSource(name, playlist, isFile, epg, false) }
        } catch (e: Exception) {
            savedFile?.delete()
            onEvent("Não foi possível adicionar \"$name\".")
            throw e
        }
        onEvent("Fonte \"$name\" adicionada.")
        return result(true, if (epgOk) "Fonte adicionada à TV." else "Fonte adicionada, mas não foi possível carregar o EPG.")
    }

    private fun removeSource(id: Long): String {
        val source = runBlocking { repository.observeSources().first() }.find { it.id == id }
            ?: return result(false, "Essa fonte já não existe.")
        runBlocking { repository.removeSource(source) }
        onEvent("Fonte \"${source.name}\" removida.")
        return result(true, "Fonte removida.")
    }

    private fun addVpn(request: JSONObject): String {
        val name = request.optString("name").trim().ifBlank { "Perfil VPN" }.take(MAX_NAME)
        val config = request.optString("config").removePrefix("\uFEFF").replace("\r\n", "\n")
        if (config.isBlank()) return result(false, "Escolhe o ficheiro .conf do WireGuard.")
        try {
            vpnRepository.addProfile(name, config)
        } catch (e: com.wireguard.config.BadConfigException) {
            return result(false, "Isto não é uma configuração WireGuard válida.")
        }
        onEvent("Perfil VPN \"$name\" adicionado.")
        return result(true, "Perfil adicionado. Liga a VPN na TV, em Definições → VPN.")
    }

    private fun removeVpn(id: String): String {
        val profile = vpnRepository.getProfiles().find { it.id == id }
            ?: return result(false, "Esse perfil já não existe.")
        if (id == vpnRepository.getSelectedProfileId() &&
            vpnRepository.currentState() == com.wireguard.android.backend.Tunnel.State.UP
        ) {
            return result(false, "Este perfil está ligado. Desliga primeiro a VPN na TV.")
        }
        vpnRepository.deleteProfile(id)
        onEvent("Perfil VPN \"${profile.name}\" removido.")
        return result(true, "Perfil removido.")
    }

    private fun isWebAddress(text: String) =
        text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)

    private fun result(ok: Boolean, message: String) =
        JSONObject().put("ok", ok).put("message", message).toString()

    private companion object {
        const val MAX_NAME = 60
    }
}
