# mac-android-sync

A personal-use, native Mac ↔ Android sync tool. Menu bar app on macOS, foreground service + Compose UI on Android. Connects over Wi-Fi/LAN with mDNS/Bonjour auto-discovery, pairing-code + Ed25519-signed secure channel.

Priority features: **clipboard sync** (text / images / file refs) and **bidirectional file transfer**. Plus: URL handoff, universal copy-paste buffer history, Android → Mac notification mirroring, SMS reply + call decline from Mac.

## Status

- [x] Phase 0 — Repo scaffold, docs, protocol spec
- [x] Phase 1 — mDNS discovery + pairing-code + secure channel (CryptoKit/JCA, no TLS)
- [x] Phase 2 — Clipboard sync + file transfer + menu bar UI + Android UI *(MVP)*
- [x] Auto-pair on subsequent launches (PairingStore + UserDefaults)
- [x] URL handoff
- [ ] Buffer history persistence (Room/SwiftData) — scaffold in-memory
- [ ] Notification mirroring — scaffold, untested
- [ ] SMS reply + call decline — scaffold, untested

## Repo layout

```
mac-android-sync/
├── AGENTS.md              # Reference guide for AI agents (start here!)
├── docs/
│   ├── ARCHITECTURE.md    # Component diagram, threading, API coverage
│   └── PROTOCOL.md        # Wire format, message types, pairing flow
├── proto/sync.proto       # Protocol schema (spec only — wire format is JSON)
├── mac/                   # Swift menu bar app (XcodeGen)
│   ├── project.yml
│   └── MacSync/Sources/   (22 Swift files)
└── android/AndroidSync/   # Kotlin Gradle project
    ├── settings.gradle.kts
    ├── build.gradle.kts
    ├── gradle/wrapper/
    └── app/src/main/       (16 Kotlin files + resources)
```

## Quick start

### Mac
```sh
brew install xcodegen
cd mac && xcodegen generate
open MacSync.xcodeproj   # ⌘R to run
# Or build from CLI:
xcodebuild -project MacSync.xcodeproj -scheme MacSync -configuration Debug \
  -destination 'platform=macOS' build
```

### Android
```sh
cd android/AndroidSync
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
# Or open in Android Studio: open android/AndroidSync
```

### First-time pairing
1. Run MacSync — menu bar icon appears
2. Click the menu bar icon → **Generate Pairing PIN**
3. Note the Mac's IP (shown in the popover with a copy button)
4. Open Android app → enter Mac IP → **Connect**
5. Wait for "Connected — enter PIN on Mac"
6. Enter the 6-digit PIN → tap **Pair**
7. Done! Subsequent launches auto-connect (no PIN needed)

### View logs
```sh
# Android
adb logcat -s "masync:V"

# Mac
/usr/bin/log show --predicate 'subsystem == "com.masync.MacSync"' --last 60s
```

### Clean stale state (if pairing is broken)
```sh
# Mac
defaults delete com.masync.MacSync pairedPeers 2>/dev/null
rm -rf ~/Library/Application\ Support/MacSync/

# Android
adb shell run-as com.masync.app rm -f /data/data/com.masync.app/shared_prefs/masync_pairing.xml
adb shell am force-stop com.masync.app
```

## Key design decisions

See `AGENTS.md` for the full reference. Critical points:

- **Secure channel** uses CryptoKit/JCA (X25519 ECDH + Ed25519 signatures + AES-GCM), not TLS — ad-hoc signed apps can't easily do X.509
- **HKDF salt** must be `sorted([macDeviceId, androidDeviceId])` on both sides
- **Key encoding**: Mac uses raw 32-byte keys, Android uses X.509 DER — `RawKeyEncoding.kt` bridges
- **JSON** must use `encodeDefaults = true` on Android (Mac's Codable requires all fields)
- **NetworkOnMainThreadException**: Android `send()` must run on `Dispatchers.IO`
- **Clipboard sync** is guarded by `isPaired` check on both sides
- **File-based key storage** (not Keychain) on Mac — avoids ad-hoc signing password loops