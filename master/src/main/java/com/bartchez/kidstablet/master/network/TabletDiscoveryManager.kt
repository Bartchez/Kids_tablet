package com.bartchez.kidstablet.master.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import com.bartchez.kidstablet.common.ChildProfile
import com.bartchez.kidstablet.common.NetworkLog
import com.bartchez.kidstablet.common.ProtocolConstants
import com.bartchez.kidstablet.common.ProtocolJson
import com.bartchez.kidstablet.common.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredEndpoint(
    val profile: ChildProfile,
    val host: String,
    val port: Int,
    val source: String
)

class TabletDiscoveryManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isProfileConnected: (ChildProfile) -> Boolean,
    private val onDiscovered: (DiscoveredEndpoint) -> Unit
) {
    private val _localIp = MutableStateFlow("Brak Wi-Fi")
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var udpJob: Job? = null
    private var udpProbeJob: Job? = null
    private var subnetScanJob: Job? = null
    private var udpSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private val nsdResolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val nsdResolving = AtomicBoolean(false)

    fun start() {
        acquireMulticastLock()
        updateLocalIp()
        startUdpListener()
        startUdpProbeSender()
        startNsdDiscovery()
        startPeriodicSubnetScan()
    }

    fun stop() {
        udpJob?.cancel()
        udpProbeJob?.cancel()
        subnetScanJob?.cancel()
        runCatching { udpSocket?.close() }
        udpSocket = null
        stopNsdDiscovery()
        releaseMulticastLock()
    }

    fun triggerImmediateScan() {
        scope.launch(Dispatchers.IO) {
            updateLocalIp()
            sendUdpDiscoveryProbe()
            scanLocalSubnet()
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wm.createMulticastLock("JeepRearControl:DiscoveryLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
        multicastLock = null
    }

    private fun updateLocalIp(): String? {
        val ip = getLocalIpv4Address()
        _localIp.value = ip ?: "Brak Wi-Fi"
        return ip
    }

    // --- 1. UDP LISTENER (port 8888) ---

    private fun startUdpListener() {
        udpJob?.cancel()
        udpJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(2048)
            while (isActive) {
                try {
                    val socket = DatagramSocket(null).apply {
                        reuseAddress = true
                        broadcast = true
                        bind(InetSocketAddress(ProtocolConstants.UDP_DISCOVERY_PORT))
                    }
                    udpSocket = socket
                    Log.i(TAG, "Listening for UDP discovery beacons on port ${ProtocolConstants.UDP_DISCOVERY_PORT}")
                    NetworkLog.log("UDP", "Nasluch na porcie ${ProtocolConstants.UDP_DISCOVERY_PORT} (IP radia: ${_localIp.value})")

                    while (isActive && !socket.isClosed) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress ?: continue
                        val payload = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val beacon = ProtocolJson.decodeBeacon(payload) ?: continue
                        val profile = ChildProfile.fromId(beacon.profile) ?: continue

                        NetworkLog.log("UDP", "Wykryto ${profile.id} pod $senderIp:${beacon.tcpPort}")
                        onDiscovered(
                            DiscoveredEndpoint(
                                profile = profile,
                                host = senderIp,
                                port = beacon.tcpPort,
                                source = "UDP"
                            )
                        )
                    }
                } catch (e: Exception) {
                    if (isActive) {
                        Log.w(TAG, "UDP discovery listener restart: ${e.message}")
                        delay(ProtocolConstants.RECONNECT_INTERVAL_MS)
                    }
                }
            }
        }
    }

    // --- 2. UDP ACTIVE PROBE (prosi tablety o bezposrednia odpowiedz unicast) ---

    private fun startUdpProbeSender() {
        udpProbeJob?.cancel()
        udpProbeJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (!allProfilesConnected()) {
                    sendUdpDiscoveryProbe()
                }
                delay(4_000L)
            }
        }
    }

    private fun sendUdpDiscoveryProbe() {
        runCatching {
            val payload = DISCOVER_PROBE_MESSAGE.toByteArray(Charsets.UTF_8)
            val targets = getBroadcastAddresses()
            DatagramSocket().use { socket ->
                socket.broadcast = true
                for (addr in targets) {
                    runCatching {
                        socket.send(
                            DatagramPacket(
                                payload,
                                payload.size,
                                addr,
                                ProtocolConstants.UDP_DISCOVERY_PORT
                            )
                        )
                    }
                }
            }
        }
    }

    // --- 3. AKTYWNY SKANER PODSIECI LAN TCP:8889 (dziala nawet gdy router blokuje UDP broadcast i mDNS!) ---

    private fun startPeriodicSubnetScan() {
        subnetScanJob?.cancel()
        subnetScanJob = scope.launch(Dispatchers.IO) {
            delay(1_200L)
            while (isActive) {
                updateLocalIp()
                if (!allProfilesConnected()) {
                    scanLocalSubnet()
                }
                delay(SUBNET_SCAN_INTERVAL_MS)
            }
        }
    }

    private suspend fun scanLocalSubnet() {
        if (!_isScanning.compareAndSet(false, true)) return
        try {
            val myIp = updateLocalIp() ?: return
            val parts = myIp.split(".")
            if (parts.size != 4) return
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
            val myLastOctet = parts[3].toIntOrNull() ?: -1

            Log.i(TAG, "Scanning LAN subnet $prefix.1-254 for port ${ProtocolConstants.TCP_CONTROL_PORT}")
            NetworkLog.log("SCAN", "Skanowanie sieci $prefix.1-254 (port ${ProtocolConstants.TCP_CONTROL_PORT})...")
            val semaphore = Semaphore(48)

            coroutineScope {
                (1..254).map { hostOctet ->
                    async(Dispatchers.IO) {
                        if (hostOctet == myLastOctet) return@async
                        if (allProfilesConnected()) return@async
                        val candidateIp = "$prefix.$hostOctet"
                        semaphore.withPermit {
                            probeTabletTcpEndpoint(candidateIp, ProtocolConstants.TCP_CONTROL_PORT)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            _isScanning.value = false
        }
    }

    private fun probeTabletTcpEndpoint(host: String, port: Int) {
        var socket: Socket? = null
        try {
            socket = Socket().apply {
                connect(InetSocketAddress(host, port), TCP_SCAN_CONNECT_TIMEOUT_MS)
                soTimeout = TCP_SCAN_READ_TIMEOUT_MS
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val firstLine = reader.readLine() ?: return
            val msg = ProtocolJson.decodeMessage(firstLine) ?: return
            val status = msg.status
            if (msg.kind == WireMessage.KIND_STATUS && status != null) {
                val profile = ChildProfile.fromId(status.profile) ?: return
                Log.i(TAG, "LAN TCP scan found ${profile.id} at $host:$port")
                NetworkLog.log("SCAN", "Znaleziono ${profile.id} pod $host:$port")
                onDiscovered(
                    DiscoveredEndpoint(
                        profile = profile,
                        host = host,
                        port = port,
                        source = "LAN-SCAN"
                    )
                )
            }
        } catch (_: Exception) {
            // Host nie nasluchuje na 8889 - ignorujemy
        } finally {
            runCatching { socket?.close() }
        }
    }

    // --- 4. NSD (mDNS) z kolejka sekwencyjna (naprawia FAILURE_ALREADY_ACTIVE na Android 8.1) ---

    private fun startNsdDiscovery() {
        runCatching {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = manager
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Log.w(TAG, "NSD start failed: $errorCode")
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String) {
                    Log.i(TAG, "NSD discovery started for $serviceType")
                }

                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    val name = serviceInfo.serviceName ?: return
                    if (!name.startsWith(ProtocolConstants.NSD_SERVICE_NAME_PREFIX, ignoreCase = true)) return
                    nsdResolveQueue.add(serviceInfo)
                    processNextNsdResolve()
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            }
            discoveryListener = listener
            manager.discoverServices(ProtocolConstants.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    @Suppress("DEPRECATION")
    private fun processNextNsdResolve() {
        val manager = nsdManager ?: return
        if (!nsdResolving.compareAndSet(false, true)) return
        val next = nsdResolveQueue.poll()
        if (next == null) {
            nsdResolving.set(false)
            return
        }
        runCatching {
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD resolve failed ($errorCode) for ${info.serviceName}")
                    nsdResolving.set(false)
                    processNextNsdResolve()
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    val rawProfile = info.serviceName.removePrefix(ProtocolConstants.NSD_SERVICE_NAME_PREFIX)
                    val profile = ChildProfile.fromId(rawProfile)
                    if (host != null && profile != null) {
                        onDiscovered(
                            DiscoveredEndpoint(
                                profile = profile,
                                host = host,
                                port = info.port,
                                source = "NSD"
                            )
                        )
                    }
                    nsdResolving.set(false)
                    processNextNsdResolve()
                }
            })
        }.onFailure {
            nsdResolving.set(false)
        }
    }

    private fun stopNsdDiscovery() {
        nsdResolveQueue.clear()
        nsdResolving.set(false)
        runCatching {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
            discoveryListener = null
        }
    }

    private fun allProfilesConnected(): Boolean =
        isProfileConnected(ChildProfile.OLIWIA) && isProfileConnected(ChildProfile.WIKTOR)

    private fun getLocalIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            var fallback: String? = null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (iface.name.startsWith("wlan", ignoreCase = true) ||
                            iface.name.startsWith("eth", ignoreCase = true)
                        ) {
                            return@runCatching ip
                        }
                        if (fallback == null) fallback = ip
                    }
                }
            }
            fallback
        }.getOrNull()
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

    companion object {
        private const val TAG = "TabletDiscoveryManager"
        const val DISCOVER_PROBE_MESSAGE = "KIDS_TABLET_DISCOVER_V1"
        private const val SUBNET_SCAN_INTERVAL_MS = 6_000L
        private const val TCP_SCAN_CONNECT_T