package com.bartchez.kidstablet.client.control

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.bartchez.kidstablet.client.ClientPreferences
import com.bartchez.kidstablet.client.receiver.TabletDeviceAdminReceiver
import com.bartchez.kidstablet.common.AppInfo
import com.bartchez.kidstablet.common.BluetoothDeviceInfo
import com.bartchez.kidstablet.common.CommandType
import com.bartchez.kidstablet.common.ControlCommand
import com.bartchez.kidstablet.common.ProtocolConstants
import com.bartchez.kidstablet.common.TabletStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class DeviceController(
    private val context: Context,
    private val prefs: ClientPreferences
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val devicePolicyManager = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null

    @Volatile
    private var lastActionMessage: String? = null

    @Volatile
    private var cachedApps: List<AppInfo> = emptyList()

    @Volatile
    private var lastAppsScanMs: Long = 0L

    private val a2dpListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.A2DP && proxy is BluetoothA2dp) {
                a2dpProxy = proxy
                Log.i(TAG, "Bluetooth A2DP proxy connected")
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null
            }
        }
    }

    init {
        bindA2dpProxy()
    }

    fun release() {
        runCatching {
            val proxy = a2dpProxy
            if (proxy != null) {
                bluetoothAdapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            }
            a2dpProxy = null
        }
    }

    private fun bindA2dpProxy() {
        runCatching {
            val adapter = bluetoothAdapter ?: return
            if (adapter.isEnabled) {
                adapter.getProfileProxy(context, a2dpListener, BluetoothProfile.A2DP)
            }
        }
    }

    fun executeCommand(command: ControlCommand): String {
        val result = when (command.type) {
            CommandType.SET_VOLUME -> setVolumePercent(command.intValue ?: 50)
            CommandType.TOGGLE_MUTE -> toggleMute()
            CommandType.SET_MUTE -> setMute(command.boolValue ?: true)
            CommandType.LAUNCH_APP -> launchApp(command.stringValue.orEmpty())
            CommandType.SCREEN_ON -> wakeScreen()
            CommandType.SCREEN_OFF -> lockScreen()
            CommandType.SET_BLUETOOTH -> setBluetoothEnabled(command.boolValue ?: false)
            CommandType.CONNECT_BT_DEVICE -> connectBluetoothHeadphones(command.stringValue.orEmpty())
            CommandType.REQUEST_STATUS -> "Status odswiezony"
            CommandType.PING -> "Pong"
        }
        lastActionMessage = result
        return result
    }

    // --- 1. AUDIO & MUTE ---

    private fun getVolumePercent(): Int {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((current.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    }

    private fun isStreamMuted(): Boolean {
        return audioManager.isStreamMute(AudioManager.STREAM_MUSIC) ||
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    private fun setVolumePercent(percent: Int): String {
        val clamped = percent.coerceIn(0, 100)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = ((clamped / 100f) * max).roundToInt().coerceIn(0, max)

        if (clamped > 0) {
            prefs.savedVolumeBeforeMute = clamped
            if (audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return "Glosnosc ustawiona na $clamped%"
    }

    private fun toggleMute(): String = setMute(!isStreamMuted())

    private fun setMute(mute: Boolean): String {
        return if (mute) {
            val current = getVolumePercent()
            if (current > 0) {
                prefs.savedVolumeBeforeMute = current
            }
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            "Wyciszono (MUTE)"
        } else {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            val restorePercent = prefs.savedVolumeBeforeMute.coerceIn(10, 100)
            setVolumePercent(restorePercent)
            "Przywrocono dzwiek ($restorePercent%)"
        }
    }

    // --- 2. APP LAUNCHER ---

    private fun launchApp(packageName: String): String {
        if (packageName.isBlank()) return "Brak nazwy pakietu"
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return "Nie znaleziono aplikacji: $packageName"

        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        )
        return runCatching {
            wakeScreen()
            context.startActivity(launchIntent)
            "Uruchomiono: $packageName"
        }.getOrElse { e ->
            Log.e(TAG, "Failed to launch $packageName", e)
            "Blad uruchamiania $packageName: ${e.message}"
        }
    }

    fun getInstalledApps(forceRefresh: Boolean = false): List<AppInfo> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedApps.isNotEmpty() && (now - lastAppsScanMs) < APPS_CACHE_TTL_MS) {
            return cachedApps
        }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())

        val apps = resolveInfos
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
                val isMedia = ProtocolConstants.KNOWN_MEDIA_PACKAGES.containsKey(pkg) ||
                    label.contains("video", ignoreCase = true) ||
                    label.contains("music", ignoreCase = true) ||
                    label.contains("tv", ignoreCase = true) ||
                    label.contains("youtube", ignoreCase = true) ||
                    label.contains("netflix", ignoreCase = true) ||
                    label.contains("disney", ignoreCase = true) ||
                    label.contains("player", ignoreCase = true)
                AppInfo(packageName = pkg, label = label, isMediaApp = isMedia)
            }
            .distinctBy { it.packageName }
            .sortedWith(compareByDescending<AppInfo> { it.isMediaApp }.thenBy { it.label.lowercase() })

        cachedApps = apps
        lastAppsScanMs = now
        return apps
    }

    // --- 3. SCREEN ON / OFF ---

    fun isDeviceAdminActive(): Boolean {
        return devicePolicyManager.isAdminActive(TabletDeviceAdminReceiver.componentName(context))
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(): String {
        return runCatching {
            val wakeLock = powerManager.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "KidsTablet:ScreenWakeLock"
            )
            wakeLock.acquire(3_000L)
            "Ekran wybudzony"
        }.getOrElse { e ->
            Log.e(TAG, "Wake screen failed", e)
            "Blad wybudzania ekranu: ${e.message}"
        }
    }

    private fun lockScreen(): String {
        if (!isDeviceAdminActive()) {
            return "Brak uprawnien Device Admin - aktywuj na tablecie"
        }
        return runCatching {
            devicePolicyManager.lockNow()
            "Ekran zablokowany"
        }.getOrElse { e ->
            Log.e(TAG, "Lock screen failed", e)
            "Blad blokady ekranu: ${e.message}"
        }
    }

    // --- 4. BLUETOOTH & SPEAKER/HEADPHONES SWITCHING ---

    fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun setBluetoothEnabled(enable: Boolean): String {
        val adapter = bluetoothAdapter ?: return "Brak modulu Bluetooth na tablecie"
        if (!hasBluetoothConnectPermission()) {
            return "Brak uprawnienia BLUETOOTH_CONNECT"
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val ok = if (enable) adapter.enable() else adapter.disable()
            if (enable) {
                scope.launch {
                    delay(1500L)
                    bindA2dpProxy()
                }
            }
            return if (ok) {
                if (enable) "Bluetooth WLACZONY (Sluchawki)" else "Bluetooth WYLACZONY (Glosnik tabletu)"
            } else {
                "System odrzucil zmiane stanu Bluetooth"
            }
        } else {
            // Android 13+ blokuje ciche adapter.enable()/disable() dla aplikacji spoza systemu.
            // Otwieramy panel szybkich ustawien Bluetooth, aby uzytkownik/system mogl przelaczyc BT.
            return openBluetoothSettingsPanel(enable)
        }
    }

    private fun openBluetoothSettingsPanel(wantEnable: Boolean): String {
        wakeScreen()
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        } else {
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return runCatching {
            context.startActivity(intent)
            val targetLabel = if (wantEnable) "WLACZ" else "WYLACZ"
            "Android 13+: otwarto panel Bluetooth ($targetLabel)"
        }.getOrElse { e ->
            "Nie udalo sie otworzyc ustawien Bluetooth: ${e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectBluetoothHeadphones(macAddress: String): String {
        val adapter = bluetoothAdapter ?: return "Brak modulu Bluetooth"
        if (!hasBluetoothConnectPermission()) return "Brak uprawnienia BLUETOOTH_CONNECT"
        if (macAddress.isBlank()) return "Brak adresu MAC sluchawek"

        if (!adapter.isEnabled) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                adapter.enable()
                scope.launch {
                    delay(2200L)
                    bindA2dpProxy()
                    delay(600L)
                    connectA2dpInternal(macAddress)
                }
                return "Wlaczam Bluetooth i lacze ze sluchawkami ($macAddress)..."
            } else {
                openBluetoothSettingsPanel(true)
                return "Android 13+: wlacz Bluetooth w panelu, aby polaczyc $macAddress"
            }
        }

        return connectA2dpInternal(macAddress)
    }

    @SuppressLint("MissingPermission")
    private fun connectA2dpInternal(macAddress: String): String {
        val adapter = bluetoothAdapter ?: return "Brak adaptera BT"
        val device = runCatching { adapter.getRemoteDevice(macAddress) }.getOrNull()
            ?: return "Nieprawidlowy adres MAC: $macAddress"

        val proxy = a2dpProxy
        if (proxy == null) {
            bindA2dpProxy()
            scope.launch {
                delay(1000L)
                a2dpProxy?.let { invokeA2dpConnect(it, device) }
            }
            return "Inicjowanie profilu A2DP dla ${device.name ?: macAddress}..."
        }

        return invokeA2dpConnect(proxy, device)
    }

    @SuppressLint("MissingPermission")
    private fun invokeA2dpConnect(proxy: BluetoothA2dp, device: BluetoothDevice): String {
        return runCatching {
            val connectMethod = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
            val result = connectMethod.invoke(proxy, device) as? Boolean ?: false
            val devName = device.name ?: device.address
            if (result) {
                "Laczenie A2DP z: $devName"
            } else {
                "Wyslano zadanie polaczenia A2DP do: $devName"
            }
        }.getOrElse { e ->
            Log.e(TAG, "A2DP connect reflection error", e)
            "Blad A2DP connect (${device.name ?: device.address}): ${e.cause?.message ?: e.message}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun getPairedBluetoothDevices(): Pair<List<BluetoothDeviceInfo>, String?> {
        val adapter = bluetoothAdapter ?: return emptyList<BluetoothDeviceInfo>() to null
        if (!hasBluetoothConnectPermission()) return emptyList<BluetoothDeviceInfo>() to null

        val connectedAddresses = runCatching {
            a2dpProxy?.connectedDevices?.map { it.address }?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())

        val bonded = runCatching { adapter.bondedDevices ?: emptySet() }.getOrDefault(emptySet())
        val list = bonded.map { device ->
            BluetoothDeviceInfo(
                name = device.name?.takeIf { it.isNotBlank() } ?: device.address,
                address = device.address,
                isConnected = connectedAddresses.contains(device.address)
            )
        }.sortedByDescending { it.isConnected }

        val activeAddress = connectedAddresses.firstOrNull()
        return list to activeAddress
    }

    fun buildStatus(includeApps: Boolean = true): TabletStatus {
        val (btDevices, activeBt) = getPairedBluetoothDevices()
        return TabletStatus(
            profile = prefs.profile.id,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            volumePercent = getVolumePercent(),
            isMuted = isStreamMuted(),
            isScreenOn = powerManager.isInteractive,
            isBluetoothEnabled = bluetoothAdapter?.isEnabled == true,
            pairedBluetoothDevices = btDevices,
            activeBluetoothDeviceAddress = activeBt,
            installedApps = if (includeApps) getInstalledApps() else cachedApps,
            isDeviceAdminActive = isDeviceAdminActive(),
            androidSdkInt = Build.VERSION.SDK_INT,
            lastActionMessage = lastActionMessage,
            timestamp = System.currentTimeMillis()
        )
    }

    companion object {
        private const val TAG = "DeviceController"
        private const val APPS_CACHE_TTL_MS = 60_000L
    }
}
