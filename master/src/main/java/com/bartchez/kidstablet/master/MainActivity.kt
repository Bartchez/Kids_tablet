package com.bartchez.kidstablet.master

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.bartchez.kidstablet.common.AppInfo
import com.bartchez.kidstablet.common.BluetoothDeviceInfo
import com.bartchez.kidstablet.common.ChildProfile
import com.bartchez.kidstablet.common.CommandType
import com.bartchez.kidstablet.common.ControlCommand
import com.bartchez.kidstablet.common.NetworkLog
import com.bartchez.kidstablet.master.databinding.ActivityMasterMainBinding
import com.bartchez.kidstablet.master.databinding.ViewChildColumnBinding
import com.bartchez.kidstablet.master.network.MasterController
import com.bartchez.kidstablet.master.network.TabletConnectionClient
import com.bartchez.kidstablet.master.network.TabletUiState
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMasterMainBinding
    private lateinit var controller: MasterController

    private val draggingVolume = mutableMapOf(
        ChildProfile.OLIWIA to false,
        ChildProfile.WIKTOR to false
    )

    private val renderedBtKeys = mutableMapOf<ChildProfile, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMasterMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        controller = MasterController(this, MasterPreferences(this))
        controller.start()

        setupGlobalBar()
        setupChildColumn(binding.colOliwia, ChildProfile.OLIWIA, controller.oliwiaClient)
        setupChildColumn(binding.colWiktor, ChildProfile.WIKTOR, controller.wiktorClient)

        lifecycleScope.launch {
            controller.oliwiaClient.uiState.collectLatest { state ->
                renderChildState(binding.colOliwia, state, controller.oliwiaClient)
            }
        }

        lifecycleScope.launch {
            controller.wiktorClient.uiState.collectLatest { state ->
                renderChildState(binding.colWiktor, state, controller.wiktorClient)
            }
        }

        lifecycleScope.launch {
            controller.masterLocalIp.collectLatest { ip ->
                binding.tvMasterIp.text = "Radio IP: $ip"
            }
        }

        lifecycleScope.launch {
            controller.isScanning.collectLatest { scanning ->
                binding.btnScanLan.text = if (scanning) "SKAN..." else "SKANUJ"
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.stop()
    }

    private fun setupGlobalBar() {
        binding.btnMuteBoth.setOnClickListener {
            controller.muteAll()
            Toast.makeText(this, "Wyciszono oba tablety", Toast.LENGTH_SHORT).show()
        }

        binding.btnScreenOffBoth.setOnClickListener {
            controller.screenOffAll()
            Toast.makeText(this, "Wygaszono oba ekrany", Toast.LENGTH_SHORT).show()
        }

        binding.btnScanLan.setOnClickListener {
            controller.triggerScan()
            Toast.makeText(this, "Skanowanie sieci Wi-Fi w poszukiwaniu tabletów...", Toast.LENGTH_SHORT).show()
        }

        binding.btnLogs.setOnClickListener {
            showDiagnosticLogsDialog()
        }

        binding.btnManualIp.setOnClickListener {
            showManualIpDialog()
        }
    }

    private fun showDiagnosticLogsDialog() {
        val entries = NetworkLog.entries.value
        val content = if (entries.isEmpty()) {
            "Brak wpisów w logu sieciowym."
        } else {
            entries.asReversed().joinToString("\n")
        }
        AlertDialog.Builder(this)
            .setTitle("Logi sieciowe (IP radia: ${controller.masterLocalIp.value})")
            .setMessage(content)
            .setPositiveButton("Skanuj ponownie") { _, _ -> controller.triggerScan() }
            .setNeutralButton("Wyczyść") { _, _ -> NetworkLog.clear() }
            .setNegativeButton("Zamknij", null)
            .show()
    }

    private fun setupChildColumn(
        col: ViewChildColumnBinding,
        profile: ChildProfile,
        client: TabletConnectionClient
    ) {
        col.tvChildName.text = profile.displayName

        col.seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    col.tvVolumePercent.text = "$progress%"
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                draggingVolume[profile] = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                draggingVolume[profile] = false
                val target = seekBar?.progress ?: return
                client.sendCommand(ControlCommand(CommandType.SET_VOLUME, intValue = target))
            }
        })

        col.btnMute.setOnClickListener {
            client.sendCommand(ControlCommand(CommandType.TOGGLE_MUTE))
        }

        col.btnScreenOn.setOnClickListener {
            client.sendCommand(ControlCommand(CommandType.SCREEN_ON))
        }

        col.btnScreenOff.setOnClickListener {
            client.sendCommand(ControlCommand(CommandType.SCREEN_OFF))
        }

        val favoriteButtons = listOf(
            col.btnAppYoutube,
            col.btnAppYtKids,
            col.btnAppNetflix,
            col.btnAppDisney
        )

        favoriteButtons.forEachIndexed { slotIndex, button ->
            button.setOnClickListener {
                val fav = controller.prefs.getFavoriteApps(profile)[slotIndex]
                client.sendCommand(ControlCommand(CommandType.LAUNCH_APP, stringValue = fav.packageName))
                Toast.makeText(
                    this,
                    "Uruchamianie ${fav.label} (${profile.displayName})",
                    Toast.LENGTH_SHORT
                ).show()
            }
            button.setOnLongClickListener {
                showPickAppForSlotDialog(col, profile, slotIndex, client)
                true
            }
        }

        col.btnEditFavorites.setOnClickListener {
            showEditFavoritesMenuDialog(col, profile, client)
        }

        refreshFavoriteButtons(col, profile)

        col.btnAllApps.setOnClickListener {
            val apps = client.uiState.value.status?.installedApps.orEmpty()
            showAllAppsDialog(profile, apps, client)
        }

        col.btnSpeakerMode.setOnClickListener {
            client.sendCommand(ControlCommand(CommandType.SET_BLUETOOTH, boolValue = false))
        }

        col.btnHeadphonesMode.setOnClickListener {
            client.sendCommand(ControlCommand(CommandType.SET_BLUETOOTH, boolValue = true))
        }
    }

    private fun renderChildState(
        col: ViewChildColumnBinding,
        state: TabletUiState,
        client: TabletConnectionClient
    ) {
        col.viewStatusDot.setBackgroundResource(
            if (state.isConnected) R.drawable.status_dot_online else R.drawable.status_dot_offline
        )
        col.tvConnectionInfo.text = state.connectionNote

        val status = state.status
        val defaultTint = colorState(R.color.surface_button)
        val activeBlue = colorState(R.color.surface_button_active)
        val activeGreen = colorState(R.color.surface_button_active_green)
        val dangerRed = colorState(R.color.surface_button_danger)

        if (status == null) {
            col.btnAllApps.text = "WSZYSTKIE APLIKACJE (0)"
            renderBtDeviceList(col, state.profile, emptyList(), client)
            return
        }

        if (draggingVolume[state.profile] != true) {
            col.seekVolume.progress = status.volumePercent
            col.tvVolumePercent.text = if (status.isMuted) "MUTE" else "${status.volumePercent}%"
        }

        col.btnMute.backgroundTintList = if (status.isMuted) dangerRed else defaultTint
        col.btnMute.text = if (status.isMuted) "WYCISZONY (KLIKNIJ ABY WŁ.)" else "WYCISZ / MUTE"

        col.tvScreenState.text = if (status.isScreenOn) "EKRAN: WŁĄCZONY" else "EKRAN: WYŁĄCZONY"
        col.btnScreenOn.backgroundTintList = if (status.isScreenOn) activeGreen else defaultTint
        col.btnScreenOff.backgroundTintList = if (!status.isScreenOn) dangerRed else defaultTint

        col.btnAllApps.text = "WSZYSTKIE APLIKACJE (${status.installedApps.size})"

        val btOn = status.isBluetoothEnabled
        col.tvAudioOutputState.text = if (btOn) {
            "WYJŚCIE AUDIO: SŁUCHAWKI (BLUETOOTH WŁ.)"
        } else {
            "WYJŚCIE AUDIO: GŁOŚNIK TABLETU (BLUETOOTH WYŁ.)"
        }
        col.btnSpeakerMode.backgroundTintList = if (!btOn) activeGreen else defaultTint
        col.btnHeadphonesMode.backgroundTintList = if (btOn) activeBlue else defaultTint

        renderBtDeviceList(col, state.profile, status.pairedBluetoothDevices, client)
    }

    private fun renderBtDeviceList(
        col: ViewChildColumnBinding,
        profile: ChildProfile,
        devices: List<BluetoothDeviceInfo>,
        client: TabletConnectionClient
    ) {
        val signature = devices.joinToString("|") { "${it.address}:${it.name}:${it.isConnected}" }
        if (renderedBtKeys[profile] == signature) return
        renderedBtKeys[profile] = signature

        val container = col.layoutBtDevices
        container.removeAllViews()

        if (devices.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Brak sparowanych urządzeń Bluetooth"
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 14f
                setPadding(4, 8, 4, 8)
            }
            container.addView(emptyTv)
            return
        }

        val density = resources.displayMetrics.density
        val heightPx = (56 * density).toInt()
        val marginPx = (6 * density).toInt()

        for (device in devices) {
            val btn = MaterialButton(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    heightPx
                ).apply {
                    bottomMargin = marginPx
                }
                text = if (device.isConnected) {
                    "● ${device.name} (POŁĄCZONO)"
                } else {
                    device.name
                }
                isAllCaps = false
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                cornerRadius = (10 * density).toInt()
                backgroundTintList = colorState(
                    if (device.isConnected) R.color.surface_button_active_green else R.color.surface_button
                )
                setOnClickListener {
                    client.sendCommand(
                        ControlCommand(CommandType.CONNECT_BT_DEVICE, stringValue = device.address)
                    )
                    Toast.makeText(
                        this@MainActivity,
                        "${profile.displayName}: łączenie z ${device.name}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            container.addView(btn)
        }
    }

    private fun refreshFavoriteButtons(col: ViewChildColumnBinding, profile: ChildProfile) {
        val favorites = controller.prefs.getFavoriteApps(profile)
        val buttons = listOf(
            col.btnAppYoutube,
            col.btnAppYtKids,
            col.btnAppNetflix,
            col.btnAppDisney
        )
        buttons.forEachIndexed { index, button ->
            button.text = favorites[index].label
        }
    }

    private fun showEditFavoritesMenuDialog(
        col: ViewChildColumnBinding,
        profile: ChildProfile,
        client: TabletConnectionClient
    ) {
        val current = controller.prefs.getFavoriteApps(profile)
        val slotLabels = current.mapIndexed { idx, app ->
            "Przycisk ${idx + 1}: ${app.label}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Ulubione aplikacje: ${profile.displayName}")
            .setItems(slotLabels) { _, slotIndex ->
                showPickAppForSlotDialog(col, profile, slotIndex, client)
            }
            .setNeutralButton("Przywróć domyślne") { _, _ ->
                controller.prefs.resetFavoriteApps(profile)
                refreshFavoriteButtons(col, profile)
                Toast.makeText(
                    this,
                    "Przywrócono domyślne ulubione (${profile.displayName})",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Zamknij", null)
            .show()
    }

    private fun showPickAppForSlotDialog(
        col: ViewChildColumnBinding,
        profile: ChildProfile,
        slotIndex: Int,
        client: TabletConnectionClient
    ) {
        val apps = client.uiState.value.status?.installedApps.orEmpty()
        if (apps.isEmpty()) {
            client.sendCommand(ControlCommand(CommandType.REQUEST_STATUS))
            Toast.makeText(
                this,
                "Brak listy aplikacji z tabletu ${profile.displayName}. Najpierw połącz tablet.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val labels = apps.map { app ->
            if (app.isMediaApp) "★ ${app.label}" else app.label
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Wybierz aplikację dla przycisku ${slotIndex + 1} (${profile.displayName})")
            .setItems(labels) { _, which ->
                val selected = apps[which]
                controller.prefs.setFavoriteApp(profile, slotIndex, selected)
                refreshFavoriteButtons(col, profile)
                Toast.makeText(
                    this,
                    "Ustawiono ${selected.label} na przycisku ${slotIndex + 1} (${profile.displayName})",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun showAllAppsDialog(
        profile: ChildProfile,
        apps: List<AppInfo>,
        client: TabletConnectionClient
    ) {
        if (apps.isEmpty()) {
            client.sendCommand(ControlCommand(CommandType.REQUEST_STATUS))
            Toast.makeText(this, "Brak listy aplikacji z tabletu ${profile.displayName}. Odświeżam...", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = apps.map { app ->
            if (app.isMediaApp) "★ ${app.label}" else app.label
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Aplikacje: ${profile.displayName}")
            .setItems(labels) { _, which ->
                val selected = apps[which]
                client.sendCommand(
                    ControlCommand(CommandType.LAUNCH_APP, stringValue = selected.packageName)
                )
                Toast.makeText(
                    this,
                    "Uruchamianie ${selected.label} na ${profile.displayName}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Zamknij", null)
            .show()
    }

    private fun showManualIpDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_manual_ip, null)
        val etOliwia = view.findViewById<EditText>(R.id.etIpOliwia)
        val etWiktor = view.findViewById<EditText>(R.id.etIpWiktor)

        etOliwia.setText(controller.prefs.getManualIp(ChildProfile.OLIWIA))
        etWiktor.setText(controller.prefs.getManualIp(ChildProfile.WIKTOR))

        AlertDialog.Builder(this)
            .setTitle("Zapasowe adresy IP (LAN)")
            .setView(view)
            .setPositiveButton("Zapisz") { _, _ ->
                controller.updateManualIps(
                    oliwiaIp = etOliwia.text.toString(),
                    wiktorIp = etWiktor.text.toString()
                )
                Toast.makeText(this, "Zapisano zapasowe IP i odświeżono połączenia", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    private fun colorState(colorRes: Int): ColorStateList {
        return ColorStateList.valueOf(ContextCompat.getColor(this, colorRes))
    }
}
