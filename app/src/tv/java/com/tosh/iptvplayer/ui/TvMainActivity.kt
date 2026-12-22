package com.tosh.iptvplayer.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.tosh.iptvplayer.IptvApplication
import com.tosh.iptvplayer.data.ChannelGrouping
import com.tosh.iptvplayer.data.SourceRepository
import com.tosh.iptvplayer.databinding.ActivityTvMainBinding
import com.tosh.iptvplayer.model.BufferMode
import com.tosh.iptvplayer.model.Channel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The TV app's whole browsing+watching experience lives in this one screen (unlike the phone
 * app, which has separate list and player Activities): a vertical, full-width channel list
 * before anything is picked, which — per what was asked — becomes a narrow list on the left with
 * the live video (most prominent) and its EPG info on the right once a channel is selected.
 * Switching channels afterwards never leaves this screen; only Back does, releasing the player.
 */
class TvMainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTvMainBinding
    private val repository by lazy { (application as IptvApplication).repository }

    private var player: ExoPlayer? = null
    private var httpClient: okhttp3.OkHttpClient? = null
    private var adapter: TvChannelAdapter? = null

    private var allChannels: List<Channel> = emptyList()
    private var favoriteChannels: List<Channel> = emptyList()
    private var favoriteNames: Set<String> = emptySet()
    private var baseNameToNumber: Map<String, Int> = emptyMap()
    private var showingFavorites = false
    private var currentChannel: Channel? = null
    private var isFullscreen = false
    private val enterFullscreenAction = Runnable { enterFullscreen() }

    // --- Reconnection, mirroring the phone player's own logic (kept self-contained here rather
    // than shared, since the two Activities differ enough in shape that sharing isn't a clean
    // win) ---
    private var reconnectAttempts = 0
    private var hasPlayedOnce = false
    private var lastErrorName = ""
    private val reconnectAction = Runnable { reconnectNow() }
    private val rebufferWatchdogAction = Runnable { onRebufferStuck() }
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val epgTickAction = object : Runnable {
        override fun run() {
            updateEpgDisplay()
            binding.root.postDelayed(this, EPG_TICK_MS)
        }
    }

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = TvChannelAdapter(
            repository = repository,
            onClick = { playChannel(it) },
            onToggleFavorite = { baseName ->
                lifecycleScope.launch {
                    repository.toggleFavorite(baseName)
                    Toast.makeText(
                        this@TvMainActivity,
                        if (favoriteNames.contains(baseName)) "Removido dos favoritos" else "Adicionado aos favoritos",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            favoriteNamesProvider = { favoriteNames },
            channelNumberProvider = { baseNameToNumber[ChannelGrouping.baseName(it.name)] ?: 0 },
            nowPlayingTvgIdProvider = { currentChannel?.tvgId }
        )
        binding.recyclerChannels.adapter = adapter

        binding.btnShowAll.setOnClickListener { setShowingFavorites(false) }
        binding.btnShowFavorites.setOnClickListener { setShowingFavorites(true) }
        binding.btnSettings.setOnClickListener {
            startActivity(android.content.Intent(this, TvSettingsActivity::class.java))
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentChannel != null) {
                    stopPlayback()
                    showBrowseOnly()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        lifecycleScope.launch {
            repository.observeChannels().collect { channels ->
                allChannels = channels
                baseNameToNumber = channels
                    .groupBy { ChannelGrouping.baseName(it.name) }
                    .keys.withIndex().associate { (i, baseName) -> baseName to i + 1 }
                refreshList()
            }
        }
        lifecycleScope.launch {
            repository.observeFavoriteChannels().collect { channels ->
                favoriteChannels = channels
                refreshList()
            }
        }
        lifecycleScope.launch {
            repository.observeFavoriteNames().collect { names ->
                favoriteNames = names
                adapter?.notifyDataSetChanged()
            }
        }

        // Same automatic check as the phone app's own screens: runs on this screen's creation,
        // harmless no-op if the configured interval hasn't elapsed yet.
        lifecycleScope.launch {
            runCatching {
                repository.refreshAllEpg()
                adapter?.notifyDataSetChanged()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.root.post { binding.recyclerChannels.requestFocus() }
    }

    override fun onStop() {
        super.onStop()
        // A TV app in the background has no reason to keep decoding/streaming — unlike the
        // phone app there's no PiP concept here to keep it visible.
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        releasePlayer()
    }

    private fun setShowingFavorites(value: Boolean) {
        showingFavorites = value
        binding.btnShowAll.setTextColor(getColor(if (!value) com.tosh.iptvplayer.R.color.on_surface else com.tosh.iptvplayer.R.color.on_surface_muted))
        binding.btnShowAll.setTypeface(null, if (!value) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        binding.btnShowFavorites.setTextColor(getColor(if (value) com.tosh.iptvplayer.R.color.on_surface else com.tosh.iptvplayer.R.color.on_surface_muted))
        binding.btnShowFavorites.setTypeface(null, if (value) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        refreshList()
    }

    private fun refreshList() {
        val list = if (showingFavorites) favoriteChannels else allChannels
        adapter?.submitList(list)
        val empty = list.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.emptyState.text = getString(
            if (showingFavorites) com.tosh.iptvplayer.R.string.tv_no_favorites else com.tosh.iptvplayer.R.string.tv_no_channels
        )
        binding.recyclerChannels.visibility = if (empty) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------------------------- Layout

    private fun showBrowseOnly() {
        currentChannel = null
        isFullscreen = false
        cancelFullscreenTransition()
        binding.header.visibility = View.VISIBLE
        binding.playerSection.visibility = View.GONE
        setWeight(binding.recyclerChannels, 1f)
        binding.root.post { binding.recyclerChannels.requestFocus() }
    }

    private fun showSplitView() {
        isFullscreen = false
        binding.header.visibility = View.VISIBLE
        binding.recyclerChannels.visibility = View.VISIBLE
        binding.epgOverlay.visibility = View.VISIBLE
        binding.playerSection.visibility = View.VISIBLE
        setWeight(binding.recyclerChannels, 0.32f)
        setWeight(binding.playerSection, 0.68f)
    }

    /** Fires once the stream that was just selected/switched to has actually started playing —
     * by then the fixed 5s buffer has filled, which is the "5 seconds" the list and EPG strip
     * wait for before getting out of the way and giving the video the whole screen. */
    private fun scheduleFullscreenTransition() {
        cancelFullscreenTransition()
        binding.root.postDelayed(enterFullscreenAction, FULLSCREEN_AFTER_READY_MS)
    }

    private fun cancelFullscreenTransition() {
        binding.root.removeCallbacks(enterFullscreenAction)
    }

    private fun enterFullscreen() {
        if (currentChannel == null) return
        isFullscreen = true
        binding.header.visibility = View.GONE
        binding.recyclerChannels.visibility = View.GONE
        binding.epgOverlay.visibility = View.GONE
        setWeight(binding.playerSection, 1f)
    }

    /** Any remote button while fullscreen brings the list and EPG back, rather than acting on
     * whatever it would normally do — the person needs to see the list again before a D-pad
     * press can mean anything (e.g. moving focus up/down a list that isn't even visible). */
    private fun exitFullscreenToSplit() {
        cancelFullscreenTransition()
        showSplitView()
        adapter?.notifyDataSetChanged()
    }

    private fun setWeight(view: View, weight: Float) {
        val lp = view.layoutParams as LinearLayout.LayoutParams
        lp.width = 0
        lp.weight = weight
        view.layoutParams = lp
    }

    // ------------------------------------------------------------------------------- Playback

    private fun playChannel(channel: Channel) {
        // Clears any transition still pending from whatever was playing before — otherwise a
        // fast channel switch could let the OLD channel's delayed callback fire after this one
        // has already taken over, going fullscreen before the new stream is even ready.
        cancelFullscreenTransition()
        currentChannel = channel
        // Always back to the split view for a newly (re)started stream, even when switching
        // channels from inside fullscreen — the person should see what they switched to before
        // it goes full screen again a few seconds later.
        showSplitView()
        adapter?.notifyDataSetChanged()
        updateEpgDisplay()
        startPlayback(channel.streamUrl)
    }

    private fun startPlayback(streamUrl: String) {
        resetReconnect()
        releasePlayer()

        // Fixed, not user-configurable here — the TV app always uses the "Baixo" delay, since
        // there's no settings screen for it.
        val bufferSettings = BufferMode.buildSettings(TV_BUFFER_SECONDS)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufferSettings.minBufferMs,
                bufferSettings.maxBufferMs,
                bufferSettings.bufferForPlaybackMs,
                bufferSettings.bufferForPlaybackAfterRebufferMs
            )
            .build()

        val newHttpClient = okhttp3.OkHttpClient.Builder().build()
        httpClient = newHttpClient
        val dataSourceFactory = OkHttpDataSource.Factory(newHttpClient)
            .setUserAgent("VLC/3.0.18 LibVLC/3.0.18")
        val mediaSourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory)

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setWakeMode(C.WAKE_MODE_NONE)
            .setStuckPlayingDetectionTimeoutMs(60_000)
            .build()
        binding.playerView.player = exoPlayer
        player = exoPlayer

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                binding.root.removeCallbacks(rebufferWatchdogAction)
                when (state) {
                    Player.STATE_READY -> {
                        // Only the first time this particular stream reaches READY — a later
                        // READY (e.g. after a rebuffer mid-watch) shouldn't re-trigger it if the
                        // person has already brought the list back up themselves since.
                        if (!hasPlayedOnce) scheduleFullscreenTransition()
                        hasPlayedOnce = true
                        onConnectionRecovered()
                    }
                    Player.STATE_BUFFERING ->
                        if (hasPlayedOnce) {
                            binding.root.postDelayed(
                                rebufferWatchdogAction,
                                bufferSettings.bufferForPlaybackAfterRebufferMs + REBUFFER_EXTRA_MS
                            )
                        }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                lastErrorName = error.errorCodeName
                if (hasPlayedOnce && isRecoverableError(error)) {
                    recoverFromConnectionLoss()
                } else {
                    Toast.makeText(
                        this@TvMainActivity,
                        "Não foi possível reproduzir este canal (${error.errorCodeName}).",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        })

        val target = bufferSettings.liveTargetOffsetMs
        val mediaItem = MediaItem.Builder()
            .setUri(streamUrl)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(target)
                    .setMinOffsetMs((target * 0.7).toLong())
                    .setMaxOffsetMs((target * 1.3).toLong())
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.03f)
                    .build()
            )
            .build()
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.playWhenReady = true
        exoPlayer.prepare()

        binding.root.removeCallbacks(epgTickAction)
        binding.root.post(epgTickAction)
    }

    private fun stopPlayback() {
        releasePlayer()
        resetReconnect()
        binding.root.removeCallbacks(epgTickAction)
    }

    private fun releasePlayer() {
        player?.release()
        player = null
        httpClient?.let {
            it.connectionPool.evictAll()
            it.dispatcher.executorService.shutdown()
        }
        httpClient = null
    }

    // --------------------------------------------------------------------------- Reconnection

    private fun isRecoverableError(error: PlaybackException): Boolean = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_TIMEOUT,
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> true
        else -> false
    }

    private fun hasInternet(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun recoverFromConnectionLoss() {
        val p = player ?: return
        if (!p.playWhenReady) return

        if (!hasInternet()) {
            showReconnectLabel("Sem ligação. A aguardar pela rede…")
            waitForNetwork()
            return
        }
        if (reconnectAttempts >= RECONNECT_DELAYS_MS.size) {
            reconnectAttempts = 0
            hideReconnectLabel()
            val detail = if (lastErrorName.isNotEmpty()) " ($lastErrorName)" else ""
            Toast.makeText(this, "Não foi possível reconectar ao canal$detail.", Toast.LENGTH_LONG).show()
            return
        }
        showReconnectLabel("A reconectar…")
        binding.root.removeCallbacks(reconnectAction)
        binding.root.postDelayed(reconnectAction, RECONNECT_DELAYS_MS[reconnectAttempts])
        reconnectAttempts++
    }

    private fun reconnectNow() {
        val p = player ?: return
        stopWaitingForNetwork()
        binding.root.removeCallbacks(reconnectAction)
        if (!p.playWhenReady) { hideReconnectLabel(); return }
        httpClient?.connectionPool?.evictAll()
        if (p.playbackState != Player.STATE_IDLE) p.stop()
        p.seekToDefaultPosition()
        p.prepare()
    }

    private fun waitForNetwork() {
        binding.root.removeCallbacks(reconnectAction)
        binding.root.postDelayed(reconnectAction, WAIT_POLL_MS)
        if (networkCallback != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: android.net.Network,
                caps: android.net.NetworkCapabilities
            ) {
                val online = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (!online) return
                runOnUiThread {
                    if (networkCallback !== this) return@runOnUiThread
                    stopWaitingForNetwork()
                    showReconnectLabel("A reconectar…")
                    binding.root.postDelayed(reconnectAction, NETWORK_BACK_DELAY_MS)
                }
            }
        }
        networkCallback = callback
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            networkCallback = null
        }
    }

    private fun stopWaitingForNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        }
    }

    private fun onRebufferStuck() {
        val p = player ?: return
        if (hasPlayedOnce && p.playWhenReady && p.playbackState == Player.STATE_BUFFERING) {
            recoverFromConnectionLoss()
        }
    }

    private fun onConnectionRecovered() {
        reconnectAttempts = 0
        binding.root.removeCallbacks(reconnectAction)
        stopWaitingForNetwork()
        hideReconnectLabel()
    }

    private fun resetReconnect() {
        binding.root.removeCallbacks(reconnectAction)
        binding.root.removeCallbacks(rebufferWatchdogAction)
        stopWaitingForNetwork()
        reconnectAttempts = 0
        hasPlayedOnce = false
        hideReconnectLabel()
    }

    private fun showReconnectLabel(text: String) {
        binding.reconnectLabel.text = text
        binding.reconnectLabel.visibility = View.VISIBLE
    }

    private fun hideReconnectLabel() {
        binding.reconnectLabel.visibility = View.GONE
    }

    // ----------------------------------------------------------------------------------- EPG

    private fun updateEpgDisplay() {
        val channel = currentChannel ?: return
        binding.epgChannelName.text = channel.name
        val now = repository.currentProgramme(channel.tvgId)
        if (now == null) {
            binding.epgNow.text = "EPG indisponível"
            binding.epgProgress.progress = 0
            binding.epgNext.text = ""
            return
        }
        binding.epgNow.text = "${now.title} · ${timeFormat.format(now.startMillis)} — ${timeFormat.format(now.stopMillis)}"
        val total = (now.stopMillis - now.startMillis).coerceAtLeast(1)
        val elapsed = (System.currentTimeMillis() - now.startMillis).coerceIn(0, total)
        binding.epgProgress.progress = ((elapsed * 1000) / total).toInt()

        val next = repository.programmesFor(channel.tvgId).firstOrNull { it.startMillis >= now.stopMillis }
        binding.epgNext.text = if (next != null) "A seguir: ${next.title} · ${timeFormat.format(next.startMillis)}" else ""
    }

    // Remote "channel up/down" buttons, where the device/remote sends them — moves the current
    // selection in the still-visible list without needing to grab D-pad focus there first.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (currentChannel == null) return super.onKeyDown(keyCode, event)

        // Any remote press while fullscreen just brings the list and EPG back — it needs to be
        // visible again before a D-pad press can mean anything. Channel up/down are the
        // exception: they already have an obvious, unambiguous effect of their own even with
        // nothing on screen, so let them act immediately instead of being swallowed by this.
        if (isFullscreen && keyCode != KeyEvent.KEYCODE_CHANNEL_UP && keyCode != KeyEvent.KEYCODE_CHANNEL_DOWN &&
            isRemoteNavigationKey(keyCode)
        ) {
            exitFullscreenToSplit()
            return true
        }

        val list = if (showingFavorites) favoriteChannels else allChannels
        val index = list.indexOfFirst { it.tvgId == currentChannel?.tvgId && it.id == currentChannel?.id }
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (index > 0) playChannel(list[index - 1])
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (index in 0 until list.size - 1) playChannel(list[index + 1])
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun isRemoteNavigationKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_BACK -> true
        else -> false
    }

    companion object {
        private const val TV_BUFFER_SECONDS = 5
        // Grace period after the stream reaches READY (i.e. after the 5s buffer has filled and
        // it's genuinely playing) before the list and EPG strip get out of the way — just long
        // enough that going fullscreen doesn't feel like an abrupt cut.
        private const val FULLSCREEN_AFTER_READY_MS = 1_500L
        private val RECONNECT_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)
        private const val NETWORK_BACK_DELAY_MS = 1_000L
        private const val WAIT_POLL_MS = 20_000L
        private const val REBUFFER_EXTRA_MS = 20_000L
        private const val EPG_TICK_MS = 15_000L
    }
}
