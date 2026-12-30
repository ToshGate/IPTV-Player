package com.tosh.iptvplayer.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.tosh.iptvplayer.IptvApplication
import com.tosh.iptvplayer.databinding.ActivityTvRemoteSetupBinding
import com.tosh.iptvplayer.remote.RemoteConfigApi
import com.tosh.iptvplayer.remote.RemoteConfigServer
import com.wireguard.android.backend.Tunnel
import java.net.Inet4Address
import java.net.NetworkInterface

/** "Configurar pelo telemóvel": typing addresses and passwords with a remote is painful, so the
 * phone's browser does it instead. The server lives exactly as long as this screen is visible. */
class TvRemoteSetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTvRemoteSetupBinding
    private var server: RemoteConfigServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvRemoteSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.keepScreenOn = true
        binding.btnDone.setOnClickListener { finish() }
    }

    override fun onStart() {
        super.onStart()
        val app = application as IptvApplication
        val api = RemoteConfigApi(applicationContext, app.repository, app.vpnRepository) { text ->
            runOnUiThread { binding.statusLabel.text = text }
        }
        val page = assets.open("remote.html").use { it.readBytes() }
        val newServer = RemoteConfigServer(page, { runOnUiThread { showAddress() } }, api::handle)
        val started = runCatching { newServer.start() }.isSuccess
        server = if (started) newServer else null
        binding.vpnHint.visibility =
            if (app.vpnRepository.currentState() == Tunnel.State.UP) View.VISIBLE else View.GONE
        showAddress()
    }

    override fun onStop() {
        super.onStop()
        server?.stop()
        server = null
    }

    private fun showAddress() {
        val running = server
        val ip = localAddress()
        if (running == null || ip == null) {
            binding.addressLabel.text = "Sem rede"
            binding.codeLabel.text = "—"
            binding.qrCode.setImageDrawable(null)
            binding.statusLabel.text = "Liga a TV à mesma rede do telemóvel e volta a abrir este ecrã."
            return
        }
        val address = "http://$ip:${running.port}"
        binding.addressLabel.text = address
        binding.codeLabel.text = running.code.chunked(3).joinToString(" ")
        // After the "#", so the browser never sends it as part of the address.
        binding.qrCode.setImageBitmap(qrBitmap("$address/#${running.code}"))
    }

    /** The box's address on the home network (never the VPN tunnel's). */
    private fun localAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.name.startsWith("tun") }
            .sortedBy { if (it.name.startsWith("eth") || it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLinkLocalAddress }
            ?.hostAddress
    }.getOrNull()

    private fun qrBitmap(text: String): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, QR_SIZE, QR_SIZE, mapOf(EncodeHintType.MARGIN to 2))
        val pixels = IntArray(QR_SIZE * QR_SIZE) { i ->
            if (matrix[i % QR_SIZE, i / QR_SIZE]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, QR_SIZE, QR_SIZE, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        const val QR_SIZE = 600
    }
}
