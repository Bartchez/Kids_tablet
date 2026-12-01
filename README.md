# Jeep Rear Control & Kids Tablet Agent

Dwuczęściowy system Android (Kotlin / Gradle) do lokalnego sterowania dwoma tylnymi tabletami dzieci (**Oliwia** i **Wiktor**) z poziomu jednostki głównej w **Jeep Grand Cherokee WL (Android 8.1 / API 27)** w lokalnej sieci Wi-Fi (router samochodowy **UniFi Mobile Router**) — bez chmury i bez Google Play Services.

## Struktura projektu
- **`:common`** – wspólny protokół JSON (`kotlinx.serialization`), modele stanu, komendy i stałe portów (UDP `8888`, TCP `8889`, NSD `_kidstablet._tcp.`).
- **`:master` ("Jeep Rear Control")** – panel na radio samochodowe (Android 8.1+, tryb poziomy, ciemny motyw, 2 symetryczne kolumny **OLIWIA** / **WIKTOR**, globalne przyciski **WYCISZ OBA** i **ZGAŚ OBA EKRANY**, auto-reconnect co 2 s, opcjonalne zapasowe stałe IP).
- **`:client` ("Kids Tablet Agent")** – usługa Foreground Service na tablety dzieci z autostartem (`BOOT_COMPLETED`), `PARTIAL_WAKE_LOCK`, rozgłaszaniem UDP/NSD oraz zdalnym sterowaniem głośnością, wyciszeniem, aplikacjami, ekranem (Device Admin + WakeLock) i Bluetooth (Głośnik vs Słuchawki + łączenie A2DP).

## Budowanie APK (GitHub Actions / lokalnie)
Po każdym pushu na gałąź `main` workflow `.github/workflows/build.yml` automatycznie buduje i udostępnia w zakładce **Actions → Artifacts**:
- `master-debug.apk` (do instalacji na radiu Jeepa)
- `client-debug.apk` (do instalacji na tabletach Oliwii i Wiktora)

Lokalnie w Android Studio lub z linii poleceń:
```bash
./gradlew :master:assembleDebug :client:assembleDebug
```

## Pierwsza konfiguracja na tabletach (`:client`)
1. Zainstaluj `client-debug.apk` na obu tabletach.
2. Wybierz profil: **OLIWIA** na pierwszym tablecie, **WIKTOR** na drugim.
3. Nadaj jednorazowo uprawnienia przyciskami w aplikacji:
   - **Device Admin** (wymagane do zdalnego wygaszania ekranu `lockNow()`),
   - **Bluetooth i Powiadomienia**,
   - **Wyłącz optymalizację baterii** (aby tablet nie usypiał usługi w tle).
4. Podłącz oba tablety oraz radio do sieci Wi-Fi routera **UniFi Mobile Router** (upewnij się, że w ustawieniach Wi-Fi routera wyłączona jest opcja *Client Isolation / Izolacja klientów*, aby działał ruch LAN i UDP Broadcast).
