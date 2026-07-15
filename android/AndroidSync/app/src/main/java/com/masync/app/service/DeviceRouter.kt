package com.masync.app.service

import com.masync.app.MasyncApp
import com.masync.app.calls.CallController
import com.masync.app.calls.CallService
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.clipboard.ClipboardSync
import com.masync.app.contacts.ContactsProvider
import com.masync.app.files.FileTransfer
import com.masync.app.notifications.NotificationFwdService
import com.masync.app.url.UrlHandoff
import com.masync.app.buffer.BufferStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

object DeviceRouter {
    private val seq = AtomicLong(0)
    private val seenSeqs = HashMap<String, Long>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val pendingPairingPIN = MutableStateFlow<String?>(null)
    val pairingState = MutableStateFlow("Idle")
    val transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val lastPongAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
    private var challengeNonce: String? = null
    private var challengeMacDeviceId: String? = null

    private val clipboard = ClipboardSync
    private val files = FileTransfer
    private val url = UrlHandoff
    private val buffer = BufferStore
    private val contacts = ContactsProvider

    fun send(env: Envelope) {
        val s = MasyncApp.session.value ?: run {
            android.util.Log.w("masync", "send: session is null, dropping ${env.type}")
            return
        }
        val payload = env.copy(seq = seq.incrementAndGet().toULong())
        ioScope.launch {
            try {
                s.channel.send(payload)
                android.util.Log.i("masync", "send OK: ${env.type} seq=${payload.seq}")
            } catch (e: Exception) {
                android.util.Log.e("masync", "send FAILED: ${env.type}: $e")
            }
        }
    }

    fun sendTo(_peer: String, env: Envelope) = send(env)  // single-peer v1

    fun handle(env: Envelope) {
        if (env.v != 1) return
        val last = seenSeqs[env.deviceId] ?: -1
        if (env.type != Envelope.PING && env.seq.toLong() <= last) return
        seenSeqs[env.deviceId] = env.seq.toLong()

        when (env.type) {
            Envelope.PING -> replyPong(env)
            Envelope.PONG -> { lastPongAt.set(System.currentTimeMillis()) }
            Envelope.PAIRING_CHALLENGE -> startPairing(env)
            Envelope.PAIRING_DONE -> finalizePairing(env)
            Envelope.UNPAIR -> handleUnpair(env)
            Envelope.CLIPBOARD_SYNC -> clipboard.receive(env)
            Envelope.URL_OPEN -> url.open(env)
            Envelope.BUFFER_APPEND -> buffer.append(env)
            Envelope.FILE_OFFER -> files.receiveOffer(env)
            Envelope.FILE_ACCEPT -> files.receiveAccept(env)
            Envelope.FILE_CHUNK -> files.receiveChunk(env)
            Envelope.FILE_ACK -> files.receiveAck(env)
            Envelope.FILE_DONE -> files.receiveDone(env)
            Envelope.NOTIF_ACTION -> NotificationFwdService.dispatch(env)
            Envelope.CALL_ACTION -> CallController.dispatch(env)
            Envelope.CONTACT_LIST -> contacts.lookup(env)
            else -> {}
        }
    }

    private fun handleUnpair(env: Envelope) {
        MasyncApp.session.value?.socket?.close()
        MasyncApp.session.value = null
        PairingStore.clear()
        pairingState.value = "Idle"
        ConnectionService.connectionState.value = "Disconnected"
        android.util.Log.i("masync", "Unpaired by Mac — clearing pairing state")
    }

    private fun replyPong(env: Envelope) { sendTo(env.deviceId, Envelope.make(Envelope.PONG, MasyncApp.identity.deviceId)) }

    private fun startPairing(env: Envelope) {
        // Capture the Mac-provided nonce + device id; needed to sign the right challenge.
        challengeNonce = env.payload.nonce
        challengeMacDeviceId = env.payload.deviceId
        pairingState.value = "Enter the 6-digit PIN shown on your Mac"
        pendingPairingPIN.value = "waiting"
    }

    /** Called from UI once user has typed the 6-digit PIN displayed on the Mac. */
    fun submitPin(pin: String) {
        android.util.Log.i("masync", "submitPin: pin=$pin session=${MasyncApp.session.value != null} nonce=$challengeNonce macId=$challengeMacDeviceId")
        val s = MasyncApp.session.value ?: run {
            android.util.Log.e("masync", "submitPin: no session")
            pairingState.value = "Not connected to Mac"
            return
        }
        val nonce = challengeNonce ?: run {
            android.util.Log.e("masync", "submitPin: no challengeNonce (Mac didn't send PairingChallenge?)")
            pairingState.value = "No pairing challenge received"
            return
        }
        val macId = challengeMacDeviceId ?: s.channel.peerDeviceId
        android.util.Log.i("masync", "submitPin: signing macId=$macId nonce=$nonce pin=$pin")
        val signed = (macId.toByteArray() + nonce.toByteArray() + pin.toByteArray())
        val sigB64 = java.util.Base64.getEncoder().encodeToString(MasyncApp.identity.sign(signed))
        val p = Payload(sigB64 = sigB64, nonce = nonce, features = listOf("notif", "sms", "call", "buffer"))
        android.util.Log.i("masync", "submitPin: sending PairingConfirm envelope")
        send(Envelope.make(Envelope.PAIRING_CONFIRM, MasyncApp.identity.deviceId, payload = p))
        pairingState.value = "Confirming…"
    }

    private fun finalizePairing(env: Envelope) {
        if (env.payload.ok == true) {
            val s = MasyncApp.session.value
            if (s != null) {
                PairingStore.pairedMacDeviceId = s.channel.peerDeviceId
                PairingStore.isPaired = true
            }
            pairingState.value = "Paired with Mac ✓"
            ConnectionService.connectionState.value = "Connected to Mac"
        } else {
            pairingState.value = "Pairing failed: ${env.payload.reason}"
        }
    }
}

data class Transfer(val id: String = UUID.randomUUID().toString(), val kind: String,
                    val name: String, val total: Long = 0, val done: Long = 0,
                    val state: String = "pending", val peer: String? = null,
                    val localPath: String? = null,
                    val timestamp: Long = System.currentTimeMillis())