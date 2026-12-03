# Gimodi Android – Brainstorming

Stand: 2026-12-03 · Basis: `gimodi-client` 1.13.2, `gimodi-server` 1.8.0

---

## 1. Ist-Analyse

### Server (`gimodi-server`, Node.js, ~10,8k Zeilen)

| Bereich | Umsetzung |
| --- | --- |
| Transport | **HTTPS + WSS** auf einem Port (Standard 6833), **selbstsigniertes Zertifikat** wird automatisch erzeugt |
| Protokoll | JSON über WebSocket: `{ type, id?, data }`; Requests mit `id` werden mit derselben `id` beantwortet, Fehler als `server:error { code, message }` |
| Umfang | ~100 Nachrichtentypen in `src/ws/handler.js` (`channel:*`, `chat:*`, `voice:*`, `screen:*`, `webcam:*`, `dm:*`, `conversation:*`, `friend:*`, `presence:*`, `role:*`, `admin:*`, `token:*`, `meet:*`) |
| Heartbeat | Server sendet alle 10 s `server:ping`, trennt nach 20 s ohne eingehende Nachricht |
| Limits | `maxPayload` 64 KB pro WS-Nachricht, max. Verbindungen pro IP (Standard 5) |
| Login | `server:connect { nickname, password?, clientVersion, publicKey?, mode: 'full'\|'observe' }` → `server:welcome` mit Kanälen, Clients, Rechten, `maxFileSize`, `supportedVersions` |
| Identität | Optionaler OpenPGP-Public-Key → Fingerprint → `user_id`; Rollen, Rechte und registrierte Nicknames hängen am Fingerprint |
| Media | **mediasoup** SFU; Codecs: **Opus** (48 kHz) und **VP8**; ein UDP-Port pro Worker (ab 40000) |
| Dateien | HTTP-Upload mit den Headern `X-Channel-Id`, `X-Client-Id` und `X-Filename`, Download über eine öffentliche URL |
| DMs | E2E-verschlüsselt im Client; der Server speichert nur Chiffretext und liefert ausstehende DMs beim Connect aus (`dm:ack`) |
| Extras | Gimodi Meet (Gast-Einladungslinks), Web-Client unter `/app`, Prometheus-Metriken |

### Desktop-Client (`gimodi-client`, Electron, ~44k Zeilen inkl. Rust)

- **Renderer** (Browser-JS, gebündelt mit esbuild): Views (Server, Chat, Voice, Sidebar) und Services (`serverConnection`, `connectionManager`, `voice`, `screen`, `dm`, `friends`, `chat`)
- **Main** (Node): SQLite (better-sqlite3) für Server-Liste, Settings, Freunde und lokale DM-Historie; **OpenPGP-Identitäten**; Updater; Tray; Wayland-Screencast (Rust/PipeWire)
- **Bridge** `window.gimodi.*`: allein `db.*` wird 81-mal aufgerufen. Dort steckt auch die Krypto (`encrypt`, `encryptSymmetric`, `encryptSessionKey`, `decryptSessionKey`).
- **Mehrere Server gleichzeitig** (`connectionManager`), automatischer Reconnect mit Backoff bis 30 s
- **Voice**: `mediasoup-client`, RNNoise als AudioWorklet, Mute/Deafen, moderierte Kanäle (Voice-Request/Grant)
- **Identität**: `ecc` / `curve25519Legacy` (EdDSA + ECDH cv25519), mehrere Identitäten pro Installation
- **DM-Krypto**: 1:1 per Public-Key-Verschlüsselung, Gruppen über einen symmetrischen Session-Key, der per PGP an alle Teilnehmer verteilt wird (`keyIndex` für Key-Rotation)
- Self-signed-Zertifikate werden global akzeptiert (`ignore-certificate-errors`)

---

## 2. Auffälligkeiten mit Folgen für Android (und den Server)

