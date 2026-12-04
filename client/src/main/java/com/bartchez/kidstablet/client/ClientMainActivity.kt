package com.bartchez.kidstablet.client

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.bartchez.kidstablet.client.databinding.ActivityClientMainBinding
import com.bartchez.kidstablet.client.receiver.TabletDeviceAdminReceiver
import com.bartchez.kidstablet.client.service.TabletAgentService
import com.bartchez.kidstablet.common.ChildProfile
import com.bartchez.kidstablet.common.NetworkLog
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ClientMainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClientMainBinding
    private lateinit var prefs: ClientPreferences

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityClientMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = ClientPreferences(this)

        setupProfileButtons()
        setupPermissionButtons()

        // Uruchom usluge w tle automatycznie po otwarciu konfiguratora
        TabletAgentService.start(this)

        lifecycleScope.launch {
            TabletAgentService.runtimeState.collectLatest { state ->
                binding.tvLocalIp.text = "IP tabletu: ${state.localIp}"
                if (state.connectedMasterIp != null) {
                    binding.tvConnectionStatus.text = "POŁĄCZONO Z RADIEM (${state.connectedMasterIp})"
                    binding.tvConnectionStatus.setTextColor(ContextCompat.getColor(this@ClientMainActivity, R.color.status_online))
                } else {
                    binding.tvConnectionStatus.text = "OCZEKIWANIE NA RADIO W SIECI WI-FI..."
                    binding.tvConnectionStatus.setTextColor(ContextCompat.getColor(this@ClientMainActivity, R.color.status_waiting))
                }
                binding.tvLastCommand.text = "Ostatnie zdarzenie: ${state.lastCommandSummary}"
            }
        }

        lifecycleScope.launch {
            NetworkLog.entries.collectLatest { entries ->
                binding.tvDiagnosticLog.text = if (entries.isEmpty()) {
                    "Oczekiwanie na zdarzenia sieciowe..."
                } else {
                    entries.takeLast(15).asReversed().joinToString("\n")
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshProfileSelection()
        refreshPermissionStatus()
    }

    private fun setupProfileButtons() {
        binding.btnProfileOliwia.setOnClickListener {
            prefs.profile = ChildProfile.OLIWIA
            refreshProfileSelection()
            TabletAgentService.start(this, refreshProfile = true)
        }
        binding.btnProfileWiktor.setOnClickListener {
            prefs.profile = ChildProfile.WIKTOR
            refreshProfileSelection()
            TabletAgentService.start(this, refreshProfile = true)
        }
    }

    private fun refreshProfileSelection() {
        val activeColor = ContextCompat.getColor(this, R.color.accent_primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.surface_button)
        val isOliwia = prefs.profile == ChildProfile.OLIWIA

        binding.btnProfileOliwia.setBackgroundColor(if (isOliwia) activeColor else inactiveColor)
        binding.btnProfileWiktor.setBackgroundColor(if (!isOliwia) activeColor else inactiveColor)
        binding.tvActiveProfile.text = "Aktywny profil tabletu: ${prefs.profile.displayName}"
    }

    @SuppressLint("BatteryLife")
    private fun setupPermissionButtons() {
        binding.btnDeviceAdmin.setOnClickListener {
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, TabletDeviceAdminReceiver.componentName(this@ClientMainActivity))
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "Wymagane do zdalnego wygaszania ekranu tabletu z radia w samochodzie."
                )
            }
            startActivity(intent)
        }

        binding.btnBluetoothPermissions.setOnClickListener {
            val needed = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                needed += Manifest.permission.BLUETOOTH_CONNECT
                needed += Manifest.permission.BLUETOOTH_SCAN
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                needed += Manifest.permission.POST_NOTIFICATIONS
            }
            if (needed.isNotEmpty()) {
                permissionLauncher.launch(needed.toTypedArray())
            } else {
                refreshPermissionStatus()
            }
        }

        binding.btnBatteryOptimization.setOnClickListener {
            runCatching {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }.onFailure {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        binding.btnWifiSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }

        binding.btnRestartService.setOnClickListener {
            TabletAgentService.start(this, refreshProfile = true)
        }
    }

    private fun refreshPermissionStatus() {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminActive = dpm.isAdminActive(TabletDeviceAdminReceiver.componentName(this))
        binding.tvAdminStatus.text = if (adminActive) "Device Admin (wyłączanie ekranu): AKTYWNY" else "Device Admin: WYMAGANY"
        binding.tvAdminStatus.setTextColor(
            ContextCompat.getColor(this, if (adminActive) R.color.status_online else R.color.status_offline)
        )

        val btGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        binding.tvBtPermStatus.text = if (btGranted) "Uprawnienia Bluetooth: NADANE" else "Uprawnienia Bluetooth: WYMAGANE"
        binding.tvBtPermStatus.setTextColor(
            ContextCompat.getColor(this, if (btGranted) R.color.status_online else R.color.status_offline)
        )

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvBatteryStatus.text = if (ignoringBattery) "Optymalizacja baterii: WYŁĄCZONA (OK)" else "Optymalizacja baterii: ZALECANE WYŁĄCZENIE"
        binding.tvBatteryStatus.setTextColor(
            ContextCompat.getColor(this, if (ignoringBattery) R.color.status_online else R.color.status_waiting)
        )
    }
}
