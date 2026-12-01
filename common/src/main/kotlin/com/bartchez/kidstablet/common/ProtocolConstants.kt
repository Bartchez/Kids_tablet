package com.bartchez.kidstablet.common

object ProtocolConstants {
    /** Port UDP do automatycznego wykrywania tabletow w sieci LAN (UniFi Mobile Router). */
    const val UDP_DISCOVERY_PORT = 8888

    /** Port TCP dwukierunkowego kanalu sterowania i raportowania stanu. */
    const val TCP_CONTROL_PORT = 8889

    /** Typ uslugi NSD (mDNS) jako dodatkowy mechanizm odkrywania w sieci lokalnej. */
    const val NSD_SERVICE_TYPE = "_kidstablet._tcp."
    const val NSD_SERVICE_NAME_PREFIX = "KidsTablet-"

    /** Interwaly komunikacji i auto-reconnect. */
    const val RECONNECT_INTERVAL_MS = 2_000L
    const val DISCOVERY_BEACON_INTERVAL_MS = 2_500L
    const val STATUS_HEARTBEAT_INTERVAL_MS = 4_000L
    const val SOCKET_CONNECT_TIMEOUT_MS = 3_000
    const val SOCKET_READ_TIMEOUT_MS = 12_000

    /** Popularne aplikacje multimedialne dla szybkiego uruchamiania i sortowania. */
    val KNOWN_MEDIA_PACKAGES: Map<String, String> = linkedMapOf(
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.kids" to "YouTube Kids",
        "com.netflix.mediaclient" to "Netflix",
        "com.disney.disneyplus" to "Disney+",
        "org.videolan.vlc" to "VLC",
        "com.amazon.avod.thirdpartyclient" to "Prime Video",
        "com.wbd.stream" to "Max",
        "com.hbo.hbonow" to "HBO",
        "com.spotify.music" to "Spotify",
        "pl.tvn.player" to "Player",
        "pl.polsatbox.go" to "Polsat Box Go",
        "com.canalplus.android.mycanal" to "CANAL+",
        "com.mxtech.videoplayer.ad" to "MX Player",
        "com.mxtech.videoplayer.pro" to "MX Player Pro"
    )
}