> Diese Punkte sollten **vor oder parallel zur** App geklärt werden, weil Mobile sie verschärft.

1. **Kein Besitznachweis für die Identität (Sicherheitslücke).**
   `handleConnect` übernimmt den mitgeschickten `publicKey` ohne Signatur oder Challenge. Public Keys sind über `user:get-public-key` abrufbar. Damit kann sich jeder als beliebige Identität ausgeben: deren Rollen und Admin-Rechte bekommen, den registrierten Nickname nutzen und ausstehende DMs per `dm:ack` als „zugestellt“ markieren, sodass sie dem echten Nutzer verloren gehen.
   → **Server-Fix:** Challenge-Response (Server schickt eine Nonce, der Client signiert sie mit dem privaten Schlüssel). Das ist ohnehin die Voraussetzung für Push und Multi-Device.

2. **Datei-Upload autorisiert sich nur über `X-Client-Id`.** Client-IDs stehen in `getClientList()` und gehen damit an alle Teilnehmer. Wer die ID eines anderen kennt, kann in dessen Namen hochladen.
   → **Fix:** kurzlebiges Upload-Token per WS-Request (`file:upload-token`).

3. **Selbstsignierte Zertifikate.** Android lässt das standardmäßig nicht zu, und „alles akzeptieren“ ist auf Mobile in fremden WLANs keine gute Idee.
   → **TOFU-Pinning:** beim ersten Verbinden den SHA-256-Fingerprint des Zertifikats anzeigen und speichern, danach pinnen (OkHttp `CertificatePinner` bzw. ein eigener `X509TrustManager`). Bei einer Änderung deutlich warnen. Optional: Fingerprint im Einladungslink mitgeben (`gimodi://host:port#sha256=…`).

4. **Keine Push-Benachrichtigungen.** Ausstehende DMs, Freundschaftsanfragen und Erwähnungen kommen erst beim nächsten Connect an. Auf Android wird eine WebSocket-Verbindung im Hintergrund vom System beendet (Doze).
   → Siehe Abschnitt 5.

5. **Versionsprüfung:** `supportedVersions` ist `1.8–1.8`, der Desktop-Client ist bei 1.13. Die Prüfung warnt nur und ist offenbar an die Server-Version gekoppelt. Für einen zweiten Client lohnt sich eine eigene **Protokollversion** (`protocolVersion: 1`) statt App-Versionen.

6. **Kein Protokoll-Schema.** Die ~100 Nachrichtentypen sind nur im Code definiert. Ein zweiter Client in einer anderen Sprache braucht eine Spezifikation.
   → `gimodi-protocol` als Doku oder JSON-Schema aus Server-Handlern und Client-Services ableiten (lohnt sich auch für Tests).

---

## 3. Technologie-Optionen

### A) Nativ: Kotlin + Jetpack Compose + libmediasoupclient ⭐ Empfehlung

| | |
| --- | --- |
| Media | `libmediasoupclient` (C++) über JNI. Es gibt fertige Wrapper (z. B. `crow-misia/libmediasoup-android`), die einen WebRTC-Build mitbringen. |
| Krypto | **PGPainless** (auf Bouncy Castle): unterstützt EdDSA/cv25519 Legacy, OpenPGP-kompatibel zu openpgp.js |
| Netz | OkHttp WebSocket + Kotlin Coroutines/Flows, eigener TrustManager für TOFU |
| Speicher | Room (SQLite), privater Schlüssel mit Android-Keystore-gewrapptem AES-Key verschlüsselt |
| Voice | `ForegroundService` (Typ `microphone`/`mediaPlayback`), optional Telecom `ConnectionService` für Bluetooth/Headset-Tasten und Anruf-Unterbrechungen |

