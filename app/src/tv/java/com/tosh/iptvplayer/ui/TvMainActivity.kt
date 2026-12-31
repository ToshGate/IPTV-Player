package com.tosh.iptvplayer.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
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

    /** One entry per channel, holding all its qualities. */
    private var allChannels: List<TvChannel> = emptyList()
    private var favoriteNames: Set<String> = emptySet()
    private var showingFavorites = false
    /** The exact stream (channel + quality) being played. */
    private var currentChannel: Channel? = null
    private var qualityDialog: androidx.appcompat.app.AlertDialog? = null
    private val qualityPrefs by lazy { getSharedPreferences("tv_quality", MODE_PRIVATE) }
    /** Where the list goes back to after leaving a channel. */
    private var lastWatched: String? = null
    private var isFullscreen = false
    private var awaitingFirstChannels = true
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

    private lateinit var vpnBadge: TvVpnBadge

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = TvChannelAdapter(
            repository = repository,
            onClick = { onChannelClicked(it) },
            onToggleFavorite = { baseName ->
                val wasFavorite = favoriteNames.contains(baseName)
                lifecycleScope.launch {
                    repository.toggleFavorite(baseName)
                    Toast.makeText(
                        this@TvMainActivity,
                        if (wasFavorite) "Removido dos favoritos" else "Adicionado aos favoritos",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            favoriteNamesProvider = { favoriteNames },
            epgIdProvider = { epgIdFor(it) },
            isNowPlaying = { isCurrent(it) }
        )
        binding.recyclerChannels.layoutManager = LinearLayoutManager(this)
        binding.recyclerChannels.adapter = adapter
        // Change animations swap the row views too, which also loses the focus.
        binding.recyclerChannels.itemAnimator = null

        vpnBadge = TvVpnBadge(
            this, (application as IptvApplication).vpnRepository,
            binding.btnVpn, binding.vpnLocationLabel, binding.vpnIcon,
            onRouteChanged = {
                // The stream still hangs on the old route: open it again through the new one.
                currentChannel?.let { startPlayback(it.streamUrl, resuming = true) }
            }
        )
        binding.btnQuality.setOnClickListener { showQualityDialog() }
        binding.btnShowAll.setOnClickListener { setShowingFavorites(false) }
        binding.btnShowFavorites.setOnClickListener { setShowingFavorites(true) }
        binding.btnSettings.setOnClickListener {
            startActivity(android.content.Intent(this, TvSettingsActivity::class.java))
        }

        binding.emptyState.setOnClickListener {
            if (!showingFavorites) startActivity(android.content.Intent(this, TvRemoteSetupActivity::class.java))
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    exitFullscreenToSplit()
                } else if (currentChannel != null) {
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
                allChannels = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    TvChannel.group(channels)
                }
                refreshList()
                updateQualityButton()
            }
        }
        lifecycleScope.launch {
            repository.observeFavoriteNames().collect { names ->
                favoriteNames = names
                if (showingFavorites) refreshList()
                adapter?.refreshRows()
            }
        }

        // Same automatic check as the phone app's own screens: runs on this screen's creation,
        // harmless no-op if the configured interval hasn't elapsed yet.
        lifecycleScope.launch {
            runCatching {
                repository.refreshAllEpg()
                adapter?.refreshRows()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vpnBadge.start()
        // Back from Definições/Home/standby with a channel selected: start it again from the live
        // edge. The box may still be reconnecting to the network, hence resuming = true.
        currentChannel?.let {
            binding.root.post(epgTickAction)
            startPlayback(it.streamUrl, resuming = true)
        }
    }

    override fun onResume() {
        super.onResume()
        // Rows read the EPG while being drawn, so catch up with a sync done in Definições.
        adapter?.refreshRows()
        if (!isFullscreen) focusChannelList()
    }

    override fun onStop() {
        super.onStop()
        vpnBadge.stop()
        // A TV app in the background has no reason to keep decoding/streaming — unlike the
        // phone app there's no PiP concept here to keep it visible. Released (not paused), so the
        // connection doesn't count against the provider's limit; onStart() brings it back.
        cancelFullscreenTransition()
        qualityDialog?.dismiss()
        stopPlayback()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelFullscreenTransition()
        stopPlayback()
    }

    private fun visibleChannels(): List<TvChannel> =
        if (showingFavorites) allChannels.filter { it.baseName in favoriteNames } else allChannels

    /** Same channel in any quality, also after a sync has replaced the rows. */
    private fun isCurrent(channel: TvChannel): Boolean =
        currentChannel?.let { ChannelGrouping.baseName(it.name) == channel.baseName } ?: false

    private fun currentRow(): TvChannel? = allChannels.firstOrNull { isCurrent(it) }

    // -------------------------------------------------------------------------------- Quality

    /** The quality last chosen for this channel or, the first time, the same one the phone app
     * would pick (one with EPG if there is any). */
    private fun preferredVariant(row: TvChannel): Channel {
        val saved = qualityPrefs.getString(row.baseName, null)
        val index = row.qualityLabels.indexOf(saved)
        if (index >= 0) return row.variants[index]
        return row.variants.find { repository.hasEpg(it.tvgId) }
            ?: row.variants.find { !it.tvgId.isNullOrBlank() }
            ?: row.variants.first()
    }

    /** Providers often tag only one of the qualities with an EPG id; it's valid for all of them. */
    private fun epgIdFor(row: TvChannel): String? {
        val own = preferredVariant(row).tvgId
        return if (repository.hasEpg(own)) own else row.variants.firstOrNull { repository.hasEpg(it.tvgId) }?.tvgId ?: own
    }

    private fun updateQualityButton() {
        val channel = currentChannel ?: return
        val row = currentRow()
        val hasChoice = row != null && row.variants.size > 1
        binding.btnQuality.visibility = if (hasChoice) View.VISIBLE else View.GONE
        if (hasChoice) {
            binding.btnQuality.text = getString(com.tosh.iptvplayer.R.string.tv_quality_button, row!!.labelOf(channel) ?: "?")
        }
    }

    private fun showQualityDialog() {
        val row = currentRow() ?: return
        val playing = currentChannel ?: return
        if (row.variants.size < 2 || qualityDialog != null) return
        // The list and this menu must not disappear under the person's fingers.
        cancelFullscreenTransition()
        val checked = row.variants.indexOfFirst { it.streamUrl == playing.streamUrl && it.name == playing.name }
        val dp = resources.displayMetrics.density
        // Own rows instead of the dialog's built-in list: its focus highlight is too faint to
        // follow from a sofa, while these look and behave like every other row in the app.
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
        }
        row.qualityLabels.forEachIndexed { index, label ->
            rows.addView(android.widget.TextView(this).apply {
                text = if (index == checked) "$label  ✓" else label
                textSize = 18f
                setTextColor(getColorStateList(com.tosh.iptvplayer.R.color.tv_text))
                setBackgroundResource(com.tosh.iptvplayer.R.drawable.bg_tv_row_focus)
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
                isFocusable = true
                setOnClickListener {
                    qualityDialog?.dismiss()
                    qualityPrefs.edit().putString(row.baseName, label).apply()
                    if (index != checked) playChannel(row, row.variants[index])
                }
            })
        }
        qualityDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this, com.tosh.iptvplayer.R.style.CustomDarkDialog)
            .setTitle(getString(com.tosh.iptvplayer.R.string.tv_quality_title, row.baseName))
            .setView(android.widget.ScrollView(this).apply {
                isFocusable = false
                addView(rows)
            })
            .setOnDismissListener { qualityDialog = null }
            .show()
        // Once laid out: a view without a size yet refuses focus.
        rows.post { rows.getChildAt(checked.coerceAtLeast(0)).requestFocus() }
    }

    /** Puts the D-pad focus on the channel being watched, or on the list's own choice. */
    private fun focusChannelList() {
        val list = binding.recyclerChannels
        val target = currentChannel?.let { ChannelGrouping.baseName(it.name) } ?: lastWatched
        val index = adapter?.currentList?.indexOfFirst { it.baseName == target } ?: -1
        if (index >= 0) list.scrollToPosition(index)
        list.postDelayed({
            if (isFullscreen) return@postDelayed
            // No channels yet: start on the "configure" button (only focusable once laid out).
            if (binding.emptyState.visibility == View.VISIBLE && binding.emptyState.requestFocus()) return@postDelayed
            val row = if (index >= 0) list.findViewHolderForAdapterPosition(index)?.itemView else null
            if (row == null || !row.requestFocus()) list.requestFocus()
        }, FOCUS_AFTER_LAYOUT_MS)
    }

    private fun restoreFocusNear(position: Int) {
        val list = binding.recyclerChannels
        if (isFullscreen || (list.hasFocus() && list.findFocus() !== list)) return
        val count = adapter?.itemCount ?: 0
        if (count == 0) {
            (if (showingFavorites) binding.btnShowFavorites else binding.emptyState).requestFocus()
            return
        }
        val target = position.coerceAtMost(count - 1)
        list.scrollToPosition(target)
        list.post { list.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
    }

    /** OK on the channel already playing goes (back) to fullscreen instead of restarting it. */
    private fun onChannelClicked(channel: TvChannel) {
        val state = player?.playbackState
        // Also while it's refilling the buffer; not after a failure, where OK means "try again".
        val alive = hasPlayedOnce && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)
        if (isCurrent(channel) && alive) {
            cancelFullscreenTransition()
            enterFullscreen()
        } else {
            playChannel(channel)
        }
    }

    private fun setShowingFavorites(value: Boolean) {
        showingFavorites = value
        binding.btnShowAll.setTextColor(getColorStateList(if (!value) com.tosh.iptvplayer.R.color.tv_text else com.tosh.iptvplayer.R.color.tv_text_muted))
        binding.btnShowAll.setTypeface(null, if (!value) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        binding.btnShowFavorites.setTextColor(getColorStateList(if (value) com.tosh.iptvplayer.R.color.tv_text else com.tosh.iptvplayer.R.color.tv_text_muted))
        binding.btnShowFavorites.setTypeface(null, if (value) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        refreshList()
    }

    private fun refreshList() {
        val list = visibleChannels()
        val wasHidden = binding.recyclerChannels.visibility != View.VISIBLE
        val hadFocus = binding.recyclerChannels.hasFocus()
        val focusedPosition = binding.root.findFocus()
            ?.let { binding.recyclerChannels.findContainingViewHolder(it) }?.bindingAdapterPosition ?: -1
        adapter?.submitList(list) {
            // The focused row itself is gone (removed from Favoritos): move on to its neighbour, or
            // to the tab once none are left, instead of wherever the system would jump to.
            if (hadFocus && focusedPosition >= 0) binding.recyclerChannels.post { restoreFocusNear(focusedPosition) }
        }
        val empty = list.isEmpty()
        binding.emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        binding.emptyState.isFocusable = !showingFavorites
        binding.emptyState.text = getString(
            if (showingFavorites) com.tosh.iptvplayer.R.string.tv_no_favorites else com.tosh.iptvplayer.R.string.tv_no_channels
        )
        // A background sync can land here while fullscreen: only the stream may be visible then.
        binding.recyclerChannels.visibility = if (empty || isFullscreen) View.GONE else View.VISIBLE
        if (isFullscreen) binding.emptyState.visibility = View.GONE
        if (empty && !showingFavorites && !isFullscreen && currentChannel == null) focusChannelList()
        // At startup the list only fills up after onResume() asked for focus. Without this the
        // remote would start on nothing (or on the header) instead of on the first channel.
        if (!empty && !isFullscreen && !hadFocus && (awaitingFirstChannels || (wasHidden && binding.root.findFocus() == null))) {
            awaitingFirstChannels = false
            focusChannelList()
        }
    }

    // ---------------------------------------------------------------------------------- Layout

    private fun showBrowseOnly() {
        lastWatched = currentChannel?.let { ChannelGrouping.baseName(it.name) }
        currentChannel = null
        isFullscreen = false
        cancelFullscreenTransition()
        binding.header.visibility = View.VISIBLE
        binding.playerSection.visibility = View.GONE
        adapter?.compact = false
        setWeight(binding.recyclerChannels, 1f)
        adapter?.refreshRows()
        refreshList()
        focusChannelList()
    }

    private fun showSplitView() {
        isFullscreen = false
        adapter?.compact = true
        binding.header.visibility = View.VISIBLE
        refreshList()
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
        binding.emptyState.visibility = View.GONE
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
        adapter?.refreshRows()
        focusChannelList()
    }

    private fun setWeight(view: View, weight: Float) {
        val lp = view.layoutParams as LinearLayout.LayoutParams
        lp.width = 0
        lp.weight = weight
        view.layoutParams = lp
    }

    // ------------------------------------------------------------------------------- Playback

    private fun playChannel(row: TvChannel, channel: Channel = preferredVariant(row)) {
        // Clears any transition still pending from whatever was playing before — otherwise a
        // fast channel switch could let the OLD channel's delayed callback fire after this one
        // has already taken over, going fullscreen before the new stream is even ready.
        cancelFullscreenTransition()
        currentChannel = channel
        // Always back to the split view for a newly (re)started stream, even when switching
        // channels from inside fullscreen — the person should see what they switched to before
        // it goes full screen again a few seconds later.
        showSplitView()
        adapter?.refreshRows()
        updateEpgDisplay()
        focusChannelList()
        startPlayback(channel.streamUrl)
    }

    /** [resuming]: this stream was already playing before the app went to the background, so a
     * connection error is retried even before it plays again. */
    private fun startPlayback(streamUrl: String, resuming: Boolean = false) {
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
        // Without it the box's screensaver starts in the middle of a programme.
        binding.playerView.keepScreenOn = true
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
                if ((hasPlayedOnce || resuming) && isRecoverableError(error)) {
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
        binding.playerView.keepScreenOn = false
        binding.root.removeCallbacks(epgTickAction)
    }

    private fun releasePlayer() {
        binding.playerView.player = null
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
        val row = currentRow()
        val epgId = row?.let { epgIdFor(it) } ?: channel.tvgId
        binding.epgChannelName.text = row?.baseName ?: channel.name
        updateQualityButton()
        val now = repository.currentProgramme(epgId)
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

        val next = repository.programmesFor(epgId).firstOrNull { it.startMillis >= now.stopMillis }
        binding.epgNext.text = if (next != null) "A seguir: ${next.title} · ${timeFormat.format(next.startMillis)}" else ""
    }

    // Remote "channel up/down" buttons, where the device/remote sends them — moves the current
    // selection in the still-visible list without needing to grab D-pad focus there first.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // While only browsing, right is a shortcut to the header, which would otherwise be a long
        // way up from the middle of a list with hundreds of channels.
        if (currentChannel == null && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && binding.recyclerChannels.hasFocus()) {
            binding.btnVpn.requestFocus()
            return true
        }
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

        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (isFullscreen) exitFullscreenToSplit()
            showQualityDialog()
            return true
        }
        // Explicit, because the button isn't level with most rows and the system's own search
        // would rather jump to the header.
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && binding.recyclerChannels.hasFocus() &&
            binding.btnQuality.visibility == View.VISIBLE
        ) {
            binding.btnQuality.requestFocus()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && binding.btnQuality.hasFocus()) {
            focusChannelList()
            return true
        }

        val list = visibleChannels()
        val index = list.indexOfFirst { isCurrent(it) }
        when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (index in 0 until list.size - 1) playChannel(list[index + 1])
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (index > 0) playChannel(list[index - 1])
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
        private const val FOCUS_AFTER_LAYOUT_MS = 50L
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
