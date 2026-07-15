# Architecture

## Overview

A personal-use, maximum-capability Mac ↔ Android sync tool. Native on both sides
to reach the deepest platform APIs (clipboard, notifications, telephony, files,
share sheets, keychain/keystore).

## System Diagram

```
┌─────────────── Mac (Swift/SwiftUI, menu bar app) ──────────────────────┐
│                                                                         │
│  MacSyncApp (@main, LSUIElement=true, accessory activation)             │
│   ├── AppDelegate                                                       │
│   │    └── DeviceIdentity.ensure() + DeviceManager.bootstrap()          │
│   ├── MenuBarCoordinator (NSStatusItem + NSPopover)                     │
│   │    └── MenuView (SwiftUI popover: IP card, PIN, actions, transfers)  │
│   └── SettingsView (port, auto-accept, download folder, buffer toggle)  │
│                                                                         │
│  DeviceManager (@MainActor ObservableObject singleton)                   │
│   ├── WireListener — NWListener on :47191, Bonjour _masync._tcp         │
│   ├── Discovery — NWBrowser for _masync._tcp                            │
│   ├── channels: [deviceId → SecureChannel]                              │
│   ├── pairedPeers: [Peer] (persisted to UserDefaults)                  │
│   ├── peerStateStore: [deviceId → PIN/nonce/seq]                        │
│   ├── startPairing() — pre-generates PIN before Android connects         │
│   └── handle(env) → routes to domain handlers                           │
│                                                                         │
│  Domain Handlers                                                        │
│   ├── ClipboardSync — polls NSPasteboard.changeCount @500ms             │
│   ├── FileTransfer — chunked 512KiB, SHA-256, UTType MIME detection      │
│   ├── UrlHandoff — NSWorkspace.shared.open(url)                         │
│   ├── BufferStore — in-memory ring (cap 200, content-hash dedup)        │
│   ├── NotificationMirror — UNUserNotificationCenter + reply actions     │
│   └── SmsCallsClient — stub for SMS/call control                        │
│                                                                         │
│  SecureChannel (CryptoKit)                                              │
│   ├── Ephemeral X25519 ECDH → HKDF-SHA256 → AES-256-GCM session key    │
│   ├── Ed25519-signed HandshakeHello (deviceId + ecdhPub + signature)   │
│   ├── Per-frame: random 12B nonce + AES-GCM seal/open                  │
│   └── Salt = sorted([macDeviceId, androidDeviceId]).joined()           │
│                                                                         │
│  WireConnection (Network.framework)                                      │
│   ├── NWConnection with 4-byte BE length + body framing                  │
│   ├── loopReceive → parse → onFrame callback                            │
│   └── Manual byte reading (avoids Data.subdata trap)                    │
│                                                                         │
│  Supporting                                                             │
│   ├── DeviceIdentity — CryptoKit Ed25519, file-based storage            │
│   ├── KeychainStore — ~/Library/Application Support/MacSync/identity.bin │
│   ├── AppSettings — UserDefaults (port, autoAccept, downloadFolder)     │
│   ├── LocalIP — getifaddrs → en0 IPv4                                   │
│   └── Log — os.Logger (subsystem com.masync.MacSync)                    │
└────────────────────────────────────────────────────────────────────────────┘
                              │ TCP :47191
┌──────────────────────────────┴──────────────────────────────────────────┐
│                   Android (Kotlin/Jetpack Compose)                       │
│                                                                         │
│  MasyncApp (Application)                                                 │
│   ├── DeviceIdentity — JCA Ed25519, EncryptedSharedPreferences           │
│   ├── instance — global Application context                              │
│   └── session: MutableStateFlow<Session?>                               │
│                                                                         │
│  ConnectionService (foreground service, START_STICKY)                   │
│   ├── Auto-reconnect to PairingStore.pairedMacHost (skips mDNS)         │
│   ├── Fallback to NsdManager discovery (_masync._tcp)                    │
│   ├── MulticastLock (mDNS packets) + WakeLock (survive screen-off)     │
│   ├── SecureChannel.handshake() → Session(channel, socket)              │
│   ├── inboundLoop: readOne() → DeviceRouter.handle(env)                 │
│   └── Phase enum: DISCONNECTED → SEARCHING → CONNECTING → PAIRED       │
│                                                                         │
│  DeviceRouter (object, central message router)                          │
│   ├── Seq-based replay protection (seenSeqs HashMap)                     │
│   ├── send() on Dispatchers.IO (avoids NetworkOnMainThreadException)   │
│   ├── submitPin() — signs macId+nonce+pin, sends PairingConfirm        │
│   └── handle(env) → routes to domain handlers                            │
│                                                                         │
│  Domain Handlers                                                        │
│   ├── ClipboardSync — ClipboardManager.OnPrimaryClipChangedListener    │
│   ├── FileTransfer — ContentResolver, MediaStore.Downloads, MIME sniff  │
│   ├── UrlHandoff — Intent.ACTION_VIEW                                  │
│   ├── BufferStore — in-memory ring (cap 200, dedup)                    │
│   ├── NotificationFwdService — NotificationListenerService             │
│   │    ├── Mirrors notifications to Mac                                 │
│   │    └── Handles reply/dismiss via RemoteInput                        │
│   └── handleUnpair — clears PairingStore                                │
│                                                                         │
│  SecureChannel (JCA)                                                     │
│   ├── X25519 key agreement + custom HKDF-SHA256 (RFC 5869)             │
│   ├── Ed25519-signed handshake (raw 32B ↔ X.509 DER via RawKeyEncoding) │
│   ├── AES-256-GCM per-frame encryption                                  │
│   └── Salt = sorted([androidDeviceId, macDeviceId]).joined()           │
│                                                                         │
│  PairingStore (SharedPreferences)                                        │
│   ├── pairedMacHost, pairedMacPort, pairedMacDeviceId, isPaired        │
│   └── clear() — used by handleUnpair                                    │
│                                                                         │
│  MainActivity (Jetpack Compose)                                          │
│   ├── State-driven UI: status card → PIN entry / action grid / manual   │
│   ├── Share intent handling (ACTION_SEND / SEND_MULTIPLE)               │
│   └── File picker (OpenDocument contract)                               │
└─────────────────────────────────────────────────────────────────────────┘
```

