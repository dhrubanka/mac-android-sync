# AGENTS.md — Reference Guide for AI Agents

> This document is the single source of truth for any AI agent (or human) working on
> the mac-android-sync project. Read this before making any changes.

## Quick Start (Build & Run)

### Mac
```sh
brew install xcodegen                           # one-time
cd mac && xcodegen generate                      # regenerates MacSync.xcodeproj
open MacSync.xcodeproj                           # ⌘R to run
# Or build from CLI:
xcodebuild -project MacSync.xcodeproj -scheme MacSync -configuration Debug \
  -destination 'platform=macOS' build
# Or run directly (no debugger, killable):
open ~/Library/Developer/Xcode/DerivedData/MacSync-*/Build/Products/Debug/MacSync.app
```

### Android
```sh
cd android/AndroidSync
./gradlew :app:assembleDebug                     # build APK
adb install -r app/build/outputs/apk/debug/app-debug.apk
# Or open in Android Studio: open android/AndroidSync
```

### Swift typecheck (fast, no XcodeGen needed)
```sh
SDK=$(xcrun --show-sdk-path)
cd mac/MacSync/Sources
swiftc -typecheck -sdk "$SDK" -target arm64-apple-macos13 $(find . -name '*.swift')
```

### View logs during pairing
```sh
# Android
adb logcat -s "masync:V"

# Mac
/usr/bin/log show --predicate 'subsystem == "com.masync.MacSync"' --last 60s
```

### Clean stale state (if pairing is broken)
```sh
# Mac: clear paired peers + identity
defaults delete com.masync.MacSync pairedPeers 2>/dev/null
rm -rf ~/Library/Application\ Support/MacSync/

# Android: clear pairing store
adb shell run-as com.masync.app rm -f /data/data/com.masync.app/shared_prefs/masync_pairing.xml
adb shell am force-stop com.masync.app
```

---

## Project Overview

A personal-use Mac ↔ Android sync tool over Wi-Fi/LAN. Native on both sides
(Swift/SwiftUI on macOS, Kotlin/Jetpack Compose on Android). Priorities: clipboard
sync and file transfer. Also: URL handoff, buffer history, notification mirroring,
SMS reply, call decline.

**Current state:** Phase 2 MVP — discovery, PIN pairing, secure channel, clipboard
sync, and chunked file transfer are implemented and working end-to-end. URL handoff,
buffer history, notification mirroring, and SMS/calls are scaffolded.

---

## Architecture Diagram

