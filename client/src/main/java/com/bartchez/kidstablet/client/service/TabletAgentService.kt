package com.bartchez.kidstablet.client.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bartchez.kidstablet.client.ClientMainActivity
import com.bartchez.kidstablet.client.ClientPreferences
import com.bartchez.kidstablet.client.R
import com.bartchez.kidstablet.client.control.DeviceController
import com.bartchez.kidstablet.common.CommandType
import com.bartchez.kidstablet.common.DiscoveryBeacon
import com.bartchez.kidstablet.common.NetworkLog
import com.bartchez.kidstablet.common.ProtocolConstants
import com.bartchez.kidstablet.common.ProtocolJson
import com.bartchez.kidstablet.common.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

data class AgentRuntimeState(
    val isRunning: Boolean = false,
    val profileName: String = "OLIWIA",
    val localIp: String = "Brak Wi-Fi",
    val connectedMasterIp: String? = null,
    val lastCommandSummary: String = "Oczekiwanie na polaczenie z radiem..."
)

class TabletAgentService : Service() {

    private lateinit var prefs: ClientPreferences
    private lateinit var controller: DeviceController
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var wakeLock: PowerManager.WakeLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var serverSocket: ServerSocket? = null
    private var connectivityManager: ConnectivityManager? = null
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null

    private val activeWriters = CopyOnWriteArrayList<BufferedWriter>()
    private var stateReceiverRegistered = false