**Vorteile:** beste Akkulaufzeit, sauberes Background-Voice, Audio-Routing (Hörmuschel, Lautsprecher, BT), System-Integration (Benachrichtigungen, Direct Share, Quick-Settings-Kachel für Mute).
**Nachteile:** komplette Neuimplementierung der Logik (Protokoll, DM-Krypto, Kanalbaum). JNI/WebRTC-Build ist das größte Einzelrisiko.

### B) React Native + `react-native-webrtc` + `mediasoup-client`

- `mediasoup-client` unterstützt React Native offiziell (Handler `ReactNative106`).
- JS-Services aus dem Desktop-Client (`serverConnection`, Teile von `dm`, `friends`, `connectionManager`) wären **teilweise übernehmbar**, sind aber an `window.gimodi` und DOM-Events gekoppelt. Sie müssten erst in ein gemeinsames Paket `@gimodi/core` extrahiert werden.
- openpgp.js läuft, ist auf Mobile aber langsam (Key-Generierung und viele Entschlüsselungen). Alternativ ein nativer Krypto-Bridge.
- Background-Voice und Foreground-Service gehen nur über native Module, also doch wieder Kotlin.

**Interessant, wenn** später auch iOS kommen soll und ein geteilter Core gewünscht ist.

### C) Capacitor/WebView um den bestehenden Renderer

- Schnellster Prototyp: Renderer-Bundle laden, `window.gimodi` durch ein Capacitor-Plugin ersetzen (SQLite, Krypto, Notifications).
- **Probleme:** Desktop-UI ist nicht mobil (Kanalbaum, Seitenpanels, Kontextmenüs, Hover-Logik). WSS mit selbstsigniertem Zertifikat lässt sich in der WebView kaum sauber lösen. WebRTC im Hintergrund ist unzuverlässig, weil die WebView pausiert wird.
- Taugt höchstens als **Wegwerf-Prototyp** oder als „Gimodi Meet“-Gastzugang (der ohnehin Web ist).

### D) Flutter + `flutter_webrtc` + mediasoup-Dart-Port

- Die mediasoup-Dart-Ports sind wenig gepflegt. Keine Code-Wiederverwendung. Kein Vorteil gegenüber A, außer bei iOS.

### Bewertung

| Kriterium | A Nativ | B RN | C WebView | D Flutter |
| --- | :-: | :-: | :-: | :-: |
| Voice-Qualität/Background | ●●● | ●●○ | ●○○ | ●●○ |
| Akku | ●●● | ●●○ | ●○○ | ●●○ |
| Wiederverwendung | ○○○ | ●●○ | ●●● | ○○○ |
| iOS später | ○○○ | ●●● | ●●○ | ●●● |
| Aufwand bis MVP | hoch | mittel | niedrig | hoch |
| Wartungsrisiko | niedrig | mittel (RN-Upgrades) | hoch | mittel |

---

## 4. Architektur-Skizze (Variante A)

```
app/                    Compose UI, Navigation, Theme
core/protocol/          WS-Client, Request/Response-Korrelation, Message-Typen (sealed classes), Heartbeat, Reconnect
core/tls/               TOFU-TrustManager, Zertifikat-Store
core/identity/          PGPainless: Key-Gen, Import/Export (Desktop-kompatibel!), Signatur für Challenge
core/crypto/            DM: 1:1-PGP, Gruppen-Session-Keys, keyIndex-Rotation
core/data/              Room: Server, Identitäten, DMs, Freunde, Settings, Cache (Nicknames, Icons)
feature/server/         Kanalbaum, Nutzerliste, Kanal betreten, Passwort-Kanäle
feature/chat/           Kanal-Chat, Server-Chat, Markdown, Reaktionen, Antworten, Pins, Datei-Upload
feature/voice/          mediasoup-Session, ForegroundService, Audio-Routing, Mute/Deafen, Push-to-Talk
feature/dm/             Konversationen, Freunde, Presence
feature/admin/          (später) Rollen, Bans, Tokens …
```

