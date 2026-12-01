package com.bartchez.kidstablet.master.network

import android.content.Context
import com.bartchez.kidstablet.common.ChildProfile
import com.bartchez.kidstablet.common.CommandType
import com.bartchez.kidstablet.common.ControlCommand
import com.bartchez.kidstablet.master.MasterPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class MasterController(
    context: Context,
    val prefs: MasterPreferences
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val oliwiaClient = TabletConnectionClient(
        profile = ChildProfile.OLIWIA,
        scope = scope,
        manualIpProvider = { prefs.getManualIp(ChildProfile.OLIWIA) }
    )

    val wiktorClient = TabletConnectionClient(
        profile = ChildProfile.WIKTOR,
        scope = scope,
        manualIpProvider = { prefs.getManualIp(ChildProfile.WIKTOR) }
    )

    private val discoveryManager = TabletDiscoveryManager(
        context = context.applicationContext,
        scope = scope,
        isProfileConnected = { profile -> clientFor(profile).uiState.value.isConnected }
    ) { endpoint ->
        clientFor(endpoint.profile).onEndpointDiscovered(endpoint.host, endpoint.port)
    }

    val masterLocalIp = discoveryManager.localIp
    val isScanning = discoveryManager.isScanning

    fun triggerScan() {
        discoveryManager.triggerImmediateScan()
    }

    fun clientFor(profile: ChildProfile): TabletConnectionClient = when (profile) {
        ChildProfile.OLIWIA -> oliwiaClient
        ChildProfile.WIKTOR -> wiktorClient
    }

    fun start() {
        discoveryManager.start()
        oliwiaClient.start()
        wiktorClient.start()
    }

    fun stop() {
        discoveryManager.stop()
        oliwiaClient.stop()
        wiktorClient.stop()
        scope.cancel()
    }

    fun muteAll() {
        val cmd = ControlCommand(CommandType.SET_MUTE, boolValue = true)
        oliwiaClient.sendCommand(cmd)
        wiktorClient.sendCommand(cmd)
    }

    fun screenOffAll() {
        val cmd = ControlCommand(CommandType.SCREEN_OFF)
        oliwiaClient.sendCommand(cmd)
        wiktorClient.sendCommand(cmd)
    }

    fun updateManualIps(oliwiaIp: String, wiktorIp: String) {
        prefs.setManualIp(ChildProfile.OLIWIA, oliwiaIp)
        prefs.setManualIp(ChildProfile.WIKTOR, wiktorIp)
        oliwiaClient.forceReconnect()
        wiktorClient.forceReconnect()
    }
}
