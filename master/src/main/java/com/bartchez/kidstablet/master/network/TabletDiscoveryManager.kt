package com.bartchez.kidstablet.master.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import com.bartchez.kidstablet.common.ChildProfile
import com.bartchez.kidstablet.common.ProtocolConstants
import com.bartchez.kidstablet.common.ProtocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

data class DiscoveredEndpoint(
    val profile: ChildProfile,
    val host: String,
    val port: Int,
    val source: String
)

class TabletDiscoveryManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onDiscovered: (DiscoveredEndpoint) -> Unit
) {
    private var udpJob: Job? = null
    private var udpSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start() {
        acquireMulticastLock()
        startUdpListener()
        startNsdDiscovery()
    }

    fun stop() {
        udpJob?.cancel()
        runCatching { udpSocket?.close() }
        udpSocket = null
        stopNsdDiscovery()
        releaseMulticastLock()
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

                    while (isActive && !socket.isClosed) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress ?: continue
                        val payload = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val beacon = ProtocolJson.decodeBeacon(payload) ?: continue
                        val profile = ChildProfile.fromId(beacon.profile) ?: continue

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

                @Suppress("DEPRECATION")
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    val name = serviceInfo.serviceName ?: return
                    if (!name.startsWith(ProtocolConstants.NSD_SERVICE_NAME_PREFIX, ignoreCase = true)) return

                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            Log.w(TAG, "NSD resolve failed ($errorCode) for ${info.serviceName}")
                        }

                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host?.hostAddress ?: return
                            val rawProfile = info.serviceName.removePrefix(ProtocolConstants.NSD_SERVICE_NAME_PREFIX)
                            val profile = ChildProfile.fromId(rawProfile) ?: return
                            onDiscovered(
                                DiscoveredEndpoint(
                                    profile = profile,
                                    host = host,
                                    port = info.port,
                                    source = "NSD"
                                )
                            )
                        }
                    })
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            }
            discoveryListener = listener
            manager.discoverServices(ProtocolConstants.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun stopNsdDiscovery() {
        runCatching {
            discoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
            discoveryListener = null
        }
    }

    companion object {
        private const val TAG = "TabletDiscoveryManager"
    }
}
