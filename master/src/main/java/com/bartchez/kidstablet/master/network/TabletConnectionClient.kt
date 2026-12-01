package com.bartchez.kidstablet.master.network

import android.util.Log
import com.bartchez.kidstablet.common.ChildProfile
import com.bartchez.kidstablet.common.CommandType
import com.bartchez.kidstablet.common.ControlCommand
import com.bartchez.kidstablet.common.NetworkLog
import com.bartchez.kidstablet.common.ProtocolConstants
import com.bartchez.kidstablet.common.ProtocolJson
import com.bartchez.kidstablet.common.TabletStatus
import com.bartchez.kidstablet.common.WireMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.net.InetSocketAddress
import java.net.Socket

data class TabletUiState(
    val profile: ChildProfile,
    val isConnected: Boolean = false,
    val hostIp: String? = null,
    val status: TabletStatus? = null,
    val connectionNote: String = "Szukanie tabletu w sieci Wi-Fi..."
)

class TabletConnectionClient(
    val profile: ChildProfile,
    private val scope: CoroutineScope,
    private val manualIpProvider: () -> String
) {
    private val _uiState = MutableStateFlow(TabletUiState(profile = profile))
    val uiState: StateFlow<TabletUiState> = _uiState.asStateFlow()

    @Volatile
    private var discoveredHost: String? = null

    @Volatile
    private var discoveredPort: Int = ProtocolConstants.TCP_CONTROL_PORT

    @Volatile
    private var currentSocket: Socket? = null

    @Volatile
    private var currentWriter: BufferedWriter? = null

    private var connectionLoopJob: Job? = null

    fun start() {
        if (connectionLoopJob?.isActive == true) return
        connectionLoopJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val targetHost = resolveTargetHost()
                if (targetHost.isNullOrBlank()) {
                    _uiState.value = _uiState.value.copy(
                        isConnected = false,
                        hostIp = null,
                        connectionNote = "Szukanie tabletu (${profile.displayName})..."
                    )
                    delay(ProtocolConstants.RECONNECT_INTERVAL_MS)
                    continue
                }

                connectAndRunSession(targetHost, discoveredPort)
                // Auto-reconnect co 2 sekundy po utracie polaczenia lub wybudzeniu radia
                delay(ProtocolConstants.RECONNECT_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        connectionLoopJob?.cancel()
        connectionLoopJob = null
        closeSocketQuietly()
    }

    fun onEndpointDiscovered(host: String, port: Int) {
        val changed = discoveredHost != host || discoveredPort != port
        discoveredHost = host
        discoveredPort = port
        if (changed && !_uiState.value.isConnected) {
            Log.i(TAG, "[${profile.id}] Discovered at $host:$port")
        }
    }

    fun forceReconnect() {
        closeSocketQuietly()
    }

    fun sendCommand(command: ControlCommand) {
        scope.launch(Dispatchers.IO) {
            val writer = currentWriter ?: return@launch
            runCatching {
                val payload = ProtocolJson.encodeMessage(WireMessage.ofCommand(command))
                synchronized(writer) {
                    writer.write(payload)
                    writer.newLine()
                    writer.flush()
                }
            }.onFailure { e ->
                Log.w(TAG, "[${profile.id}] Send failed (${command.type}): ${e.message}")
                closeSocketQuietly()
            }
        }
    }

    private fun resolveTargetHost(): String? {
        val manual = manualIpProvider().trim()
        // Jesli uzytkownik wpisal reczne IP, uzyj go jako priorytetu; w przeciwnym razie auto-wykryte IP
        return manual.takeIf { it.isNotBlank() } ?: discoveredHost?.takeIf { it.isNotBlank() }
    }

    private suspend fun connectAndRunSession(host: String, port: Int) {
        var socket: Socket? = null
        try {
            _uiState.value = _uiState.value.copy(
                hostIp = host,
                connectionNote = "Łączenie z $host..."
            )
            socket = Socket().apply {
                tcpNoDelay = true
                keepAlive = true
                soTimeout = ProtocolConstants.SOCKET_READ_TIMEOUT_MS
                connect(InetSocketAddress(host, port), ProtocolConstants.SOCKET_CONNECT_TIMEOUT_MS)
            }
            currentSocket = socket

            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            currentWriter = writer

            _uiState.value = _uiState.value.copy(
                isConnected = true,
                hostIp = host,
                connectionNote = "Połączono ($host)"
            )
            Log.i(TAG, "[${profile.id}] Connected to $host:$port")
            NetworkLog.log(profile.id, "Polaczono TCP z $host:$port")

            // Popros o pelny stan (w tym aplikacje i liste BT)
            sendCommand(ControlCommand(CommandType.REQUEST_STATUS))

            val pingJob = scope.launch(Dispatchers.IO) {
                while (isActive && !socket.isClosed) {
                    delay(ProtocolConstants.STATUS_HEARTBEAT_INTERVAL_MS)
                    sendCommand(ControlCommand(CommandType.PING))
                }
            }

            try {
                while (scope.isActive && !socket.isClosed) {
                    val line = reader.readLine() ?: break
                    val msg = ProtocolJson.decodeMessage(line) ?: continue
                    val incoming = msg.status
                    if (msg.kind == WireMessage.KIND_STATUS && incoming != null) {
                        val mergedApps = if (incoming.installedApps.isNotEmpty()) {
                            incoming.installedApps
                        } else {
                            _uiState.value.status?.installedApps.orEmpty()
                        }
                        _uiState.value = _uiState.value.copy(
                            isConnected = true,
                            hostIp = host,
                            status = incoming.copy(installedApps = mergedApps),
                            connectionNote = "Połączono ($host)"
                        )
                    }
                }
            } finally {
                pingJob.cancel()
            }
        } catch (e: Exception) {
            Log.w(TAG, "[${profile.id}] Connection error ($host:$port): ${e.message}")
            NetworkLog.log(profile.id, "Blad polaczenia ($host:$port): ${e.message}")
        } finally {
            currentWriter = null
            runCatching { socket?.close() }
            if (currentSocket === socket) {
                currentSocket = null
            }
            _uiState.value = _uiState.value.copy(
                isConnected = false,
                connectionNote = "Offline • Ponawianie za 2s..."
            )
        }
    }

    private fun closeSocketQuietly() {
        currentWriter = null
        runCatching { currentSocket?.close() }
        currentSocket = null
    }

    companion object {
        private const val TAG = "TabletConnectionClient"
    }
}
