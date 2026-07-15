package com.masync.app.calls

import android.media.AudioManager
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope

/**
 * Router target for [CallAction] envelopes coming from the Mac.
 *
 * On OEMs that block third-party default dialers (ColorOS/OnePlus), only
 * "decline" works — and only during the [CallScreenService] hold window
 * (first 8 seconds before the phone rings).
 *
 * "speaker" toggles speakerphone (works without dialer role).
 */
object CallController {

    fun dispatch(env: Envelope) {
        val action = env.payload.action ?: return
        val callId = env.payload.callId
        val number = env.payload.number
        val audioPort = env.payload.audioPort

        android.util.Log.i("masync", "CallController.dispatch: action=$action callId=$callId")

        when (action) {
            "decline", "end" -> {
                // Try default-dialer path first (no-op if not default dialer).
                CallService.applyAction(callId, "decline", number, audioPort)
                // Fallback: reject via call-screening hold.
                CallScreenService.requestDecline(callId)
            }
            "speaker_on" -> setSpeaker(true)
            "speaker_off" -> setSpeaker(false)
            else -> {
                CallService.applyAction(callId, action, number, audioPort)
            }
        }
    }

    private fun setSpeaker(on: Boolean) {
        val am = MasyncApp.instance.getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager
        am.isSpeakerphoneOn = on
        android.util.Log.i("masync", "speakerphone=$on")
    }
}
