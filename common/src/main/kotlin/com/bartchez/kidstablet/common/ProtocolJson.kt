package com.bartchez.kidstablet.common

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object ProtocolJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encodeBeacon(beacon: DiscoveryBeacon): String = json.encodeToString(beacon)

    fun decodeBeacon(raw: String): DiscoveryBeacon? = runCatching {
        val parsed = json.decodeFromString<DiscoveryBeacon>(raw.trim())
        if (parsed.magic == "KIDS_TABLET_V1") parsed else null
    }.getOrNull()

    fun encodeMessage(message: WireMessage): String = json.encodeToString(message)

    fun decodeMessage(raw: String): WireMessage? = runCatching {
        json.decodeFromString<WireMessage>(raw.trim())
    }.getOrNull()
}