Zentraler `ConnectionManager` als Singleton im Prozess (nicht an eine Activity gebunden), der mehrere Server-Verbindungen hält. Die UI beobachtet `StateFlow`s.

---

## 5. Hintergrund & Benachrichtigungen

| Situation | Lösung |
| --- | --- |
| In einem Voice-Kanal | ForegroundService mit Dauerbenachrichtigung (Mute/Deafen/Trennen als Actions). WS-Verbindung bleibt aktiv. |
| App im Hintergrund, kein Voice | Optional „Verbunden bleiben“ als ForegroundService (kostet Akku). Standard: nach X Minuten trennen. |
| App geschlossen | **Push nötig**, Server-Erweiterung siehe unten |

**Push-Optionen (Server ist dezentral und hat keine zentrale Instanz):**

- **UnifiedPush** ⭐: passt zur Dezentralität. Der Nutzer wählt einen Distributor (ntfy, NextPush …), die App meldet den Endpoint beim Server an (`push:register`), der Server POSTet bei DM, Mention oder Friend-Request eine **inhaltsleere** Benachrichtigung („neue Nachricht auf *Servername*“). Die App verbindet sich dann kurz und holt die Inhalte. Funktioniert ohne Google.
- **FCM:** bräuchte ein zentrales Firebase-Projekt, und jeder selbst gehostete Server bräuchte dessen Credentials. Das widerspricht dem Konzept. Höchstens als Fallback über einen optionalen Gateway-Dienst.
- **Periodischer WorkManager-Poll** (≥15 min): einfacher Fallback ohne Server-Änderung, aber träge.

Push setzt den Identitätsnachweis aus Abschnitt 2.1 voraus. Sonst könnte jeder fremde Push-Endpoints registrieren.

---

## 6. Mobile-spezifische Ideen

- **Push-to-Talk** per Lautstärketaste oder BT-Headset-Taste, außerdem eine Quick-Settings-Kachel „Gimodi stumm“
- **Proximity-Sensor:** Bildschirm aus, Ausgabe auf Hörmuschel, wenn das Handy am Ohr ist
- **Netzwechsel (WLAN ↔ Mobil):** mediasoup ICE-Restart (`transport.restartIce`) statt kompletter Neuverbindung. Der Server bräuchte `voice:restart-ice`, das gibt es noch nicht.
- **Datensparmodus:** Webcams/Screenshares nur auf Antippen konsumieren (`consumer` pausiert lassen), Opus-Bitrate reduzieren
- **Rauschunterdrückung:** zuerst WebRTC-eigenes NS/AEC/AGC (auf Mobile wegen Echo wichtiger als RNNoise), RNNoise optional nativ
- **Screen-Share ansehen:** Zoom per Pinch (Desktop hat gerade Mausrad-Zoom bekommen), Querformat-Vollbild
- **Screen-Share senden** über MediaProjection: später, niedrige Priorität
- **Einladungslinks:** `gimodi://`-Deep-Links und App-Links für Meet-Invites, QR-Code zum Hinzufügen eines Servers inklusive Zertifikat-Fingerprint
- **Identität übertragen:** Desktop zeigt einen QR-Code oder exportiert eine passwortgeschützte Datei, Android importiert sie. Wichtig, damit Rollen und DMs mitkommen. Alternativ Multi-Device (mehrere Keys pro Nutzer) als Server-Feature, das ist aber deutlich größer.
- **DM-Historie:** liegt beim Desktop lokal. Auf einem zweiten Gerät fehlt sie. `dm:history` liefert nur, was der Server noch hat. Klären, ob das reicht.
- **Share-Intent:** Bilder und Dateien aus anderen Apps in einen Kanal oder eine DM teilen
- **Material You / Dynamic Color**, Dark Mode, große Schrift / TalkBack

---

## 7. MVP-Vorschlag (Phasen)

