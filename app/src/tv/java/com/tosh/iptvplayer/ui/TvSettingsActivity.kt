package com.tosh.iptvplayer.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.tosh.iptvplayer.IptvApplication
import com.tosh.iptvplayer.databinding.ActivityTvSettingsBinding
import com.tosh.iptvplayer.model.ThemeMode
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

class TvSettingsActivity : AppCompatActivity(), AddSourceDialogFragment.Listener {

    private lateinit var binding: ActivityTvSettingsBinding
    private val repository by lazy { (application as IptvApplication).repository }
    private val vpnRepository by lazy { (application as IptvApplication).vpnRepository }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rowRemoteSetup.setOnClickListener {
            startActivity(Intent(this, TvRemoteSetupActivity::class.java))
        }

        binding.rowVpn.setOnClickListener {
            startActivity(Intent(this, TvVpnActivity::class.java))
        }

        binding.rowSyncEpg.setOnClickListener { syncEpgNow() }

        binding.rowAddSource.setOnClickListener {
            AddSourceDialogFragment().show(supportFragmentManager, "add_source")
        }

        binding.rowManageSources.setOnClickListener {
            ManageSourcesDialogFragment().show(supportFragmentManager, "manage_sources")
        }

        binding.rowTheme.setOnClickListener {
            val next = when (repository.getThemeMode()) {
                ThemeMode.DARK -> ThemeMode.LIGHT
                ThemeMode.LIGHT -> ThemeMode.SYSTEM
                ThemeMode.SYSTEM -> ThemeMode.DARK
            }
            repository.setThemeMode(next)
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                when (next) {
                    ThemeMode.LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                    ThemeMode.DARK -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                    ThemeMode.SYSTEM -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
            )
            updateLabels()
        }

        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty().removeSuffix("-tv")
        binding.versionLabel.text = getString(com.tosh.iptvplayer.R.string.tv_version, version)

        updateLabels()
    }

    override fun onResume() {
        super.onResume()
        updateLabels()
    }

    private fun updateLabels() {
        binding.themeLabel.text = repository.getThemeMode().label

        val isUp = vpnRepository.currentState() == Tunnel.State.UP
        binding.vpnStatusLabel.text = when {
            isUp -> "Ligado — ${vpnRepository.getSelectedProfile()?.name.orEmpty()}"
            vpnRepository.getSelectedProfileId() != null -> "Desligado"
            else -> "Sem perfil selecionado"
        }

        val last = repository.getLastEpgSyncMillis()
        binding.epgLastSyncLabel.text = if (last != null) {
            "Última sincronização: " + SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(last)
        } else {
            "Última sincronização: nunca"
        }
    }

    private fun syncEpgNow() {
        binding.epgLastSyncLabel.text = "A sincronizar…"
        lifecycleScope.launch {
            val result = runCatching { repository.refreshAllEpg(force = true) }
            val exception = result.exceptionOrNull()
            if (exception is kotlinx.coroutines.CancellationException) throw exception
            updateLabels()
            result.onFailure {
                Toast.makeText(this@TvSettingsActivity, "Erro ao sincronizar: ${it.message}", Toast.LENGTH_LONG).show()
            }.onSuccess {
                Toast.makeText(this@TvSettingsActivity, "EPG sincronizado", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onSourceConfigured(
        name: String,
        playlistLocation: String,
        playlistIsFile: Boolean,
        epgLocation: String?,
        epgIsFile: Boolean
    ) {
        lifecycleScope.launch {
            Toast.makeText(this@TvSettingsActivity, "A carregar fonte…", Toast.LENGTH_SHORT).show()
            val result = runCatching {
                repository.addSource(name, playlistLocation, playlistIsFile, epgLocation, epgIsFile)
            }
            (result.exceptionOrNull() as? kotlinx.coroutines.CancellationException)?.let { throw it }
            result.onSuccess { epgOk ->
                val text = if (epgOk) "Fonte adicionada" else "Fonte adicionada, mas não foi possível carregar o EPG"
                Toast.makeText(this@TvSettingsActivity, text, Toast.LENGTH_LONG).show()
            }.onFailure { e ->
                Toast.makeText(this@TvSettingsActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
