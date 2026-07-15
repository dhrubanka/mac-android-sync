package com.masync.app.calls

import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.CallScreeningService.CallResponse
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Call-screening fallback for OEMs that block third-party default dialers.
 *
 * When MacSync holds the Caller ID & spam role, this service is invoked for
 * every incoming call BEFORE the phone starts ringing. We:
 *  1. Forward caller info to the Mac as a [CallEvent].
 *  2. Hold the screening response for up to [HOLD_SECONDS] seconds.
 *  3. If the Mac sends a "decline" [CallAction] within that window, reject.
 *  4. Otherwise allow the call to ring normally.
 */
class CallScreenService : CallScreeningService() {

    companion object {
        private const val TAG = "masync"
        private const val HOLD_SECONDS = 8L

        @Volatile
        private var activeCallId: String? = null

        @Volatile
        private var activeDetails: Call.Details? = null

        private val declineRequested = AtomicBoolean(false)

        /** Called by [CallController] when the Mac asks to decline the current ringing call. */
        fun requestDecline(callId: String?) {
            android.util.Log.i(TAG, "CallScreenService.requestDecline callId=$callId active=$activeCallId")
            if (callId == activeCallId || callId == null) {
                declineRequested.set(true)
            }
        }

        /** Whether a screening hold is currently active. */
        fun isHolding(): Boolean = activeDetails != null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onScreenCall(callDetails: Call.Details) {
        val number = callDetails.handle?.schemeSpecificPart ?: ""
        val callId = UUID.randomUUID().toString()
        activeCallId = callId
        activeDetails = callDetails
        declineRequested.set(false)

        val contactName = if (number.isNotEmpty()) ContactLookup.resolve(this, number) else null
        android.util.Log.i(TAG, "CallScreenService.onScreenCall: id=$callId number=$number name=$contactName")

        // Share call info so CallStateMonitor can report connected/disconnected with the same callId.
        CallStateMonitor.setSharedCallInfo(callId, number, contactName)

        val p = Payload(
            callId = callId,
            kind = "incoming",
            number = number,
            contactName = contactName,
            ts = isoNow()
        )
        DeviceRouter.send(
            Envelope.make(Envelope.CALL_EVENT, MasyncApp.identity.deviceId, payload = p)
        )

        // Hold the screening response — the phone won't ring until we call respondToCall.
        scope.launch {
            val deadline = System.currentTimeMillis() + (HOLD_SECONDS * 1000)
            while (isActive && System.currentTimeMillis() < deadline) {
                if (declineRequested.get()) break
                delay(200)
            }

            val shouldDecline = declineRequested.getAndSet(false)
            activeDetails = null
            activeCallId = null

            // If we're rejecting the call, the TelephonyCallback will never see
            // RINGING/OFFHOOK/IDLE because the call is blocked at the screening
            // layer. Emit "disconnected" ourselves so the Mac clears its call UI.
            if (shouldDecline) {
                android.util.Log.i(TAG, "CallScreenService: REJECTING call $callId")
                emitEvent(callId, number, contactName, "disconnected")
            }

            val response = if (shouldDecline) {
                CallResponse.Builder()
                    .setDisallowCall(true)
                    .setRejectCall(true)
                    .setSkipCallLog(false)
                    .setSkipNotification(false)
                    .build()
            } else {
                android.util.Log.i(TAG, "CallScreenService: ALLOWING call $callId to ring")
                CallResponse.Builder()
                    .setDisallowCall(false)
                    .setRejectCall(false)
                    .build()
            }
            try {
                respondToCall(callDetails, response)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "CallScreenService respondToCall failed: $e")
            }
        }
    }

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.getDefault()).format(Date())

    private fun emitEvent(callId: String, number: String, contactName: String?, kind: String) {
        val p = Payload(
            callId = callId,
            kind = kind,
            number = number,
            contactName = contactName,
            ts = isoNow()
        )
        DeviceRouter.send(
            Envelope.make(Envelope.CALL_EVENT, MasyncApp.identity.deviceId, payload = p)
        )
    }
}