    private val systemStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            serviceScope.launch {
                delay(300L)
                broadcastCurrentStatus(includeApps = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = ClientPreferences(this)
        controller = DeviceController(this, prefs)

        createNotificationChannel()
        startForegroundCompat()
        acquireLocks()
        registerSystemReceivers()
        registerWifiNetworkCallback()

        startUdpDiscoveryBroadcaster()
        startUdpProbeResponder()
        registerNsdService()
        startTcpServer()
        startHeartbeatLoop()
        NetworkLog.log("AGENT", "Start uslugi (profil=${prefs.profile.id}, IP=${getLocalIpv4Address() ?: "brak"})")

        updateRuntimeState(
            isRunning = true,
            profileName = prefs.profile.displayName,
            localIp = getLocalIpv4Address() ?: "Brak Wi-Fi"
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_REFRESH_PROFILE) {
            reregisterNsdService()
            updateRuntimeState(
                isRunning = true,
                profileName = prefs.profile.displayName,
                localIp = getLocalIpv4Address() ?: "Brak Wi-Fi"
            )
            updateNotification()
            serviceScope.launch { broadcastCurrentStatus(includeApps = true) }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterWifiNetworkCallback()
        unregisterSystemReceivers()
        unregisterNsdService()
        runCatching { serverSocket?.close() }
        activeWriters.clear()
        controller.release()
        releaseLocks()
        serviceScope.cancel()
        _runtimeState.value = AgentRuntimeState(isRunning = false, profileName = prefs.profile.displayName)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // --- FOREGROUND NOTIFICATION ---

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Kids Tablet Agent",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Utrzymuje lokalne polaczenie Wi-Fi z radiem Jeep"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, ClientMainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val masterIp = _runtimeState.value.connectedMasterIp
        val content = if (masterIp != null) {
            "Profil: ${prefs.profile.displayName} • Polaczono z radiem ($masterIp)"
        } else {
            "Profil: ${prefs.profile.displayName} • Nasluch w sieci Wi-Fi..."
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Kids Tablet Agent")
            .setContentText(content)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    // --- LOCKS & RECEIVERS ---

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KidsTablet:AgentWakeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wm.createMulticastLock("KidsTablet:MulticastLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
    }

    private fun registerSystemReceivers() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemStateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(systemStateReceiver, filter)
        }
        stateReceiverRegistered = true
    }

    private fun registerWifiNetworkCallback() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    serviceScope.launch {
                        delay(800L)
                        val ip = getLocalIpv4Address() ?: "Brak Wi-Fi"
                        updateRuntimeState(localIp = ip)
                        updateNotification()
                        reregisterNsdService()
                        NetworkLog.log("WIFI", "Polaczono z Wi-Fi (IP: $ip) - odswiezono rozglaszanie")
                    }
                }

                override fun onLost(network: Network) {
                    serviceScope.launch {
                        delay(500L)
                        val ip = getLocalIpv4Address() ?: "Brak Wi-Fi"
                        updateRuntimeState(localIp = ip)
                        updateNotification()
                        NetworkLog.log("WIFI", "Utracono Wi-Fi (obecne IP: $ip)")
                    }
                }
            }
            wifiNetworkCallback = callback
            cm.registerNetworkCallback(request, callback)
        }
    }

    private fun unregisterWifiNetworkCallback() {
        runCatching {
            wifiNetworkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
            wifiNetworkCallback = null
        }
    }

    private fun unregisterSystemReceivers() {
        if (stateReceiverRegistered) {
            runCatching { unregisterReceiver(systemStateReceiver) }
            stateReceiverRegistered = false
        }
    }

    // --- UDP BROADCAST DISCOVERY (PORT 8888) ---

    private fun startUdpDiscoveryBroadcaster() {
        serviceScope.launch {
            while (isActive) {
                runCatching {
                    val beacon = DiscoveryBeacon(
                        profile = prefs.profile.id,
                        deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        tcpPort = ProtocolConstants.TCP_CONTROL_PORT,
                        androidSdkInt = Build.VERSION.SDK_INT,
                        timestamp = System.currentTimeMillis()
                    )
                    val payload = ProtocolJson.encodeBeacon(beacon).toByteArray(Charsets.UTF_8)
                    val targets = getBroadcastAddresses()

                    DatagramSocket().use { socket ->
                        socket.broadcast = true
                        for (addr in targets) {
                            runCatching {
                                val packet = DatagramPacket(
                                    payload,
                                    payload.size,
                                    addr,
                                    ProtocolConstants.UDP_DISCOVERY_PORT
                                )
                                socket.send(packet)
                            }
                        }
                    }

                    val ip = getLocalIpv4Address() ?: "Brak Wi-Fi"
                    if (_runtimeState.value.localIp != ip) {
                        updateRuntimeState(localIp = ip)
                    }
                }.onFailure { e ->
                    Log.w(TAG, "UDP beacon error: ${e.message}")
                }
                delay(ProtocolConstants.DISCOVERY_BEACON_INTERVAL_MS)
            }
        }
    }

    private fun getBroadcastAddresses(): List<InetAddress> {
        val result = linkedSetOf<InetAddress>()
        runCatching { result.add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    val bcast = ifaceAddr.broadcast
                    if (bcast is Inet4Address) {
                        result.add(bcast)
                    }
                }
            }
        }
        return result.toList()
    }

    private fun startUdpProbeResponder() {
        serviceScope.launch {
            val buffer = ByteArray(1024)
            while (isActive) {
                try {
                    DatagramSocket(null).apply {
                        reuseAddress = true
                        broadcast = true
                        bind(java.net.InetSocketAddress(ProtocolConstants.UDP_DISCOVERY_PORT))
                    }.use { socket ->
                        NetworkLog.log("UDP", "Nasluch zapytan odkrywania na porcie ${ProtocolConstants.UDP_DISCOVERY_PORT}")
                        while (isActive && !socket.isClosed) {
                            val packet = DatagramPacket(buffer, buffer.size)
                            socket.receive(packet)
                            val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                            if (text == "KIDS_TABLET_DISCOVER_V1") {
                                val senderAddr = packet.address ?: continue
                                val beacon = DiscoveryBeacon(
                                    profile = prefs.profile.id,
                                    deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                                    tcpPort = ProtocolConstants.TCP_CONTROL_PORT,
                                    androidSdkInt = Build.VERSION.SDK_INT,
                                    timestamp = System.currentTimeMillis()
                                )
                                val reply = ProtocolJson.encodeBeacon(beacon).toByteArray(Charsets.UTF_8)
                                socket.send(
                                    DatagramPacket(reply, reply.size, senderAddr, ProtocolConstants.UDP_DISCOVERY_PORT)
                                )
                                NetworkLog.log("UDP", "Odpowiedziano unicast do radia ${senderAddr.hostAddress}")
                            }
                        }
                    }
                } catch (e: Exception) {
                    NetworkLog.log("UDP", "Restart nasluchu probe: ${e.message}")
                    delay(ProtocolConstants.RECONNECT_INTERVAL_MS)
                }
            }
        }
    }

    // --- NSD (mDNS) REGISTRATION ---

    private fun registerNsdService() {
        runCatching {
            nsdManager = getSystemService(Context.NSD_SERVICE) as? NsdManager
            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "${ProtocolConstants.NSD_SERVICE_NAME_PREFIX}${prefs.profile.id}"
                serviceType = ProtocolConstants.NSD_SERVICE_TYPE
                port = ProtocolConstants.TCP_CONTROL_PORT
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    Log.i(TAG, "NSD registered: ${info.serviceName}")
                }
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD registration failed: $errorCode")
                }
                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            }
            nsdRegistrationListener = listener
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun unregisterNsdService() {
        runCatching {
            nsdRegistrationListener?.let { nsdManager?.unregisterService(it) }
            nsdRegistrationListener = null
        }
    }

    private fun reregisterNsdService() {
        unregisterNsdService()
        registerNsdService()
    }

    // --- TCP SERVER (PORT 8889) ---

    private fun startTcpServer() {
        serviceScope.launch {
            while (isActive) {
                try {
                    val server = ServerSocket(ProtocolConstants.TCP_CONTROL_PORT).apply {
                        reuseAddress = true
                    }
                    serverSocket = server
                    Log.i(TAG, "TCP control server listening on port ${ProtocolConstants.TCP_CONTROL_PORT}")
                    NetworkLog.log("TCP", "Serwer nasluchuje na porcie ${ProtocolConstants.TCP_CONTROL_PORT}")

                    while (isActive && !server.isClosed) {
                        val clientSocket = server.accept()
                        launch { handleMasterConnection(clientSocket) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "TCP server loop restart: ${e.message}")
                    delay(ProtocolConstants.RECONNECT_INTERVAL_MS)
                }
            }
        }
    }

    private suspend fun handleMasterConnection(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        Log.i(TAG, "Master connected from $remoteIp")
        NetworkLog.log("TCP", "Polaczono z radiem $remoteIp")
        socket.tcpNoDelay = true
        socket.keepAlive = true

        val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        activeWriters.add(writer)
        updateRuntimeState(connectedMasterIp = remoteIp, lastCommandSummary = "Polaczono z radiem $remoteIp")
        updateNotification()

        try {
            // Wyslij natychmiast pelny stan wraz z lista aplikacji i urzadzen BT
            sendMessage(writer, WireMessage.ofStatus(controller.buildStatus(includeApps = true)))

            while (serviceScope.isActive && !socket.isClosed) {
                val line = reader.readLine() ?: break
                val msg = ProtocolJson.decodeMessage(line) ?: continue
                val cmd = msg.command
                if (msg.kind == WireMessage.KIND_COMMAND && cmd != null) {
                    if (cmd.type == CommandType.PING) {
                        sendMessage(writer, WireMessage.pong())
                    } else {
                        val resultText = controller.executeCommand(cmd)
                        updateRuntimeState(lastCommandSummary = resultText)
                        val includeApps = cmd.type == CommandType.REQUEST_STATUS
                        sendMessage(writer, WireMessage.ofStatus(controller.buildStatus(includeApps = includeApps)))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Master connection ($remoteIp) closed: ${e.message}")
        } finally {
            activeWriters.remove(writer)
            runCatching { socket.close() }
            if (activeWriters.isEmpty()) {
                updateRuntimeState(
                    connectedMasterIp = null,
                    lastCommandSummary = "Rozlaczono - oczekiwanie na radio..."
                )
                updateNotification()
            }
        }
    }

    private fun startHeartbeatLoop(): Job = serviceScope.launch {
        while (isActive) {
            delay(ProtocolConstants.STATUS_HEARTBEAT_INTERVAL_MS)
            if (activeWriters.isNotEmpty()) {
                broadcastCurrentStatus(includeApps = false)
            }
        }
    }

    private fun broadcastCurrentStatus(includeApps: Boolean) {
        if (activeWriters.isEmpty()) return
        val statusMsg = WireMessage.ofStatus(controller.buildStatus(includeApps = includeApps))
        for (writer in activeWriters) {
            runCatching { sendMessage(writer, statusMsg) }
        }
    }

    private fun sendMessage(writer: BufferedWriter, message: WireMessage) {
        val payload = ProtocolJson.encodeMessage(message)
        synchronized(writer) {
            writer.write(payload)
            writer.newLine()
            writer.flush()
        }
    }

    private fun updateRuntimeState(
        isRunning: Boolean = _runtimeState.value.isRunning,
        profileName: String = _runtimeState.value.profileName,
        localIp: String = _runtimeState.value.localIp,
        connectedMasterIp: String? = _runtimeState.value.connectedMasterIp,
        lastCommandSummary: String = _runtimeState.value.lastCommandSummary
    ) {
        _runtimeState.value = AgentRuntimeState(
            isRunning = isRunning,
            profileName = profileName,
            localIp = localIp,
       