**Phase 0 – Vorarbeiten (Server/Protokoll)**
- Protokoll-Dokumentation der Kern-Nachrichten (connect, channel, chat, voice)
- Challenge-Response für Identitäten, Upload-Token
- `protocolVersion` im Welcome

**Phase 1 – Text-MVP**
- Server hinzufügen (Adresse, Nickname, Passwort, TOFU-Zertifikat), mehrere Server
- Identität erzeugen und vom Desktop importieren
- Kanalbaum und Nutzerliste anzeigen, Kanäle betreten (inkl. Passwort)
- Kanal-Chat: lesen, senden, Markdown-Rendering, Bilder/Links, Reaktionen, Antworten, History nachladen

**Phase 2 – Voice**
- mediasoup-Integration, Opus senden und empfangen, Mute/Deafen, Sprechanzeige
- ForegroundService, Audio-Routing, BT-Headset
- Moderierte Kanäle (Voice-Request)

**Phase 3 – DMs & Freunde**
- E2E-DMs 1:1 und Gruppen (mit Kompatibilitätstests gegen den Desktop-Client), Friend-Requests, Presence

**Phase 4 – Video & Push**
- Webcams und Screenshares ansehen, eigene Webcam senden
- UnifiedPush (Server-Erweiterung)

**Phase 5 – Admin & Feinschliff**
- Admin-Funktionen (Kick, Ban, Move, Rollen), Server-Einstellungen, Datei-Browser

---

## 8. Risiken

| Risiko | Gegenmaßnahme |
| --- | --- |
| libmediasoupclient/WebRTC-Build für Android (NDK, ABIs, Größe) | Früher **Spike**: nur „Kanal betreten + Opus hören/sprechen“ gegen einen lokalen Testserver |
| PGP-Inkompatibilität PGPainless ↔ openpgp.js (curve25519Legacy, AEAD, Session-Key-Format) | Golden-Test-Vektoren aus dem Desktop-Client erzeugen und in Android-Unit-Tests prüfen (beide Richtungen) |
| Protokoll ändert sich im Server ohne Android-Update | Protokollversion, Contract-Tests, Android in die Server-CI aufnehmen |
| Akku durch Dauer-WebSocket | Standardmäßig trennen, Push statt Dauerverbindung |
| Play-Store-Richtlinien (ForegroundService-Typen, Mikrofon-Berechtigung) | Typen `microphone`/`mediaPlayback` sauber deklarieren. F-Droid als zweiter Kanal (passt zu UnifiedPush). |

---

## 9. Offene Fragen

1. **Stack:** nativ Kotlin (A) oder React Native mit geteiltem JS-Core (B)? Ist iOS mittelfristig ein Thema?
2. **Server-Änderungen:** Dürfen Challenge-Response, Upload-Token, Push und ICE-Restart in `gimodi-server` einfließen, oder muss die App mit Servern 1.8 kompatibel bleiben?
3. **Distribution:** Play Store, F-Droid, nur APK über GitHub Releases (wie der Desktop-Updater)?
4. **Minimale Android-Version:** Vorschlag minSdk 26 (Android 8), targetSdk aktuell
5. **Identitäten:** eine pro Gerät oder (wie Desktop) mehrere mit Umschalter? Import/Export-Format?
6. **MVP-Schnitt:** reicht Text + Voice für eine erste Testversion, oder sind DMs Pflicht?
7. **Design:** an den Desktop angelehnt (Farben, Logo) oder eigenständig Material 3?
8. **Lizenz:** dieselbe wie Client/Server übernehmen?

---

## 10. Toolchain (lokal noch nicht vorhanden)

Auf dem Entwicklungsrechner fehlen JDK, Android SDK und Gradle. Benötigt werden:
- JDK 21, Android Studio bzw. die cmdline-tools (`sdkmanager`), Gradle Wrapper im Projekt
- NDK nur, falls WebRTC/libmediasoupclient selbst gebaut wird (bei fertigen AARs nicht nötig)
