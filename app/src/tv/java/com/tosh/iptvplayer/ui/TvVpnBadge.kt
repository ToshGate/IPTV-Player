package com.tosh.iptvplayer.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.tosh.iptvplayer.R
import com.tosh.iptvplayer.data.PublicLocation
import com.tosh.iptvplayer.data.VpnRepository
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The "Portugal + padlock" button of the TV header: shows the country of the public IP and whether
 * the VPN is on, and switches the VPN when pressed. Must be created during the activity's
 * onCreate() (it registers for the system's VPN consent dialog).
 */
class TvVpnBadge(
    private val activity: AppCompatActivity,
    private val vpn: VpnRepository,
    button: View,
    private val label: TextView,
    private val icon: ImageView,
    /** The VPN went on or off: connections opened before that are of no use any more. */
    private val onRouteChanged: () -> Unit
) {
    private var lookup: Job? = null
    private var switching = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val consentLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                switchTo(up = true)
            } else {
                Toast.makeText(activity, "Permissão de VPN recusada", Toast.LENGTH_SHORT).show()
            }
        }

    init {
        button.setOnClickListener { onPressed() }
        label.setText(R.string.tv_location_loading)
    }

    fun start() {
        updateIcon()
        refreshLocation()
        // The box waking up, Wi-Fi changing, or the VPN being switched somewhere else.
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = networkChanged()
            override fun onLost(network: Network) = networkChanged()
            private fun networkChanged() = activity.runOnUiThread {
                if (networkCallback === this) {
                    updateIcon()
                    refreshLocation()
                }
            }
        }
        networkCallback = callback
        runCatching { connectivity()?.registerDefaultNetworkCallback(callback) }
            .onFailure { networkCallback = null }
    }

    fun stop() {
        lookup?.cancel()
        networkCallback?.let { callback -> runCatching { connectivity()?.unregisterNetworkCallback(callback) } }
        networkCallback = null
    }

    private fun connectivity() = activity.getSystemService(ConnectivityManager::class.java)

    private fun isUp() = vpn.currentState() == Tunnel.State.UP

    private fun onPressed() {
        if (switching) return
        if (isUp()) return switchTo(up = false)
        if (vpn.getSelectedProfileId() == null) {
            Toast.makeText(activity, R.string.tv_vpn_no_profile, Toast.LENGTH_LONG).show()
            activity.startActivity(Intent(activity, TvRemoteSetupActivity::class.java))
            return
        }
        val consent = VpnService.prepare(activity)
        if (consent != null) consentLauncher.launch(consent) else switchTo(up = true)
    }

    private fun switchTo(up: Boolean) {
        if (switching) return
        switching = true
        lookup?.cancel()
        label.setText(if (up) R.string.tv_vpn_connecting else R.string.tv_vpn_disconnecting)
        activity.lifecycleScope.launch {
            val result = if (up) vpn.connect() else vpn.disconnect()
            switching = false
            updateIcon()
            result.onFailure {
                val action = if (up) "ligar" else "desligar"
                Toast.makeText(activity, "Falha ao $action a VPN: ${it.message}", Toast.LENGTH_LONG).show()
            }.onSuccess { onRouteChanged() }
            label.setText(R.string.tv_location_loading)
            refreshLocation()
        }
    }

    private fun updateIcon() {
        val up = isUp()
        icon.setImageResource(if (up) R.drawable.ic_vpn_on else R.drawable.ic_vpn_off)
        val tint: ColorStateList = activity.getColorStateList(if (up) R.color.tv_star else R.color.tv_text_muted)
        icon.imageTintList = tint
        (icon.parent as View).contentDescription = if (up) "VPN ligada. Desligar" else "VPN desligada. Ligar"
    }

    private fun refreshLocation() {
        if (switching) return
        lookup?.cancel()
        lookup = activity.lifecycleScope.launch {
            // Several network events arrive together; and right after switching, the tunnel (or
            // Wi-Fi coming back) needs a moment before anything gets through.
            delay(SETTLE_MS)
            repeat(ATTEMPTS) { attempt ->
                PublicLocation.lookUp()?.let {
                    label.text = it
                    return@launch
                }
                if (attempt < ATTEMPTS - 1) delay(RETRY_MS)
            }
            label.setText(R.string.tv_location_unknown)
        }
    }

    private companion object {
        const val SETTLE_MS = 700L
        const val RETRY_MS = 2_000L
        const val ATTEMPTS = 4
    }
}
