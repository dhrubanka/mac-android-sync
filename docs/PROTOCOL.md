# Protocol

## Transport

- TCP, default port **47191** (overridable in Settings).
- Service advertised over Bonjour / mDNS as **`_masync._tcp`**.
- The **Mac** listens; the **Android** device initiates the TCP connection.
- Pre-handshake: plaintext JSON `HandshakeHello` frames.
- Post-handshake: AES-GCM encrypted envelope frames.

## Framing

Every frame on the wire is:

```
┌────────────────┬──────────────────────────────────────────┐
│ 4 bytes BE len │  body (exactly `len` bytes)               │
└────────────────┴──────────────────────────────────────────┘
```

**Pre-handshake body**: UTF-8 JSON `HandshakeHello` (plaintext, before ECDH).

**Post-handshake body**: AES-GCM `combined = nonce(12) + ciphertext + tag(16)`.

The receiver:
1. Reads 4 bytes → big-endian length
2. Reads `length` bytes → `combined`
3. Splits: first 12 bytes = nonce, rest = ciphertext + GCM tag
4. `AES.GCM.open(combined, key)` → plaintext JSON envelope
5. Decodes `Envelope` from JSON

Max frame: 16 MiB guard (`Frame.maxFrame`).

### HandshakeHello (plaintext, pre-encryption)

```json
{
  "deviceId": "19f5ea510176e46bf67b036807b",
  "ed25519PubB64": "KQBA4LlYtmKD...",
  "ecdhPubB64": "<base64 raw 32-byte X25519 public key>",
  "sigB64": "<base64 Ed25519 signature of (deviceId.bytes + ecdhPub.raw)>",
  "features": ["notif", "sms", "call", "buffer"]
}
```

Both sides send their `HandshakeHello` immediately on connection. Each side:
1. Verifies the peer's Ed25519 signature on `(peerDeviceId + peerEcdhPub)`
2. Computes X25519 ECDH: `myEphemeral.sharedSecret(from: peerEcdhPub)`
3. Derives AES-256-GCM key via HKDF-SHA256:
   - IKM = raw shared secret (32 bytes)
   - Salt = `sorted([myDeviceId, peerDeviceId]).joined().utf8`
   - Info = `"masync-v1".utf8`
   - Output = 32 bytes

**Critical**: The salt MUST be sorted lexicographically on both sides, otherwise
the derived keys differ and every packet fails with `AEADBadTagException` /
`aes-gcm open failed`.

### Key Encoding

- **Mac (CryptoKit)**: raw 32-byte keys (`.rawRepresentation`)
- **Android (JCA)**: X.509 DER-encoded (44 bytes = 12-byte prefix + 32 raw)
- **Bridge**: `RawKeyEncoding.kt` extracts raw 32 bytes from X.509 (last 32),
  reconstructs X.509 by prepending the fixed 12-byte prefix.
- Ed25519 OID 1.3.101.112 → prefix byte `0x70`
- X25519 OID 1.3.101.110 → prefix byte `0x6e`

## Envelope (post-handshake, encrypted)

```json
{
  "v": 1,
  "type": "PairingConfirm",
  "deviceId": "19f5cca0d9d4...",
  "seq": 1,
  "inReplyTo": null,
  "payload": { ... }
}
```

- `v`: protocol version (always 1) — **must be present even if default** (Android uses `encodeDefaults = true`)
- `type`: message type string
- `deviceId`: sender's device ID (hex, no dashes)
- `seq`: per-sender monotonic; receiver drops `seq <= lastSeen`
- `payload`: flat struct with nullable fields for all message types

## Message Types