```
┌─────────────────────── Mac (Swift, menu bar app) ───────────────────────┐
│                                                                         │
│  MacSyncApp (@main, LSUIElement)                                        │
│   ├── AppDelegate → DeviceManager.shared.bootstrap()                     │
│   ├── MenuBarCoordinator (NSStatusItem + NSPopover)                      │
│   │    └── MenuView (SwiftUI: IP card, PIN, actions, transfers)          │
│   └── SettingsView (port, auto-accept, download folder)                  │
│                                                                         │
│  DeviceManager (@MainActor singleton)                                   │
│   ├── WireListener (NWListener, port 47191, Bonjour _masync._tcp)       │
│   ├── Discovery (NWBrowser for _masync._tcp)                            │
│   ├── channels: [deviceId → SecureChannel]                              │
│   ├── pairedPeers: [Peer] (persisted to UserDefaults)                   │
│   ├── peerStateStore: [deviceId → PIN/nonce/seq]                        │
│   └── handle(env) → routes to:                                          │
│        ├── ClipboardSync (NSPasteboard.changeCount poll @500ms)         │
│        ├── FileTransfer (chunked 512KiB, SHA-256, UTType MIME)           │
│        ├── UrlHandoff (NSWorkspace.open)                                │
│        ├── BufferStore (in-memory ring, cap 200)                        │
│        ├── NotificationMirror (UNUserNotificationCenter)                 │
│        └── SmsCallsClient (stub)                                        │
│                                                                         │
│  SecureChannel (CryptoKit)                                              │
│   ├── Ephemeral X25519 ECDH → HKDF-SHA256 → AES-256-GCM session key     │
│   ├── Ed25519-signed HandshakeHello (deviceId + ecdhPub + signature)   │
│   ├── Per-frame: random 12B nonce + AES-GCM seal/open                   │
│   └── Salt = sorted([macDeviceId, androidDeviceId]).utf8               │
│                                                                         │
│  WireConnection (Network.framework NWConnection)                         │
│   └── 4-byte BE length + body framing (handshake JSON or GCM ciphertext) │
│                                                                         │
│  DeviceIdentity (CryptoKit Ed25519, persisted in file store)            │
│  KeychainStore (~/Library/Application Support/MacSync/identity.bin)      │
│  AppSettings (UserDefaults: port, autoAccept, downloadFolder)            │
│  LocalIP (getifaddrs → en0 IPv4)                                        │
└────────────────────────────────────┬────────────────────────────────────┘
                                     │ TCP :47191 (plaintext → encrypted)
┌────────────────────────────────────┴────────────────────────────────────┐
│                      Android (Kotlin, foreground service)              │
│                                                                         │
│  MasyncApp (Application)                                                 │
│   ├── DeviceIdentity (JCA Ed25519, EncryptedSharedPreferences)           │
│   └── session: MutableStateFlow<Session?>                               │
│                                                                         │
│  ConnectionService (foreground service, START_STICKY)                   │
│   ├── Auto-reconnect to PairingStore.pairedMacHost                       │
│   ├── Fallback to NsdManager discovery (_masync._tcp)                    │
│   ├── MulticastLock + WakeLock (PARTIAL_WAKE_LOCK)                      │
│   ├── SecureChannel.handshake() → Session(ch, sock)                     │
│   ├── inboundLoop: ch.readOne() → DeviceRouter.handle(env)              │
│   └── Phase: DISCONNECTED → SEARCHING → CONNECTING → CONNECTED → PAIRED │
│                                                                         │
│  DeviceRouter (object, central message router)                          │
│   ├── Seq-based replay protection (seenSeqs HashMap)                     │
│   ├── send() on Dispatchers.IO (avoids NetworkOnMainThreadException)    │
│   └── handle(env) → routes to:                                          │
│        ├── ClipboardSync (ClipboardManager.OnPrimaryClipChangedListener)│
│        ├── FileTransfer (ContentResolver, MediaStore.Downloads)         │
│        ├── UrlHandoff (Intent.ACTION_VIEW)                              │
│        ├── BufferStore (in-memory ring, cap 200)                        │
│        ├── NotificationFwdService (NotificationListenerService)         │
│        └── handleUnpair (clears PairingStore)                           │
│                                                                         │
│  SecureChannel (JCA: X25519 + AES-GCM, custom HKDF-SHA256)               │
│   ├── RawKeyEncoding (raw 32B ↔ X.509 DER conversion for JCA compat)   │
│   └── Salt = sorted([androidDeviceId, macDeviceId]).utf8               │
│                                                                         │
│  PairingStore (SharedPreferences: host, port, deviceId, isPaired)       │
│  MainActivity (Jetpack Compose, state-driven UI)                         │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## Pairing Flow (Sequence Diagram)

```
  Android                                          Mac
  ───────                                          ───
                                                         (listener on :47191,
                                                          Bonjour _masync._tcp)
    │                                               │
    │  1. TCP connect (manual IP or mDNS)            │
    │ ────────────────────────────────────────────→ │
    │                                               │
    │  2. HandshakeHello (deviceId, ed25519Pub,      │
    │     ecdhPub, Ed25519 sig)                     │
    │ ────────────────────────────────────────────→ │
    │                                               │
    │  3. HandshakeHello (Mac's identity)            │
    │ ←──────────────────────────────────────────── │
    │                                               │
    │  Both: verify Ed25519 sig, X25519 ECDH,       │
    │  HKDF(salt=sorted(deviceIds)) → AES-GCM key   │
    │                                               │
    │  4. PairingChallenge (macDeviceId, pubKey,    │
    │     nonce)            [encrypted]              │
    │ ←──────────────────────────────────────────── │
    │                                               │
    │  Mac: generates 6-digit PIN, shows in UI       │
    │  Android: stores nonce + macDeviceId            │
    │                                               │
    │  User types PIN on Android                     │
    │                                               │
    │  5. PairingConfirm (Ed25519 sig of            │
    │     macId + nonce + pin)  [encrypted]          │
    │ ────────────────────────────────────────────→ │
    │                                               │
    │  Mac: verify sig against Android's ed25519    │
    │  pub key, if OK → add to pairedPeers,         │
    │  persist to UserDefaults                      │
    │                                               │
    │  6. PairingDone (ok=true)     [encrypted]     │
    │ ←──────────────────────────────────────────── │
    │                                               │
    │  Android: PairingStore.isPaired = true         │
    │  store macDeviceId, macHost                    │
    │                                               │
    │  ✓ PAIRED — subsequent launches auto-connect  │
    │    and skip PIN                               │
```

---

## Key Design Decisions (Critical Knowledge)

### 1. Secure Channel (not TLS)
We use CryptoKit/JCA instead of TLS because ad-hoc signed apps can't easily generate
X.509 certificates. The secure channel provides equivalent guarantees:
- Ephemeral X25519 ECDH for key agreement (new per session)
- Ed25519-signed handshake hello for identity binding
- AES-256-GCM for confidentiality + integrity
- Per-frame random 12-byte nonce

### 2. HKDF Salt MUST Be Sorted
The salt is `sorted([macDeviceId, androidDeviceId]).joined()` — both sides must use
the SAME salt. If one side concatenates `mac+android` and the other `android+mac`,
the derived AES-GCM keys differ and every packet fails with `AEADBadTagException` /
`aes-gcm open failed`. ALWAYS sort lexicographically.

### 3. Key Encoding: Raw vs X.509
- **Mac (CryptoKit)**: `.rawRepresentation` → raw 32 bytes
- **Android (JCA)**: `.encoded` → X.509 DER (44 bytes = 12-byte prefix + 32 raw)

`RawKeyEncoding.kt` bridges this: extracts last 32 bytes from X.509, reconstructs
X.509 by prepending the correct prefix. **If you change key types, update both the
prefixes and the extraction logic.**

Ed25519 X.509 prefix: `30 2a 30 05 06 03 2b 65 70 03 21 00` (OID 1.3.101.112)
X25519 X.509 prefix: `30 2a 30 05 06 03 2b 65 6e 03 21 00` (OID 1.3.101.110)

### 4. JSON `encodeDefaults = true` (Android)
`kotlinx.serialization` with `encodeDefaults = false` OMITS fields that equal their
default values (e.g., `v: 1`). The Mac's `Codable` decoder expects all fields present.
**Always use `encodeDefaults = true`** in `Envelope.json`.

### 5. NetworkOnMainThreadException
Android forbids network I/O on the main thread. `DeviceRouter.send()` must run on
`Dispatchers.IO`. The UI button onClick handlers call `DeviceRouter.submitPin()` which
calls `send()` — if `send()` isn't on an IO coroutine, it crashes silently.

### 6. Clipboard Sync Guard
Both sides must check `isPaired` before broadcasting clipboard. Without this guard,
the Android sends clipboard contents (including large images) immediately on connect,
flooding the Mac before pairing completes. See `ClipboardSync.broadcastNow()` on both
sides.

### 7. Data.subdata(in:) Crash
Swift's `Data` with mixed offsets can trigger a runtime trap in `subdata(in:)` when
the buffer's `startIndex` isn't 0 (happens after `removeFirst`). The Mac's
`WireConnection.parse()` now reads bytes manually via `receiveBuffer[startIndex + n]`
instead of `subdata(in: 0..<4)`.

### 8. XcodeGen
The `.xcodeproj` is generated from `mac/project.yml`. **Never edit the .xcodeproj
directly** — run `xcodegen generate` after adding/removing/moving source files.

### 9. File Storage Instead of Keychain
The Mac app is ad-hoc signed (no stable code identity). Keychain prompts for the
login password on every rebuild. Identity is stored in
`~/Library/Application Support/MacSync/identity.bin` (0600 perms). FileVault still
encrypts at rest.

### 10. mDNS Unreliable on Some Android ROMs
OnePlus/Oppo devices may not discover Bonjour services even with a MulticastLock.
The manual connect fallback (type Mac IP in the Android UI) is essential. The mDNS
discovery sometimes works after the phone has been awake for a while.

---

## File Map (Cross-Platform Reference)

| Concern | Mac File | Android File |
|---------|----------|-------------|
| App entry | `App/MacSyncApp.swift` | `MasyncApp.kt` |
| Central router | `Domain/DeviceManager.swift` | `service/DeviceRouter.kt` |
| Connection lifecycle | `Transport/WireListener.swift` | `service/ConnectionService.kt` |
| Wire envelope | `Codec/Envelope.swift` | `codec/Envelope.kt` |
| Length framing | `Codec/Frame.swift` | `codec/Frame.kt` |
| Secure channel | `Security/SecureChannel.swift` | `security/SecureChannel.kt` |
| Connection wrapper | `Transport/WireConnection.swift` | (inline in ConnectionService) |
| Identity | `Security/DeviceIdentity.swift` | `identity/DeviceIdentity.kt` |
| Key encoding bridge | (CryptoKit is native raw) | `identity/RawKeyEncoding.kt` |
| Key storage | `Supporting/KeychainStore.swift` (file) | `identity/DeviceIdentity.kt` (EncryptedSharedPreferences) |
| Pairing persistence | `Domain/DeviceManager.swift` (UserDefaults) | `service/PairingStore.kt` (SharedPreferences) |
| Discovery | `Discovery/Discovery.swift` (NWBrowser) | `discovery/NsdDiscover.kt` (NsdManager) |
| Clipboard | `Domain/Clipboard/ClipboardSync.swift` | `clipboard/ClipboardSync.kt` |
| File transfer | `Domain/Files/FileTransfer.swift` | `files/FileTransfer.kt` |
| URL handoff | `Domain/UrlHandoff/UrlHandoff.swift` | `url/UrlHandoff.kt` |
| Buffer history | `Domain/Buffer/BufferStore.swift` | `buffer/BufferStore.kt` |
| Notifications | `Domain/Notifications/NotificationMirror.swift` | `notifications/NotificationFwdService.kt` |
| SMS/calls | `Domain/SmsCalls/SmsCallsClient.swift` | (via NotificationFwdService) |
| UI | `MenuBar/MenuView.swift` | `ui/MainActivity.kt` |
| Settings | `Supporting/Settings.swift` | (inline in PairingStore/ConnectionService) |
| Local IP | `Supporting/LocalIP.swift` | (not needed — user types or mDNS) |
| Logger | `Supporting/Logger.swift` | (android.util.Log inline) |
| Transfer record | `Domain/TransferRecord.swift` | `service/DeviceRouter.kt` (Transfer class) |

---

## Protocol Reference

### Wire Format
- TCP port **47191**
- Bonjour service **`_masync._tcp`**
- Frame: `[4-byte BE length][body]`
- Pre-handshake body: plaintext JSON `HandshakeHello`
- Post-handshake body: AES-GCM `combined = nonce(12) + ciphertext + tag(16)`

### Envelope
```json
{"v":1,"type":"PairingConfirm","deviceId":"...","seq":1,"payload":{...}}
```
- `v`: protocol version (always 1)
- `type`: message type string (see PROTOCOL.md)
- `deviceId`: sender's UUIDv7-hex
- `seq`: per-sender monotonic; receiver drops `seq <= lastSeen`
- `payload`: flat struct with nullable fields for all message types

### Message Types
`Ping` `Pong` `PairingHello` `PairingChallenge` `PairingConfirm` `PairingDone`
`Unpair` `ClipboardSync` `FileOffer` `FileAccept` `FileChunk` `FileAck` `FileDone`
`UrlOpen` `BufferAppend` `NotificationMirror` `NotificationAction` `SmsList`
`SmsListResult` `SmsReply` `CallEvent` `CallAction` `Error`

---

## Common Pitfalls (Debugging Checklist)

| Symptom | Cause | Fix |
|---------|-------|-----|
| `AEADBadTagException` on Android | HKDF salt order differs | Use `sorted([id1, id2])` on BOTH sides |
| `envelope decode failed post-decrypt` on Mac | Android omits `v` field | Set `encodeDefaults = true` in Envelope.json |
| `NetworkOnMainThreadException` | `send()` called from UI thread | Run on `Dispatchers.IO` |
| Mac crash in `parse()` | `Data.subdata(in:)` trap | Read bytes manually via `startIndex` |
| Keychain password loop | Ad-hoc signing changes identity each rebuild | Use file-based storage, not Keychain |
| `InvalidKeySpecException` on Android | Wrong OID byte in X.509 prefix | Ed25519 = `0x70`, X25519 = `0x6e` |
| mDNS not finding Mac on Android | Device ROM freezes background apps | Use manual connect; add WakeLock + MulticastLock |
| Clipboard floods before pairing | No `isPaired` guard | Check `PairingStore.isPaired` before `broadcastNow()` |
| Connection drops on screen-off | No WakeLock | Add `WAKE_LOCK` permission + acquire |
| Pairing works but "nothing happens" | UI didn't switch to paired view | Check `connectionState` / `pairingState` StateFlows |

---

## Development Workflow

1. **Edit Mac code** → `swiftc -typecheck` (fast check) → `xcodebuild build`
2. **Edit Android code** → `./gradlew :app:assembleDebug` → `adb install -r`
3. **Add new Swift file** → `xcodegen generate` (in `mac/`)
4. **Add new Kotlin file** → just build (Gradle auto-discovers)
5. **Test pairing** → Clear state on both sides → Manual connect → PIN → Pair
6. **Check logs** → `adb logcat -s "masync:V"` + `/usr/bin/log show --predicate 'subsystem == "com.masync.MacSync"'`

---

## Phase Status

| Phase | Feature | Status |
|-------|---------|--------|
| 1 | mDNS discovery + auto-reconnect | ✅ Working (mDNS unreliable on some ROMs; manual fallback works) |
| 1 | PIN pairing + secure channel | ✅ Working end-to-end |
| 2 | Clipboard sync (text/image/fileRef) | ✅ Working |
| 2 | File transfer (chunked, SHA-256) | ✅ Working |
| 2 | Menu bar UI (Mac) + Compose UI (Android) | ✅ Working |
| 2 | Auto-pair on subsequent launches | ✅ Working (PairingStore) |
| 3 | URL handoff | ✅ Working (basic) |
| 3 | Buffer history | ⬜ Scaffold (in-memory, no persistence/search UI) |
| 4 | Notification mirroring | ⬜ Scaffold (code present, untested) |
| 4 | SMS reply + call decline | ✅ Implemented (via InCallService / CallAction) |
| 5 | Dial-out + contact list | ✅ Implemented (ContactList / CallAction.dial) |
| 6 | In-call audio on Mac | ✅ Implemented (secondary TCP socket + AVAudioEngine, experimental) |

---

## Key Constants

| Constant | Value | Where |
|----------|-------|-------|
| TCP port | 47191 | `AppSettings.port`, `ConnectionService.manualPort` |
| Bonjour service type | `_masync._tcp` | `WireListener`, `NsdDiscover`, `Discovery` |
| HKDF info | `"masync-v1"` | `SecureChannel` (both sides) |
| Chunk size | 512 KiB (524288) | `FileTransfer.chunkSize` (both sides) |
| Max frame | 16 MiB | `Frame.maxFrame` (both sides) |
| Clipboard poll interval | 500ms | `ClipboardSync` (Mac side) |
| Max transfer log | 30 items (UI) / 200 (buffer ring) | `MenuView` / `BufferStore` |
| AppSettings default port | 47191 | `AppSettings.swift` |
| Mac subsystem (logging) | `com.masync.MacSync` | `Logger.swift` |
| Android log tag | `masync` | All Android files |
| Android minSdk | 33 (Android 13+) | `app/build.gradle.kts` |
| Mac deployment target | 13.0 (macOS Ventura) | `project.yml` |
| FileProvider authority | `com.masync.app.fileprovider` | `AndroidManifest.xml` |
| Mac bundle ID | `com.masync.MacSync` | `project.yml` |
| Android package | `com.masync.app` | `app/build.gradle.kts` |
