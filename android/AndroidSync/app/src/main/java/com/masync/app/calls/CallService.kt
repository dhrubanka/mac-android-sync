package com.masync.app.calls

import android.content.Intent
import android.net.Uri
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.VideoProfile
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Android-side call observer / controller.
 *
 * This service is the in-call UI backend when MacSync is set as the default
 * phone/dialer app. It observes cellular call state changes and forwards them
 * to the Mac as [CallEvent] envelopes. It also performs actions coming from
 * the Mac ([CallAction]).
 */
class CallService : InCallService() {

    companion object {
        @Volatile
        var instance: CallService? = null

        private val callsById = Collections.synchronizedMap(LinkedHashMap<String, Call>())
        private val idByCall = Collections.synchronizedMap(LinkedHashMap<Call, String>())

        /** Actions exposed to [CallController]. */
        fun applyAction(callId: String?, action: String?, number: String?, audioPort: Int?) {
            when (action) {
                "answer" -> forCall(callId)?.answer(VideoProfile.STATE_AUDIO_ONLY)
                "decline", "end" -> forCall(callId)?.disconnect()
                "hold" -> forCall(callId)?.hold()
                "unhold" -> forCall(callId)?.unhold()
                "mute" -> setMute(true)
                "unmute" -> setMute(false)
                "dial" -> number?.let { placeOutgoingCall(it) }
                "hiq" -> instance?.startAudioHandoff(callId, audioPort)
                "bye" -> instance?.stopAudioHandoff(callId)
                else -> {}
            }
        }

        private fun forCall(callId: String?): Call? = callId?.let { callsById[it] }

        private fun setMute(muted: Boolean) {
            val am = MasyncApp.instance.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            am.setMicrophoneMute(muted)
            // Re-emit the current primary call so the Mac sees the mute state update.
            instance?.emitPrimaryState()
        }

        private fun placeOutgoingCall(number: String) {
            val tel = Uri.parse("tel:${number.trim()}")
            try {
                val tm = MasyncApp.instance.getSystemService(android.content.Context.TELECOM_SERVICE) as android.telecom.TelecomManager
                tm.placeCall(tel, android.os.Bundle())
            } catch (e: Exception) {
                android.util.Log.e("masync", "placeOutgoingCall failed: $e")
            }
        }
    }

    private val callbacks = Collections.synchronizedMap(LinkedHashMap<Call, Call.Callback>())

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val callId = idByCall[call] ?: UUID.randomUUID().toString()
        callsById[callId] = call
        idByCall[call] = callId

        val cb = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                val id = idByCall[call] ?: return
                val kind = mapState(state)
                emitEvent(id = id, call = call, kind = kind)
                updateInCallUI(id, call, kind)
            }
            override fun onDetailsChanged(call: Call, details: Call.Details) {
                val id = idByCall[call] ?: return
                val kind = mapState(call.state)
                emitEvent(id = id, call = call, kind = kind)
                updateInCallUI(id, call, kind)
            }
        }
        callbacks[call] = cb
        call.registerCallback(cb)

        val initialKind = when (call.state) {
            Call.STATE_RINGING -> "incoming"
            Call.STATE_DIALING, Call.STATE_CONNECTING -> "dialing"
            else -> mapState(call.state)
        }
        emitEvent(id = callId, call = call, kind = initialKind)
        updateInCallUI(callId, call, initialKind)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        callbacks.remove(call)?.let { call.unregisterCallback(it) }
        val id = idByCall.remove(call) ?: return
        emitEvent(id = id, call = call, kind = "disconnected")
        callsById.remove(id)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /** Emit state for the most-recently-added active call (used after mute changes). */
    private fun emitPrimaryState() {
        val entry = callsById.entries.lastOrNull() ?: return
        emitEvent(id = entry.key, call = entry.value, kind = mapState(entry.value.state))
    }

    private fun emitEvent(id: String, call: Call, kind: String) {
        val number = extractNumber(call) ?: ""
        val contactName = if (number.isNotEmpty()) ContactLookup.resolve(this, number) else null
        val muted = (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).isMicrophoneMute
        val p = Payload(
            callId = id,
            kind = kind,
            number = number,
            contactName = contactName,
            muted = muted,
            ts = isoNow()
        )
        android.util.Log.i("masync", "CallEvent $kind id=${id.take(8)} number=$number")
        DeviceRouter.send(Envelope.make(Envelope.CALL_EVENT, MasyncApp.identity.deviceId, payload = p))
    }

    private fun updateInCallUI(callId: String, call: Call, kind: String) {
        val number = extractNumber(call) ?: ""
        val name = if (number.isNotEmpty()) ContactLookup.resolve(this, number) else null
        InCallActivity.update(callId, number, name, kind)
        try {
            val intent = Intent(this, InCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(InCallActivity.EXTRA_CALL_ID, callId)
                .putExtra(InCallActivity.EXTRA_NUMBER, number)
                .putExtra(InCallActivity.EXTRA_NAME, name)
                .putExtra(InCallActivity.EXTRA_STATE, kind)
            startActivity(intent)
        } catch (e: Exception) {
            android.util.Log.w("masync", "InCallActivity launch failed: $e")
        }
    }

    private fun extractNumber(call: Call): String? {
        val handle = call.details?.handle
        if (handle != null && handle.scheme == "tel") return handle.schemeSpecificPart
        val gateway = call.details?.gatewayInfo?.gatewayAddress
        if (gateway != null && gateway.scheme == "tel") return gateway.schemeSpecificPart
        return null
    }

    private fun mapState(state: Int): String = when (state) {
        Call.STATE_NEW -> "incoming"
        Call.STATE_RINGING -> "ringing"
        Call.STATE_DIALING -> "dialing"
        Call.STATE_CONNECTING -> "ringing"
        Call.STATE_ACTIVE -> "connected"
        Call.STATE_HOLDING -> "held"
        Call.STATE_DISCONNECTING -> "connected"
        Call.STATE_DISCONNECTED -> "disconnected"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "dialing"
        else -> "incoming"
    }

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.getDefault()).format(Date())

    private fun startAudioHandoff(callId: String?, port: Int?) {
        android.util.Log.d("masync", "audio handoff requested callId=$callId port=$port")
        port?.let { CallAudio.start(it) }
    }

    private fun stopAudioHandoff(callId: String?) {
        android.util.Log.d("masync", "audio handoff stop requested callId=$callId")
        CallAudio.stop()
    }
}
