package com.masync.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter
import java.util.UUID

class NotificationFwdService : NotificationListenerService() {

    companion object {
        const val KEY_REPLY = "masync_reply_key"
        const val KEY_NOTIF_ID = "masync_notif_id"
        const val CH = "masync_mirror"

        @Volatile private var listenerInstance: NotificationListenerService? = null

        /**
         * Called by DeviceRouter when the Mac sends a NotificationAction envelope.
         * For "reply" we find the Android notification's reply RemoteInput action,
         * put our text into an intent, and invoke the action's PendingIntent. For
         * "dismiss" we cancel the notification via the listener.
         */
        fun dispatch(env: Envelope) {
            val notifId = env.payload.notifId ?: return
            when (env.payload.action) {
                "reply" -> reply(notifId, env.payload.replyText ?: "")
                "dismiss" -> dismiss(notifId)
                else -> {}
            }
        }

        private fun reply(notifId: String, text_: String) {
            val l = listenerInstance ?: return
            val sbns = l.activeNotifications ?: return
            val sbn = sbns.firstOrNull { it.notification.extras.getString(KEY_NOTIF_ID) == notifId } ?: return
            val actions = sbn.notification.actions ?: return
            val target = actions.firstOrNull { act ->
                act.remoteInputs?.isNotEmpty() == true
            } ?: return
            val inputs = target.remoteInputs ?: return
            val intent = Intent().putExtra(KEY_REPLY, text_)
            val results = Bundle().apply { for (ri in inputs) putCharSequence(ri.resultKey, text_) }
            // Attach RemoteInput results so the receiving app reads our text.
            RemoteInput.addResultsToIntent(inputs, intent, results)
            try { target.actionIntent.send(MasyncApp.instance, 0, intent) }
            catch (e: Exception) { Log_e("reply send failed: $e") }
        }

        private fun dismiss(notifId: String) {
            val l = listenerInstance ?: return
            val sbn = l.activeNotifications?.firstOrNull { it.notification.extras.getString(KEY_NOTIF_ID) == notifId } ?: return
            l.cancelNotification(sbn.key)
        }

        private fun Log_e(s: String) { android.util.Log.w("masync", s) }
    }

    override fun onListenerConnected() {
        listenerInstance = this
        ensureChannel(MasyncApp.instance)
    }

    override fun onListenerDisconnected() { listenerInstance = null }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        if (n.extras.getString(KEY_NOTIF_ID) != null) return  // don't echo our own mirrors
        val cx = n.extras.getString(NotificationCompat.EXTRA_BIG_TEXT)
            ?: n.extras.getString(NotificationCompat.EXTRA_TEXT) ?: return
        val title = n.extras.getString(NotificationCompat.EXTRA_TITLE) ?: packageName
        val notifId = UUID.randomUUID().toString()
        n.extras.putString(KEY_NOTIF_ID, notifId)

        val replySupported = n.actions?.any { it.remoteInputs?.isNotEmpty() == true } ?: false
        val p = Payload(
            notifId = notifId, app = sbn.packageName, title = title, text = cx,
            actions = n.actions?.map { it.title?.toString() ?: "" }?.toList(),
            replySupported = replySupported,
            ts = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX").format(java.util.Date())
        )
        DeviceRouter.send(Envelope.make(Envelope.NOTIF_MIRROR, MasyncApp.identity.deviceId, payload = p))
    }

    private fun ensureChannel(c: Context) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CH, "Android → Mac", NotificationManager.IMPORTANCE_HIGH))
        }
    }
}