| type | dir | key payload fields |
|------|-----|-------------------|
| `Ping` | both | `ts` |
| `Pong` | both | `ts`, `rttMs` (optional) |
| `PairingChallenge` | M→A | `deviceId`, `pubKeyB64`, `nonce` |
| `PairingConfirm` | A→M | `sigB64` (Ed25519 of macId+nonce+pin), `nonce`, `features` |
| `PairingDone` | M→A | `ok`, `features`, `reason?` |
| `Unpair` | both | — |
| `ClipboardSync` | both | `kind` (text/image/fileRef), `text?`, `imageB64?`, `fileRef?`, `originDeviceId`, `changeCount` |
| `FileOffer` | both | `fileId`, `name`, `mime`, `sizeBytes`, `chunkSize`, `totalChunks` |
| `FileAccept` | both | `fileId`, `accept`, `reason?` |
| `FileChunk` | both | `fileId`, `chunkIndex`, `offset`, `dataB64` |
| `FileAck` | both | `fileId`, `chunkIndex` |
| `FileDone` | both | `fileId`, `ok`, `sha256B64` |
| `UrlOpen` | both | `url` |
| `BufferAppend` | both | `entry: BufferEntry` |
| `NotificationMirror` | A→M | `notifId`, `app`, `title`, `text`, `actions`, `replySupported` |
| `NotificationAction` | M→A | `notifId`, `action` (dismiss/reply), `replyText?` |
| `SmsList` | M→A | — |
| `SmsListResult` | A→M | `threads: [SmsThread]` |
| `SmsReply` | M→A | `threadId`, `body` |
| `CallEvent` | A→M | `callId`, `kind` (incoming/dialing/ringing/connected/held/disconnected), `number`, `contactName`, `muted` |
| `CallAction` | M→A | `callId`, `action` (answer/decline/end/hold/unhold/mute/unmute/dial), `number` (dial), `audioPort` (hiq/bye) |
| `ContactList` | M→A | `query` |
| `ContactListResult` | A→M | `contacts: [ContactEntry]` |
| `Error` | both | `code`, `msg`, `refSeq?` |

## Pairing Flow

1. Android connects → secure handshake completes → Mac sees unknown peer
2. Mac generates 6-digit PIN + nonce → sends `PairingChallenge` → shows PIN in UI
3. Android receives challenge → stores nonce → UI shows "Enter PIN"
4. User types PIN → Android signs `(macDeviceId + nonce + pin)` → sends `PairingConfirm`
5. Mac verifies Ed25519 signature + PIN match → adds to `pairedPeers` → sends `PairingDone(ok=true)`
6. Android stores `pairedMacHost`, `pairedMacDeviceId`, `isPaired=true`

Subsequent connections: Mac finds peer in `pairedPeers` → trusts immediately → no PIN needed.

## Clipboard Semantics

- `kind="text"` → `text` field
- `kind="image"` → `imageB64` (base64-encoded raw image bytes, PNG format)
- `kind="fileRef"` → `fileRef = { name, mime, sizeBytes }` only (lazy upload on paste)
- Every `ClipboardSync` carries `originDeviceId`; receiver suppresses echo
- Both sides check `isPaired` before broadcasting

## File Transfer Flow

1. Sender sends `FileOffer` (with MIME type from UTType/ContentResolver)
2. Receiver replies `FileAccept{accept: true}` (or false if declined)
3. Sender streams `FileChunk` frames (base64 data, 512 KiB chunks)
4. Receiver acks each chunk with `FileAck`
5. After all chunks → sender sends `FileDone{sha256B64}`
6. Receiver verifies SHA-256 → writes to Downloads (Android) / Download folder (Mac)

## Replay Protection

- Each sender maintains a monotonic `seq` per session
- Receiver tracks `lastSeenSeq[peerDeviceId]`
- Any envelope with `seq <= lastSeenSeq` is dropped (except Ping)
- `seq` is per-sender, so both directions move independently

## Feature Flags

Negotiated via `HandshakeHello.features` and `PairingConfirm.features`:

| key | meaning |
|-----|---------|
| `notif` | Remote can send `NotificationMirror` |
| `sms` | Remote can request `SmsList` / send `SmsReply` |
| `call` | Remote can send `CallAction`, receive `CallEvent`, and request `ContactList` |
| `buffer` | Remote can send `BufferAppend` |
| `binary` | Future: inline binary chunk frames (v2) |