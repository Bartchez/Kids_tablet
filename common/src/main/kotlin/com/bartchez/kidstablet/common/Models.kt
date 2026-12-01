package com.bartchez.kidstablet.common

import kotlinx.serialization.Serializable

@Serializable
enum class ChildProfile(val id: String, val displayName: String) {
    OLIWIA("OLIWIA", "OLIWIA"),
    WIKTOR("WIKTOR", "WIKTOR");

    companion object {
        fun fromId(raw: String?): ChildProfile? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull {
                it.id.equals(raw.trim(), ignoreCase = true) ||
                    it.displayName.equals(raw.trim(), ignoreCase = true)
            }
        }
    }
}

@Serializable
data class DiscoveryBeacon(
    val magic: String = "KIDS_TABLET_V1",
    val profile: String,
    val deviceName: String,
    val tcpPort: Int = ProtocolConstants.TCP_CONTROL_PORT,
    val androidSdkInt: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
)

@Serializable
data class AppInfo(
    val packageName: String,
    val label: String,
    val isMediaApp: Boolean = false
)

@Serializable
data class BluetoothDeviceInfo(
    val name: String,
    val address: String,
    val isConnected: Boolean = false
)

@Serializable
data class TabletStatus(
    val profile: String,
    val deviceName: String,
    val volumePercent: Int,
    val isMuted: Boolean,
    val isScreenOn: Boolean,
    val isBluetoothEnabled: Boolean,
    val pairedBluetoothDevices: List<BluetoothDeviceInfo> = emptyList(),
    val activeBluetoothDeviceAddress: String? = null,
    val installedApps: List<AppInfo> = emptyList(),
    val isDeviceAdminActive: Boolean = false,
    val androidSdkInt: Int = 0,
    val lastActionMessage: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@Serializable
enum class CommandType {
    SET_VOLUME,
    TOGGLE_MUTE,
    SET_MUTE,
    LAUNCH_APP,
    SCREEN_ON,
    SCREEN_OFF,
    SET_BLUETOOTH,
    CONNECT_BT_DEVICE,
    REQUEST_STATUS,
    PING
}

@Serializable
data class ControlCommand(
    val type: CommandType,
    val intValue: Int? = null,
    val boolValue: Boolean? = null,
    val stringValue: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@Serializable
data class WireMessage(
    val kind: String, // "COMMAND", "STATUS", "PONG", "ERROR"
    val command: ControlCommand? = null,
    val status: TabletStatus? = null,
    val error: String? = null
) {
    companion object {
        const val KIND_COMMAND = "COMMAND"
        const val KIND_STATUS = "STATUS"
        const val KIND_PONG = "PONG"
        const val KIND_ERROR = "ERROR"

        fun ofCommand(command: ControlCommand) = WireMessage(kind = KIND_COMMAND, command = command)
        fun ofStatus(status: TabletStatus) = WireMessage(kind = KIND_STATUS, status = status)
        fun ofError(message: String) = WireMessage(kind = KIND_ERROR, error = message)
        fun pong() = WireMessage(kind = KIND_PONG)
    }
}
