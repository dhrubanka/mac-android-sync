package com.masync.app.calls

import android.content.Context
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Monitors cellular call state transitions (connected / disconnected) on API 33+
 * via [TelephonyCallback]. The incoming-call detection with caller ID is handled
 * by [CallScreenService]; this just fills in state transitions after the call
 * is allowed to ring.
 */
object CallStateMonitor {
    private const val TAG = "masync"

    @Volatile
    private var sharedCallId: String? = null

    @Volatile
    private var sharedNumber: String = ""

    @Volatile
    private var sharedContactName: String? = null

    fun setSharedCallInfo(callId: String?, number: String, contactName: String?) {
        sharedCallId = callId
        sharedNumber = number
        sharedContactName = contactName
    }

    private var callback: TelephonyCallback? = null
    private var firstState = true

    fun start(context: Context) {
        if (callback != null) return
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return

        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                // Skip the initial IDLE callback fired on registration.
                if (firstState && state == TelephonyManager.CALL_STATE_IDLE) {
                    firstState = false
                    return
                }
                firstState = false
                android.util.Log.i(TAG, "CallStateMonitor: state=$state callId=$sharedCallId")
                val kind = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> "ringing"
                    TelephonyManager.CALL_STATE_OFFHOOK -> "connected"
                    TelephonyManager.CALL_STATE_IDLE -> "disconnected"
                    else -> return
                }
                val cid = sharedCallId ?: java.util.UUID.randomUUID().toString()
                val p = Payload(
                    callId = cid,
                    kind = kind,
                    number = sharedNumber,
                    contactName = sharedContactName,
                    ts = isoNow()
                )
                DeviceRouter.send(
                    Envelope.make(
                        Envelope.CALL_EVENT,
                        MasyncApp.identity.deviceId,
                        payload = p
                    )
                )
                if (state == TelephonyManager.CALL_STATE_IDLE) {
                    sharedCallId = null
                    sharedNumber = ""
                    sharedContactName = null
                }
            }
        }
        callback = cb
        try {
            tm.registerTelephonyCallback(context.mainExecutor, cb)
            android.util.Log.i(TAG, "TelephonyCallback registered")
        } catch (e: Exception) {
            android.util.Log.e(TAG, "registerTelephonyCallback failed: $e")
        }
    }

    fun stop(context: Context) {
        val cb = callback ?: return
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        try { tm.unregisterTelephonyCallback(cb) } catch (_: Exception) {}
        callback = null
    }

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.getDefault()).format(Date())
}