## Pairing Lifecycle

### First-time pairing (with PIN)
1. Mac starts listening on :47191, advertising `_masync._tcp` via Bonjour
2. Mac user clicks "Generate PIN" → pre-generates 6-digit PIN + nonce
3. Android connects (auto-discovered or manual IP)
4. Both sides exchange `HandshakeHello` (Ed25519-signed, ECDH key agreement)
5. Mac sends `PairingChallenge` with nonce + Mac's identity
6. Android UI shows PIN entry → user types the Mac's PIN
7. Android signs `(macDeviceId + nonce + pin)` with Ed25519 → sends `PairingConfirm`
8. Mac verifies signature → adds to `pairedPeers` → sends `PairingDone`
9. Android stores pairing in `PairingStore` (host, deviceId, isPaired=true)

### Subsequent launches (auto-pair, no PIN)
1. Android reads `PairingStore.pairedMacHost` → auto-connects
2. Secure handshake completes → Mac finds peer in `pairedPeers` → trusts immediately
3. No PIN needed — straight to "Connected" state

### Unpair
- Mac: sends `Unpair` envelope → removes from `pairedPeers` → stops channel
- Android: receives `Unpair` → clears `PairingStore` → resets UI

## Threading Model

**Mac**
- `@MainActor DeviceManager` — all envelope routing on main thread
- `WireConnection` — `DispatchQueue(label: "masync.conn")` for NWConnection callbacks
- `ClipboardSync` — `DispatchSourceTimer` @500ms on global utility queue
- `FileTransfer` — `Task.detached` for file I/O, `Task { @MainActor }` for state updates

**Android**
- `ConnectionService` — `CoroutineScope(Dispatchers.IO)` for socket + handshake
- `DeviceRouter` — `CoroutineScope(Dispatchers.IO)` for send operations
- `ClipboardSync` — `CoroutineScope(Dispatchers.IO)` for broadcast
- `FileTransfer` — `CoroutineScope(Dispatchers.IO)` for ContentResolver streams

## Native API Coverage

| Capability | macOS API | Android API |
|---|---|---|
| Clipboard watch | `NSPasteboard.changeCount` (poll 500ms) | `ClipboardManager.OnPrimaryClipChangedListener` |
| Clipboard text | `pb.string(forType: .string)` | `ClipData.Item.text` |
| Clipboard image | `pb.data(forType: .png/.tiff)` | `ClipData.Item.uri` + `ContentResolver` |
| Clipboard file ref | `pb.string(forType: .fileURL)` | `ClipData.Item.uri` |
| Network discovery | `NWBrowser` (Bonjour) | `NsdManager` |
| TCP listener | `NWListener` | `ServerSocket` / `Socket` |
| TCP client | `NWConnection` | `Socket` |
| Cert/key storage | File (Application Support, 0600) | `EncryptedSharedPreferences` |
| Ed25519 sign/verify | `CryptoKit.Curve25519.Signing` | `java.security.KeyFactory("Ed25519")` |
| X25519 ECDH | `CryptoKit.Curve25519.KeyAgreement` | `java.security.KeyAgreement("X25519")` |
| AES-GCM | `CryptoKit.AES.GCM` | `javax.crypto.Cipher("AES/GCM/NoPadding")` |
| Notifications (recv) | `UNUserNotificationCenter` | `NotificationManager.notify` |
| Notifications (mirror source) | n/a | `NotificationListenerService` |
| URL open | `NSWorkspace.shared.open` | `Intent.ACTION_VIEW` |
| File type detection | `UTType(filenameExtension:).preferredMIMEType` | `ContentResolver.getType(uri)` + ext fallback |
| Foreground persistence | Menu bar app (always-on) | Foreground service + WakeLock |
| Local network permission | `NSLocalNetworkUsageDescription` (Info.plist) | `CHANGE_WIFI_MULTICAST_STATE` + MulticastLock |