package com.tosh.iptvplayer.ui

import android.app.PictureInPictureParams
import android.content.Context
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.launch
import com.tosh.iptvplayer.IptvApplication
import com.tosh.iptvplayer.R
import com.tosh.iptvplayer.databinding.ActivityPlayerBinding
import com.tosh.iptvplayer.util.PlayerGestureController

class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null
    private val repository by lazy { (application as IptvApplication).repository }
    private var sessionStartTime: Long = 0
    private var currentStreamUrl: String? = null
    private var qualityNames: List<String> = emptyList()
    private var qualityUrls: List<String> = emptyList()
    private var qualityIds: List<String> = emptyList()
    private var selectedQualityIndex = 0
    private var currentProgrammes: List<com.tosh.iptvplayer.model.EpgProgramme> = emptyList()
    private var isScreenLocked = false
    private lateinit var gestureController: PlayerGestureController
    // Kept at class level (not local to setupPlayer()) so the PREVIOUS client's connections can
    // be explicitly torn down before/when replacing it — see closeHttpClient(). Left as a plain
    // local variable, a stale client's pooled connection to the stream server can otherwise
    // linger open for minutes (OkHttp's default keep-alive) after the channel/player is gone,
    // which some IPTV providers read as "still connected" and use to lock that IP out of
    // starting a new stream in the meantime — most noticeable switching VPN on/off or between
    // networks, since each switch looks like a distinct client to the server either way.
    private var httpClient: okhttp3.OkHttpClient? = null

    // --- Automatic reconnection after a network failure ------------------------------------
    // For a live progressive stream ExoPlayer keeps retrying a broken connection for only about
    // 15 seconds, then raises a fatal error and goes idle on the last frame — and nothing brought
    // it back once the network returned. So connection-type errors (and a rebuffer that never
    // ends) are recovered here: if the device is offline we wait for the network, and if it is
    // online but the stream is unreachable we retry a few times with backoff, then give up.
    private var reconnectAttempts = 0
    private var hasPlayedOnce = false
    private var lastErrorName = ""
    private var rebufferWatchdogMs = 30_000L
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val reconnectAction = Runnable { reconnectNow() }
    private val rebufferWatchdogAction = Runnable { onRebufferStuck() }

    private val updateProgressAction = object : Runnable {
        override fun run() {
            updateProgress()
            binding.root.postDelayed(this, 1000)
        }
    }

    private val hideControlsAction = Runnable { hideControls() }
    private val hideUnlockAction = Runnable { hideUnlockButton() }

    private var hideIndicatorRunnable: Runnable? = null
    private var isActivityResumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)

        // Make the window genuinely edge-to-edge (content draws behind where system bars would
        // be), rather than just hiding the bars and leaving the system to still reserve/inset
        // space for them asymmetrically depending on the device. Needed alongside the insets
        // controller calls below for landscape fullscreen to be evenly centered on phones.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)

        setContentView(binding.root)

        // Going edge-to-edge (above) means the system no longer automatically keeps our content
        // clear of the status/navigation bars — we have to do that ourselves now. Pad the header
        // by the status bar's height when it's visible (portrait) and the EPG panel by the
        // navigation bar's height at the bottom; both naturally become 0 once those bars are
        // hidden in landscape fullscreen, so this doesn't fight the immersive video layout.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.headerBar.updatePadding(top = systemBars.top)
            binding.epgContainer.updatePadding(bottom = systemBars.bottom)
            insets
        }

        // Let the video draw fully behind/around the display cutout (camera punch-hole) instead
        // of the system reserving space only on the side the cutout happens to land on when
        // rotated to landscape. Without this, the reserved space pushes the video off-center —
        // fine on tablets (usually no cutout, or centered), visibly wrong on phones with a
        // corner/edge punch-hole camera.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }

        // Registered here (not onStart/onStop) deliberately: in PiP the window can briefly go
        // through its own visibility/onStop cycle for unrelated reasons moments before the
        // screen actually turns off, which was unregistering this too early and missing the real
        // screen-off broadcast entirely. Living for the whole Activity lifetime avoids that race.
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )

        loadChannel(intent)
        setupGestures()
        updateLayoutForOrientation(resources.configuration.orientation, false)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnPip.setOnClickListener {
            showControls()
            enterPip()
        }

        binding.btnQuality.setOnClickListener {
            showControls()
            showSettingsPopup(it)
        }

        binding.btnFullscreen.setOnClickListener {
            showControls()
            val currentOrientation = resources.configuration.orientation
            requestedOrientation = if (currentOrientation == Configuration.ORIENTATION_PORTRAIT) {
                // SENSOR_LANDSCAPE (not plain LANDSCAPE) — plain LANDSCAPE locks to one fixed
                // direction, so physically flipping the phone to the other landscape orientation
                // (e.g. volume buttons swapping sides) wouldn't rotate the video to match. The
                // sensor variant stays within the landscape family but follows the device.
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        binding.btnExitFullscreen.setOnClickListener {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        binding.btnPlayPause.setOnClickListener {
            showControls()
            player?.let {
                when {
                    it.isPlaying -> it.pause()
                    // Dead after an error (e.g. reconnecting gave up): play tries again.
                    it.playbackState == androidx.media3.common.Player.STATE_IDLE && it.playerError != null -> {
                        it.playWhenReady = true
                        reconnectAttempts = 0
                        reconnectNow()
                    }
                    else -> it.play()
                }
            }
        }

        binding.btnLive.setOnClickListener {
            showControls()
            reloadStream()
        }

        binding.videoSeekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    showControls()
                    player?.seekTo(progress.toLong())
                }
            }
            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {
                binding.root.removeCallbacks(hideControlsAction)
            }
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {
                showControls()
            }
        })

        binding.playerView.setOnClickListener {
            if (isScreenLocked) {
                if (binding.btnUnlock.visibility == android.view.View.VISIBLE) {
                    hideUnlockButton()
                } else {
                    showUnlockButton()
                }
                return@setOnClickListener
            }
            if (binding.controlsOverlay.visibility == android.view.View.VISIBLE) {
                hideControls()
            } else {
                showControls()
            }
        }

        binding.btnLock.setOnClickListener { lockScreen() }
        binding.btnUnlock.setOnClickListener { unlockScreen() }

        // Show controls initially
        showControls()
    }

    private fun lockScreen() {
        isScreenLocked = true
        gestureController.enabled = false
        binding.root.removeCallbacks(hideControlsAction)
        binding.controlsOverlay.visibility = android.view.View.GONE
        showUnlockButton()
    }

    private fun unlockScreen() {
        isScreenLocked = false
        gestureController.enabled = true
        binding.root.removeCallbacks(hideUnlockAction)
        binding.btnUnlock.visibility = android.view.View.GONE
        showControls()
    }

    private fun showUnlockButton() {
        binding.root.removeCallbacks(hideUnlockAction)
        binding.btnUnlock.animate()
            .alpha(1f)
            .setDuration(300)
            .withStartAction { binding.btnUnlock.visibility = android.view.View.VISIBLE }
            .start()
        binding.root.postDelayed(hideUnlockAction, 5000)
    }

    private fun hideUnlockButton() {
        binding.btnUnlock.animate()
            .alpha(0f)
            .setDuration(500)
            .withEndAction { binding.btnUnlock.visibility = android.view.View.GONE }
            .start()
    }

    private fun showControls() {
        binding.root.removeCallbacks(hideControlsAction)
        binding.controlsOverlay.animate()
            .alpha(1f)
            .setDuration(300)
            .withStartAction { binding.controlsOverlay.visibility = android.view.View.VISIBLE }
            .start()
        binding.root.postDelayed(hideControlsAction, 5000)
    }

    private fun hideControls() {
        dismissSettingsPopup()
        dismissQualityPopup()
        binding.controlsOverlay.animate()
            .alpha(0f)
            .setDuration(500)
            .withEndAction { binding.controlsOverlay.visibility = android.view.View.GONE }
            .start()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // With singleTask launch mode, opening another channel while this one is showing (in PiP
        // or otherwise) reuses this same Activity instead of stacking a second player on top.
        // Without setIntent(), getIntent()/`intent` would keep returning the OLD extras.
        setIntent(intent)
        loadChannel(intent)
        showControls()
    }

    /** (Re)loads whichever channel/quality the given intent points to: swaps the playing
     * stream, title, quality list and EPG panel. Safe to call again on an existing instance
     * (e.g. via onNewIntent) — releases the previous player before starting the new one. */
    private fun loadChannel(intent: android.content.Intent) {
        val channelName = intent.getStringExtra(EXTRA_CHANNEL_NAME).orEmpty()
        val streamUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty()
        val tvgId = intent.getStringExtra(EXTRA_TVG_ID)
        qualityNames = intent.getStringArrayListExtra(EXTRA_QUALITY_NAMES).orEmpty()
        qualityUrls = intent.getStringArrayListExtra(EXTRA_QUALITY_URLS).orEmpty()
        qualityIds = intent.getStringArrayListExtra(EXTRA_QUALITY_IDS).orEmpty()
        selectedQualityIndex = qualityUrls.indexOf(streamUrl).coerceAtLeast(0)

        // Reopening the exact same stream that's already loaded (e.g. tapping the channel
        // that's currently playing in PiP) should just bring the player back to the normal
        // view — not restart playback from scratch.
        val isSameStream = streamUrl.isNotBlank() && streamUrl == currentStreamUrl && player != null

        currentStreamUrl = streamUrl
        binding.channelNameLabel.text = channelName
        // Always visible now — it opens a settings menu (quality + PiP toggle), not just the
        // quality picker, so it's relevant even for a single-quality channel.
        binding.btnQuality.visibility = android.view.View.VISIBLE
        updatePipButtonVisibility()

        if (!isSameStream) {
            player?.release()
            setupPlayer(streamUrl)
        } else {
            // Reopening the same channel after it was paused (e.g. we paused it when the PiP
            // window was dismissed) should resume playback, not sit there silently paused.
            player?.play()
        }
        setupEpgPanel(tvgId)
    }

    private fun isRecoverableError(error: androidx.media3.common.PlaybackException): Boolean =
        when (error.errorCode) {
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT,
            androidx.media3.common.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> true
            // Bad HTTP status (401/403/404/5xx), unsupported formats, etc.: retrying can't fix
            // these, and for a provider that limits streams per IP it could make things worse.
            else -> false
        }

    private fun hasInternet(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Entry point for anything that means "the connection to the stream is gone". */
    private fun recoverFromConnectionLoss() {
        val p = player ?: return
        // Paused by the person, or by the screen turning off: don't contact the server on our
        // own — pressing play brings the stream back (see the play button).
        if (!p.playWhenReady) return
        binding.root.removeCallbacks(rebufferWatchdogAction)

        if (!hasInternet()) {
            showReconnectLabel("Sem ligação. A aguardar pela rede…")
            waitForNetwork()
            return
        }
        if (reconnectAttempts >= RECONNECT_DELAYS_MS.size) {
            giveUpReconnecting()
            return
        }
        showReconnectLabel("A reconectar…")
        scheduleReconnect(RECONNECT_DELAYS_MS[reconnectAttempts])
        reconnectAttempts++
    }

    private fun scheduleReconnect(delayMs: Long) {
        binding.root.removeCallbacks(reconnectAction)
        binding.root.postDelayed(reconnectAction, delayMs)
    }

    private fun reconnectNow() {
        val p = player ?: return
        stopWaitingForNetwork()
        binding.root.removeCallbacks(reconnectAction)
        if (!p.playWhenReady) {
            hideReconnectLabel()
            return
        }
        // Pooled connections are dead sockets after an outage; reusing one would just fail the
        // first request again.
        httpClient?.connectionPool?.evictAll()
        // prepare() only acts on an idle player. After a fatal error it already is; a rebuffer
        // that never ends (watchdog) needs an explicit stop() first.
        if (p.playbackState != androidx.media3.common.Player.STATE_IDLE) p.stop()
        p.seekToDefaultPosition()
        p.prepare()
    }

    /** Offline: reconnect as soon as the network is back, and also poll slowly in case the system
     * never reports the network as "validated" (captive portals, restrictive DNS) although the
     * stream itself is reachable. */
    private fun waitForNetwork() {
        scheduleReconnect(WAIT_POLL_MS)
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
                // Delivered on a ConnectivityManager thread.
                runOnUiThread {
                    if (networkCallback !== this) return@runOnUiThread
                    stopWaitingForNetwork()
                    showReconnectLabel("A reconectar…")
                    // Let DNS and the route settle before the first attempt.
                    scheduleReconnect(NETWORK_BACK_DELAY_MS)
                }
            }
        }
        networkCallback = callback
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            networkCallback = null // the slow poll above still covers this case
        }
    }

    private fun stopWaitingForNetwork() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        }
    }

    /** Only counts once the channel has played: a rebuffer during the very first fill can
     * legitimately take as long as the chosen buffer. */
    private fun onRebufferStuck() {
        val p = player ?: return
        if (hasPlayedOnce && p.playWhenReady &&
            p.playbackState == androidx.media3.common.Player.STATE_BUFFERING
        ) {
            recoverFromConnectionLoss()
        }
    }

    private fun onConnectionRecovered() {
        reconnectAttempts = 0
        binding.root.removeCallbacks(reconnectAction)
        stopWaitingForNetwork()
        hideReconnectLabel()
    }

    private fun giveUpReconnecting() {
        reconnectAttempts = 0
        hideReconnectLabel()
        val detail = if (lastErrorName.isNotEmpty()) " ($lastErrorName)" else ""
        android.widget.Toast.makeText(
            this,
            "Não foi possível reconectar ao canal$detail. Toca em reproduzir para tentar outra vez.",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }

    private fun showReconnectLabel(text: String) {
        binding.reconnectLabel.text = text
        binding.reconnectLabel.visibility = android.view.View.VISIBLE
    }

    private fun hideReconnectLabel() {
        binding.reconnectLabel.visibility = android.view.View.GONE
    }

    private fun resetReconnect() {
        binding.root.removeCallbacks(reconnectAction)
        binding.root.removeCallbacks(rebufferWatchdogAction)
        stopWaitingForNetwork()
        reconnectAttempts = 0
        hasPlayedOnce = false
        hideReconnectLabel()
    }

    /** Explicitly evicts pooled connections and shuts down the dispatcher for the current
     * httpClient, if any — see the field's own comment for why this matters. Safe to call
     * whenever a client is about to be replaced or is no longer needed. */
    private fun closeHttpClient() {
        httpClient?.let { client ->
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
        httpClient = null
    }

    private fun setupPlayer(streamUrl: String) {
        val bufferSettings = repository.getEffectiveBufferSettings()
        resetReconnect()
        // Longest a rebuffer should take (refilling to the after-rebuffer threshold) plus margin.
        rebufferWatchdogMs = bufferSettings.bufferForPlaybackAfterRebufferMs + REBUFFER_EXTRA_MS
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufferSettings.minBufferMs,
                bufferSettings.maxBufferMs,
                bufferSettings.bufferForPlaybackMs,
                bufferSettings.bufferForPlaybackAfterRebufferMs
            )
            .build()

        // Some IPTV providers silently refuse/hang connections from clients whose User-Agent
        // they don't recognize, rather than returning a clear error — which looks exactly like
        // "never starts" with no explanation. Identifying as a common, widely-whitelisted client
        // (VLC) avoids that with providers that gate on this.
        //
        // NOTE: previously also sent Referer/Origin guessed from the stream URL's own host, to
        // cover providers that check those. Reverted: that guess isn't reliable (stream segments
        // are often served from a different CDN host than the provider's actual portal domain,
        // which is what they may really be checking against), and it coincided with a 403 on a
        // channel that may have worked fine without it. Without a way to test against real
        // provider infrastructure, sending a guessed header that might be wrong is worse than
        // sending none.
        closeHttpClient()
        val newHttpClient = okhttp3.OkHttpClient.Builder().build()
        httpClient = newHttpClient
        val dataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(newHttpClient)
            .setUserAgent("VLC/3.0.18 LibVLC/3.0.18")
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            // Media3 1.9.0+ changed two defaults that would alter behaviour here, so both are
            // pinned to what this app always had: (1) a wake lock is now held by default, which
            // needs the WAKE_LOCK permission this app doesn't declare — NONE keeps the old
            // behaviour (the screen is already kept on via keepScreenOn below); (2) the player
            // now raises a fatal error if it sits in READY without progressing for 10s. Some
            // IPTV feeds freeze for close to that long before recovering on their own (as they
            // did on older versions), so this gives them a much longer grace period rather than
            // turning a recoverable freeze into a hard stop.
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_NONE)
            .setStuckPlayingDetectionTimeoutMs(60_000)
            .build()
        binding.playerView.player = exoPlayer
        binding.playerView.useController = false // we draw our own minimal controls overlay
        binding.playerView.keepScreenOn = true

        exoPlayer.addListener(object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                binding.btnPlayPause.setImageResource(
                    if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                )
            }

            override fun onPlaybackStateChanged(state: Int) {
                binding.root.removeCallbacks(rebufferWatchdogAction)
                when (state) {
                    androidx.media3.common.Player.STATE_READY -> {
                        hasPlayedOnce = true
                        onConnectionRecovered()
                    }
                    androidx.media3.common.Player.STATE_BUFFERING ->
                        if (hasPlayedOnce) binding.root.postDelayed(rebufferWatchdogAction, rebufferWatchdogMs)
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                lastErrorName = error.errorCodeName
                // Only after the channel has played once: before that, a connection error means
                // a wrong address or a server that's down, and the person should be told right
                // away instead of watching "reconnecting" for half a minute.
                if (hasPlayedOnce && isRecoverableError(error)) {
                    recoverFromConnectionLoss()
                    return
                }
                // Surface the real reason instead of the stream just silently never starting —
                // this is exactly what's needed to tell "codec not supported" apart from a
                // network/auth/timeout problem.
                val causeMessage = error.cause?.message.orEmpty()
                val message = when {
                    causeMessage.contains("#EXTM3U", ignoreCase = true) ->
                        "Este stream não devolveu uma playlist válida — o servidor pode estar a bloquear o pedido ou o link estar errado/expirado."
                    causeMessage.contains("403") ->
                        "O servidor recusou o pedido (403). O link pode ter expirado, exigir autenticação diferente, ou estar bloqueado para esta ligação/região."
                    causeMessage.contains("404") ->
                        "Stream não encontrado (404). O link deste canal pode estar errado ou já não existir."
                    else ->
                        "Erro ao reproduzir: ${error.errorCodeName} — ${error.message}"
                }
                android.widget.Toast.makeText(this@PlayerActivity, message, android.widget.Toast.LENGTH_LONG).show()
            }
        })

        exoPlayer.setMediaItem(buildMediaItem(streamUrl, bufferSettings))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        player = exoPlayer
        sessionStartTime = System.currentTimeMillis()
    }

    private fun setupGestures() {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        gestureController = PlayerGestureController(this, audioManager)

        gestureController.onBrightnessChanged = { percent ->
            showIndicator(R.drawable.ic_gesture_brightness, percent)
        }
        gestureController.onVolumeChanged = { percent ->
            showIndicator(R.drawable.ic_gesture_volume, percent)
        }
        gestureController.onGestureEnd = {
            binding.gestureIndicator.postDelayed({
                binding.gestureIndicator.visibility = android.view.View.GONE
            }, 500)
        }
        gestureController.attachTo(binding.playerView)
    }

    private fun showIndicator(iconRes: Int, percent: Int) {
        binding.gestureIndicator.visibility = android.view.View.VISIBLE
        binding.gestureIndicatorIcon.setImageResource(iconRes)
        binding.gestureIndicatorValue.text = "$percent%"
        binding.gestureIndicatorBar.progress = percent
    }

    private fun setupEpgPanel(tvgId: String?) {
        // Make sure the disk-persisted EPG has actually been loaded into memory before reading
        // it — restoreEpgCacheFromDisk() normally runs from MainActivity on app open, but that's
        // a separate, independently-timed coroutine; if a channel is opened quickly enough, it
        // can still be in flight, and programmesFor() would silently read an empty cache. This
        // guarantees it's ready first (the call is cheap/idempotent if already loaded).
        lifecycleScope.launch {
            repository.restoreEpgCacheFromDisk()
            renderEpgPanel(repository.programmesFor(tvgId))
        }
    }

    private fun renderEpgPanel(programmes: List<com.tosh.iptvplayer.model.EpgProgramme>) {
        currentProgrammes = programmes
        updateFullscreenProgramLabel(resources.configuration.orientation)

        if (programmes.isEmpty()) {
            binding.epgEmptyLabel.visibility = android.view.View.VISIBLE
            binding.epgList.visibility = android.view.View.GONE
        } else {
            binding.epgEmptyLabel.visibility = android.view.View.GONE
            binding.epgList.visibility = android.view.View.VISIBLE
            val layoutManager = LinearLayoutManager(this)
            binding.epgList.layoutManager = layoutManager
            binding.epgList.adapter = EpgAdapter(programmes)

            // Scroll to current programme with a small delay to ensure layout is ready
            binding.epgList.post {
                val now = System.currentTimeMillis()
                val currentIndex = programmes.indexOfFirst { now in it.startMillis until it.stopMillis }
                if (currentIndex != -1) {
                    layoutManager.scrollToPositionWithOffset(currentIndex, 0)
                }
            }
        }
    }

    /** Current programme name shown over the video — only in fullscreen/landscape, where the
     * header (which normally shows the channel name) is hidden. Re-evaluated both when fresh EPG
     * data arrives and whenever the orientation changes, so rotating mid-viewing updates it too. */
    private fun updateFullscreenProgramLabel(orientation: Int) {
        val now = System.currentTimeMillis()
        val current = currentProgrammes.firstOrNull { now in it.startMillis until it.stopMillis }
        val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        if (current == null || !isLandscape) {
            binding.fullscreenProgramLabel.visibility = android.view.View.GONE
        } else {
            binding.fullscreenProgramLabel.text = current.title
            binding.fullscreenProgramLabel.visibility = android.view.View.VISIBLE
            // Marquee only actually animates once the TextView is marked "selected".
            binding.fullscreenProgramLabel.isSelected = true
        }
    }

    private fun enterPip() {
        if (supportsPip()) {
            val aspectRatio = Rational(16, 9)
            val videoBounds = android.graphics.Rect()
            binding.playerView.getGlobalVisibleRect(videoBounds)
            val paramsBuilder = PictureInPictureParams.Builder()
                .setAspectRatio(aspectRatio)
            if (!videoBounds.isEmpty) {
                paramsBuilder.setSourceRectHint(videoBounds)
            }
            // Throws on some devices/states instead of returning false; never worth a crash.
            runCatching { enterPictureInPictureMode(paramsBuilder.build()) }
        }
    }

    /** Low-memory devices can run Android 8+ without PiP, and asking for it there throws. */
    private fun supportsPip(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Auto-enter floating (PiP) mode when the user leaves the app while a channel is playing,
        // enabling multitasking instead of stopping playback — unless the user has disabled PiP
        // entirely in the player's settings menu.
        if (player?.isPlaying == true && repository.isPipEnabled()) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        updateLayoutForOrientation(newConfig.orientation, isInPictureInPictureMode)

        if (!isInPictureInPictureMode) {
            // We just left PiP — but that happens both when the user taps it to expand back to
            // fullscreen (onResume follows right away, should keep playing) *and* when the PiP
            // window is swiped away/dismissed (on some devices this only hides the floating
            // window without promptly calling onStop()/finishing the Activity, so relying on
            // those alone wasn't catching it). Give it a brief moment to see which one this is:
            // if we're still not resumed shortly after, treat it as genuinely closed — stop the
            // stream itself (not just mute it) and close this screen, same as pressing back.
            binding.root.postDelayed({
                if (!isActivityResumed) {
                    player?.stop()
                    finish()
                }
            }, 300)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Deferred to the next frame: right when this callback fires, the window may not have
        // fully committed its new post-rotation pixel bounds yet on every device, so measuring/
        // laying out the video immediately here can lock in a stale, too-narrow width — showing
        // up as the video being off-center. Posting lets that settle first.
        binding.root.post {
            updateLayoutForOrientation(newConfig.orientation, isInPictureInPictureModeCompat())
        }
    }

    private fun updateLayoutForOrientation(orientation: Int, isPip: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (isPip) {
            binding.controlsOverlay.visibility = android.view.View.GONE
            binding.headerBar.visibility = android.view.View.GONE
            binding.epgContainer.visibility = android.view.View.GONE
            // The video was likely sized to the fixed 220dp portrait height before entering PiP.
            // Without expanding it to fill the whole window, the system shrinks the *entire*
            // window (including the empty space below the video) into the small PiP box,
            // making the stream appear shifted down and cropped. Make both the video and its
            // container fill the window instead.
            binding.playerContainer.layoutParams = binding.playerContainer.layoutParams.apply {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.playerView.layoutParams = binding.playerView.layoutParams.apply {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.root.requestLayout()
            return
        }

        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding.headerBar.visibility = android.view.View.GONE
            binding.epgContainer.visibility = android.view.View.GONE
            binding.btnLock.visibility = android.view.View.VISIBLE
            binding.btnExitFullscreen.visibility = android.view.View.VISIBLE
            // Same issue as the PiP case: resizing only the video (not its wrap_content parent
            // container) leaves the measurement ambiguous, so the video can end up off-center
            // or pinned to one edge depending on the device/screen size. Expand both.
            binding.playerContainer.layoutParams = binding.playerContainer.layoutParams.apply {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            binding.playerView.layoutParams = binding.playerView.layoutParams.apply {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }

            // Hide system bars in landscape for true fullscreen experience
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            binding.headerBar.visibility = android.view.View.VISIBLE
            binding.epgContainer.visibility = android.view.View.VISIBLE
            binding.btnLock.visibility = android.view.View.GONE
            binding.btnExitFullscreen.visibility = android.view.View.GONE
            // The lock is a fullscreen-only affordance — if we somehow leave landscape while
            // locked (e.g. an external rotation), unlock rather than leaving the user stuck with
            // no visible way to interact with a smaller, less lock-prone portrait view.
            if (isScreenLocked) unlockScreen()
            // Reset back to the fixed portrait video height — otherwise, once landscape has set
            // this to MATCH_PARENT, returning to portrait would leave it stuck expanded,
            // covering the EPG list below.
            binding.playerContainer.layoutParams = binding.playerContainer.layoutParams.apply {
                height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            binding.playerView.layoutParams = binding.playerView.layoutParams.apply {
                height = (220 * resources.displayMetrics.density).toInt()
            }
            
            // Show system bars in portrait
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        updateFullscreenProgramLabel(orientation)
        binding.root.requestLayout()
    }

    /** Locking the screen (power button) doesn't call onStop()/onPause() on its own — Android
     * still considers a foreground activity "resumed" with the screen off, so without this,
     * playback (and its data usage) would silently keep running behind a black screen even
     * without PiP. Explicitly listening for the system's screen-off broadcast is the only
     * reliable way to catch this. */
    private val screenOffReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == android.content.Intent.ACTION_SCREEN_OFF) {
                player?.pause()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        binding.root.removeCallbacks(updateProgressAction)
        // Closing/dismissing the PiP window (swipe away, close button) finishes the Activity
        // while it's technically still "in PiP mode" for this instant, so checking PiP mode
        // alone wasn't enough to tell "still floating, keep playing" apart from "being closed,
        // stop now" — isFinishing distinguishes the two.
        if (!isInPictureInPictureModeCompat() || isFinishing) {
            player?.pause()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        binding.root.post(updateProgressAction)
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
    }

    private fun updateProgress() {
        player?.let {
            val duration = it.duration
            val isLive = it.isCurrentMediaItemLive || duration <= 0

            if (!isLive) {
                val currentPos = it.currentPosition
                binding.videoSeekBar.max = duration.toInt()
                binding.videoSeekBar.progress = currentPos.toInt()
                binding.totalTime.text = formatTime(duration)
                binding.totalTime.visibility = android.view.View.VISIBLE
                binding.btnLive.visibility = android.view.View.GONE
                binding.videoSeekBar.visibility = android.view.View.VISIBLE
                binding.currentTime.text = formatTime(currentPos)
            } else {
                // For Live: show time elapsed since session start
                val elapsed = System.currentTimeMillis() - sessionStartTime
                binding.videoSeekBar.max = elapsed.toInt()
                binding.videoSeekBar.progress = elapsed.toInt()
                binding.totalTime.visibility = android.view.View.GONE
                binding.btnLive.visibility = android.view.View.VISIBLE
                binding.videoSeekBar.visibility = android.view.View.VISIBLE
                binding.currentTime.text = formatTime(elapsed)
            }
        }
    }

    private fun reloadStream() {
        currentStreamUrl?.let { url ->
            player?.let {
                val currentPos = it.currentPosition
                // Read before setMediaItem(): right after it the player doesn't yet know whether
                // the new item is live, so asking then always said "no" and the "Direto" button
                // jumped back to the old position instead of going to the live edge.
                val wasLive = it.isCurrentMediaItemLive || it.duration <= 0
                it.stop()
                it.setMediaItem(buildMediaItem(url, repository.getEffectiveBufferSettings()))
                it.prepare()
                it.playWhenReady = true
                if (!wasLive) {
                    it.seekTo(currentPos)
                }
                sessionStartTime = System.currentTimeMillis()
            }
        }
    }

    /** Builds the MediaItem with a live-offset target matching the chosen buffer mode — this is
     * what actually controls how far behind the live edge playback sits, independently of the
     * local resilience buffer sizes configured on the player's LoadControl. */
    private fun buildMediaItem(streamUrl: String, bufferSettings: com.tosh.iptvplayer.model.BufferSettings): MediaItem {
        val target = bufferSettings.liveTargetOffsetMs
        return MediaItem.Builder()
            .setUri(streamUrl)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(target)
                    // Without a min/max range, the player treats the target as more of a loose
                    // suggestion. Giving it a band around the target — and permission to nudge
                    // playback speed slightly — lets it actually converge on and hold the
                    // requested distance behind live, instead of drifting back close to live.
                    .setMinOffsetMs((target * 0.7).toLong())
                    .setMaxOffsetMs((target * 1.3).toLong())
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.03f)
                    .build()
            )
            .build()
    }

    /** Shows/hides the PiP header button according to the saved preference — called whenever a
     * channel loads, and whenever the preference itself changes in the settings popup. */
    private fun updatePipButtonVisibility() {
        binding.btnPip.visibility =
            if (supportsPip() && repository.isPipEnabled()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private var settingsPopupWindow: android.widget.PopupWindow? = null
    private var settingsPopupRoot: android.view.View? = null
    private var qualityPopupWindow: android.widget.PopupWindow? = null
    private var qualityPopupRoot: android.view.View? = null
    private var infoPopupWindow: android.widget.PopupWindow? = null

    /** Cancels the controls' auto-hide countdown while a floating menu is open — the person is
     * mid-interaction with it, so the controls underneath shouldn't disappear on them. */
    private fun pauseControlsAutoHide() {
        binding.root.removeCallbacks(hideControlsAction)
    }

    /** Restarts the auto-hide countdown, unconditionally — used only when there's no other popup
     * that might still be open (see maybeResumeControlsAutoHide below for why that distinction
     * matters). */
    private fun resumeControlsAutoHide() {
        binding.root.removeCallbacks(hideControlsAction)
        binding.root.postDelayed(hideControlsAction, 5000)
    }

    /** The settings popup's own dismiss (row tap → 200ms fade → dismiss()) is asynchronous, so
     * switching straight to another popup (e.g. tapping "Qualidade") opens the new one and pauses
     * the countdown *before* the settings popup's fade finishes — its dismiss listener firing
     * afterwards would otherwise blindly resume the countdown and undo that pause. Checking that
     * every tracked popup is closed before actually resuming avoids that race. */
    private fun maybeResumeControlsAutoHide() {
        if (settingsPopupWindow == null && qualityPopupWindow == null && infoPopupWindow == null) {
            resumeControlsAutoHide()
        }
    }


    /** Computes the yOffset needed for showAsDropDown so a popup's BOTTOM edge lands a fixed gap
     * above the anchor's top — the same target position regardless of the popup's own height, so
     * differently-sized popups (e.g. "Informação" vs "Qualidade" with a varying number of rows)
     * still line up with each other in fullscreen instead of opening at different heights.
     * Portrait keeps the existing simple "open below" behaviour. */
    private fun fullscreenPopupYOffset(anchor: android.view.View, popupRoot: android.view.View): Int {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return 8
        popupRoot.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        )
        val popupHeight = popupRoot.measuredHeight
        val marginAboveAnchor = (20 * resources.displayMetrics.density).toInt()
        return -(anchor.height + marginAboveAnchor + popupHeight)
    }

    private fun dismissSettingsPopup() {
        val popup = settingsPopupWindow ?: return
        val root = settingsPopupRoot
        // Deliberately NOT nulling settingsPopupWindow/settingsPopupRoot or resuming the
        // auto-hide countdown here — popup.dismiss() (called directly by Android itself for the
        // back button, bypassing this function entirely) always fires setOnDismissListener
        // regardless of how the popup closed, so that's the one place that responsibility lives,
        // to guarantee it happens on every path rather than just this one.
        if (root != null) {
            root.animate().alpha(0f).setDuration(200).withEndAction { popup.dismiss() }.start()
        } else {
            popup.dismiss()
        }
    }

    private fun showSettingsPopup(anchor: android.view.View) {
        // Passing a parent here (attachToRoot=false — it's NOT actually added as a child of it)
        // is required for the inflated root to get real LayoutParams reflecting the XML's
        // android:layout_width at all; inflate(layoutInflater) alone leaves it null until a view
        // is actually attached somewhere, which crashed the width lookup below.
        val popupBinding = com.tosh.iptvplayer.databinding.PopupPlayerSettingsBinding.inflate(
            layoutInflater, binding.root, false
        )
        popupBinding.root.alpha = 0f

        val popupWindow = android.widget.PopupWindow(
            popupBinding.root,
            // Explicit width, not WRAP_CONTENT: a PopupWindow's own width parameter overrides
            // whatever android:layout_width is set on the root of the XML content — WRAP_CONTENT
            // here would size it off the inner text/padding instead, ignoring that value entirely.
            popupBinding.root.layoutParams?.width ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popupWindow.isOutsideTouchable = true
        popupWindow.elevation = 12f
        settingsPopupWindow = popupWindow
        settingsPopupRoot = popupBinding.root
        // Fires no matter how the popup closes — outside tap, a row's own dismiss call, or the
        // back button/gesture dismissing it directly — so cleanup and resuming the controls'
        // auto-hide countdown always happen exactly once, regardless of the path taken.
        popupWindow.setOnDismissListener {
            settingsPopupWindow = null
            settingsPopupRoot = null
            maybeResumeControlsAutoHide()
        }

        // Routes the outside tap through our own fade-dismiss instead of the default abrupt one,
        // so closing it this way looks consistent with every other dismissal path.
        popupWindow.setTouchInterceptor { _, event ->
            if (event.action == android.view.MotionEvent.ACTION_OUTSIDE) {
                dismissSettingsPopup()
                true
            } else {
                false
            }
        }

        popupBinding.menuQualityRow.visibility =
            if (qualityNames.size > 1) android.view.View.VISIBLE else android.view.View.GONE
        popupBinding.menuDivider.visibility = popupBinding.menuQualityRow.visibility
        popupBinding.menuQualityRow.setOnClickListener {
            dismissSettingsPopup()
            showQualityDialog()
        }

        popupBinding.menuInfoRow.setOnClickListener {
            dismissSettingsPopup()
            showStreamInfoPopup()
        }

        popupBinding.switchPip.isChecked = repository.isPipEnabled()
        popupBinding.switchPip.setOnCheckedChangeListener { _, isChecked ->
            repository.setPipEnabled(isChecked)
            updatePipButtonVisibility()
        }
        popupBinding.menuPipRow.setOnClickListener { popupBinding.switchPip.toggle() }

        // Simple orientation rule, no measuring: portrait has room below the button (that's
        // where the EPG panel sits, already the desired behaviour), fullscreen doesn't (the
        // button sits right at the bottom screen edge there) so it opens upward instead.
        val yOffset = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            -(anchor.height + (120 * resources.displayMetrics.density).toInt())
        } else {
            8
        }

        popupWindow.showAsDropDown(anchor, 0, yOffset, android.view.Gravity.END)
        popupBinding.root.animate().alpha(1f).setDuration(200).start()
        pauseControlsAutoHide()
    }

    private fun dismissQualityPopup() {
        val popup = qualityPopupWindow ?: return
        val root = qualityPopupRoot
        // As in dismissSettingsPopup: cleanup and resuming the countdown live in
        // setOnDismissListener instead of here, so they happen on every close path.
        if (root != null) {
            root.animate().alpha(0f).setDuration(200).withEndAction { popup.dismiss() }.start()
        } else {
            popup.dismiss()
        }
    }

    /** Compact floating list of quality options, styled to match the settings popup (dark,
     * same rows/opacity) instead of the much taller default AlertDialog list. */
    /** Stream info popup — deliberately NOT routed through dismissSettingsPopup/dismissQualityPopup
     * or hideControls(), per the request that this one stays open regardless of the other
     * controls' auto-hide timer, closing only on an explicit outside tap. */
    private fun showStreamInfoPopup() {
        val videoFormat = player?.videoFormat
        val audioFormat = player?.audioFormat

        val videoLine = if (videoFormat != null && videoFormat.width > 0 && videoFormat.height > 0) {
            val fpsText = if (videoFormat.frameRate > 0f) {
                ", ${videoFormat.frameRate.let { if (it == it.toInt().toFloat()) it.toInt().toString() else "%.2f".format(it) }} fps"
            } else {
                ""
            }
            "Vídeo: ${videoFormat.width} x ${videoFormat.height}$fpsText"
        } else {
            "Vídeo: indisponível"
        }

        val audioLine = if (audioFormat != null && audioFormat.channelCount > 0) {
            val channelText = when (audioFormat.channelCount) {
                1 -> "mono"
                2 -> "estéreo"
                else -> "${audioFormat.channelCount} canais"
            }
            "Áudio: $channelText"
        } else {
            "Áudio: indisponível"
        }

        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = androidx.core.content.ContextCompat.getDrawable(this@PlayerActivity, R.drawable.bg_popup_dark)
            setPadding(
                (16 * resources.displayMetrics.density).toInt(),
                (14 * resources.displayMetrics.density).toInt(),
                (16 * resources.displayMetrics.density).toInt(),
                (14 * resources.displayMetrics.density).toInt()
            )
            layoutParams = ViewGroup.LayoutParams((220 * resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(android.widget.TextView(this@PlayerActivity).apply {
                text = videoLine
                textSize = 14f
                setTextColor(android.graphics.Color.WHITE)
            })
            addView(android.widget.TextView(this@PlayerActivity).apply {
                text = audioLine
                textSize = 14f
                setTextColor(android.graphics.Color.WHITE)
                (layoutParams as? android.widget.LinearLayout.LayoutParams)?.topMargin =
                    (6 * resources.displayMetrics.density).toInt()
            })
        }

        val popupWindow = android.widget.PopupWindow(
            container,
            (220 * resources.displayMetrics.density).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popupWindow.isOutsideTouchable = true
        popupWindow.elevation = 12f

        // Same orientation rule as the quality/settings popups — fullscreen has this button
        // right at the bottom edge, so it opens upward there instead of being cut off. Uses the
        // shared helper (not a fixed guess) so its bottom edge lines up with the Qualidade popup
        // despite the two having different heights.
        val yOffset = fullscreenPopupYOffset(binding.btnQuality, container)

        popupWindow.showAsDropDown(binding.btnQuality, 0, yOffset, android.view.Gravity.END)
        pauseControlsAutoHide()
        infoPopupWindow = popupWindow
        // No dedicated dismiss function for this one (it closes only via the default outside-tap
        // behaviour, by design), so this is the one place to pick the countdown back up.
        popupWindow.setOnDismissListener {
            infoPopupWindow = null
            maybeResumeControlsAutoHide()
        }
    }

    private fun showQualityDialog() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = androidx.core.content.ContextCompat.getDrawable(this@PlayerActivity, R.drawable.bg_popup_dark)
            setPadding(0, (4 * resources.displayMetrics.density).toInt(), 0, (4 * resources.displayMetrics.density).toInt())
            layoutParams = ViewGroup.LayoutParams((220 * resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        container.alpha = 0f

        val popupWindow = android.widget.PopupWindow(
            container,
            (220 * resources.displayMetrics.density).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popupWindow.isOutsideTouchable = true
        popupWindow.elevation = 12f
        qualityPopupWindow = popupWindow
        qualityPopupRoot = container
        popupWindow.setOnDismissListener {
            qualityPopupWindow = null
            qualityPopupRoot = null
            maybeResumeControlsAutoHide()
        }

        popupWindow.setTouchInterceptor { _, event ->
            if (event.action == android.view.MotionEvent.ACTION_OUTSIDE) {
                dismissQualityPopup()
                true
            } else {
                false
            }
        }

        qualityNames.forEachIndexed { index, name ->
            val row = android.widget.TextView(this).apply {
                text = name
                textSize = 14f
                setTextColor(if (index == selectedQualityIndex) getColor(R.color.accent) else android.graphics.Color.WHITE)
                setPadding(
                    (16 * resources.displayMetrics.density).toInt(),
                    (12 * resources.displayMetrics.density).toInt(),
                    (16 * resources.displayMetrics.density).toInt(),
                    (12 * resources.displayMetrics.density).toInt()
                )
                isClickable = true
                isFocusable = true
                background = androidx.core.content.ContextCompat.getDrawable(this@PlayerActivity, R.drawable.bg_popup_row_ripple)
                setOnClickListener {
                    dismissQualityPopup()
                    selectedQualityIndex = index
                    currentStreamUrl = qualityUrls[index]
                    reloadStream()
                    val newTvgId = qualityIds.getOrNull(index)
                    if (!newTvgId.isNullOrBlank()) {
                        setupEpgPanel(newTvgId)
                    }
                }
            }
            container.addView(row)
        }

        val yOffset = fullscreenPopupYOffset(binding.btnQuality, container)

        popupWindow.showAsDropDown(binding.btnQuality, 0, yOffset, android.view.Gravity.END)
        container.animate().alpha(1f).setDuration(200).start()
        pauseControlsAutoHide()
    }

    private fun formatTime(millis: Long): String {
        val totalSeconds = Math.max(0, millis / 1000)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format("%02d:%02d", minutes, seconds)
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(screenOffReceiver) }
        player?.release()
        player = null
        if (::binding.isInitialized) resetReconnect()
        closeHttpClient()
    }

    private fun isInPictureInPictureModeCompat(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode

    companion object {
        // Waits between reconnect attempts while the device is online but the stream isn't.
        private val RECONNECT_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)
        private const val NETWORK_BACK_DELAY_MS = 1_000L
        private const val WAIT_POLL_MS = 20_000L
        private const val REBUFFER_EXTRA_MS = 20_000L

        const val EXTRA_CHANNEL_NAME = "extra_channel_name"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_TVG_ID = "extra_tvg_id"
        const val EXTRA_QUALITY_NAMES = "extra_quality_names"
        const val EXTRA_QUALITY_URLS = "extra_quality_urls"
        const val EXTRA_QUALITY_IDS = "extra_quality_ids"
    }
}
