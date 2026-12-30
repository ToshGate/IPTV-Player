package com.tosh.iptvplayer.ui

import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.tosh.iptvplayer.IptvApplication
import com.tosh.iptvplayer.databinding.ActivityTvVpnBinding
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.launch

class TvVpnActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTvVpnBinding
    private val vpnRepository by lazy { (application as IptvApplication).vpnRepository }
    private lateinit var adapter: TvVpnProfileAdapter

    private val pickConfigFile =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { importConfig(it) }
    private val pickConfigFallback =
        registerForActivityResult(ActivityResultContracts.GetContent()) { importConfig(it) }

    private fun importConfig(uri: android.net.Uri?) {
        uri ?: return
        runCatching {
            val rawText = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalStateException("Não foi possível ler o ficheiro")
            val text = rawText.removePrefix("\uFEFF").replace("\r\n", "\n")
            val name = queryDisplayName(uri) ?: "Perfil ${vpnRepository.getProfiles().size + 1}"
            vpnRepository.addProfile(name, text)
        }.onSuccess {
            refreshUi()
            Toast.makeText(this, "Perfil importado", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Ficheiro de configuração inválido: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val vpnPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            doConnect()
        } else {
            Toast.makeText(this, "Permissão de VPN recusada", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTvVpnBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = TvVpnProfileAdapter(
            profiles = vpnRepository.getProfiles(),
            selectedIdProvider = { vpnRepository.getSelectedProfileId() },
            onSelect = { vpnRepository.setSelectedProfileId(it.id); refreshUi() },
            onDelete = { profile ->
                val wasConnectedToThis = profile.id == vpnRepository.getSelectedProfileId() &&
                    vpnRepository.currentState() == Tunnel.State.UP
                if (wasConnectedToThis) doDisconnect()
                vpnRepository.deleteProfile(profile.id)
                refreshUi()
                Toast.makeText(this, "Perfil removido", Toast.LENGTH_SHORT).show()
            }
        )
        binding.recyclerProfiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerProfiles.adapter = adapter

        binding.rowAddProfile.setOnClickListener { pickFile(pickConfigFile, pickConfigFallback) }
        binding.rowToggleConnection.setOnClickListener {
            if (vpnRepository.currentState() == Tunnel.State.UP) {
                doDisconnect()
            } else {
                requestConnect()
            }
        }

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        updateConnectionStatus()
    }

    private fun requestConnect() {
        val consentIntent = VpnService.prepare(this)
        if (consentIntent != null) vpnPermissionLauncher.launch(consentIntent) else doConnect()
    }

    private fun doConnect() {
        binding.rowToggleConnection.isEnabled = false
        lifecycleScope.launch {
            vpnRepository.connect()
                .onSuccess { updateConnectionStatus() }
                .onFailure {
                    Toast.makeText(this@TvVpnActivity, "Falha ao ligar: ${it.message}", Toast.LENGTH_LONG).show()
                    updateConnectionStatus()
                }
        }
    }

    private fun doDisconnect() {
        binding.rowToggleConnection.isEnabled = false
        lifecycleScope.launch {
            vpnRepository.disconnect()
                .onSuccess { updateConnectionStatus() }
                .onFailure {
                    Toast.makeText(this@TvVpnActivity, "Falha ao desligar: ${it.message}", Toast.LENGTH_LONG).show()
                    updateConnectionStatus()
                }
        }
    }

    private fun refreshUi() {
        adapter.submit(vpnRepository.getProfiles())
        updateConnectionStatus()
    }

    private fun updateConnectionStatus() {
        val isUp = vpnRepository.currentState() == Tunnel.State.UP
        val hasSelection = vpnRepository.getSelectedProfileId() != null
        binding.statusLabel.text = when {
            isUp -> "Ligado — ${vpnRepository.getSelectedProfile()?.name.orEmpty()}"
            hasSelection -> "Desligado"
            else -> "Sem perfil selecionado"
        }
        binding.toggleConnectionLabel.text = if (isUp) "Desligar" else "Ligar"
        binding.rowToggleConnection.isEnabled = hasSelection
    }

    private fun queryDisplayName(uri: android.net.Uri): String? = runCatching {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) cursor.getString(nameIndex) else null
        }
    }.getOrNull()
}
