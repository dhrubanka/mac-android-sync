package com.masync.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.activity.ComponentActivity

/**
 * Lightweight dialer entry point so Android can offer MacSync as a default
 * phone/dialer app. For ACTION_CALL / tel: VIEW intents it places the call
 * immediately (when CALL_PHONE is granted). For ACTION_DIAL it just forwards
 * to MainActivity.
 */
class DialerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action
        val tel = intent?.data
            ?: intent?.getStringExtra(Intent.EXTRA_PHONE_NUMBER)?.let { Uri.parse("tel:$it") }

        if (action == Intent.ACTION_CALL && tel != null) {
            placeCall(tel)
        } else {
            // ACTION_DIAL or no number — forward to the main app.
            startActivity(packageManager.getLaunchIntentForPackage(packageName))
        }
        finish()
    }

    private fun placeCall(uri: Uri) {
        try {
            val tm = getSystemService(TELECOM_SERVICE) as TelecomManager
            tm.placeCall(uri, null)
        } catch (e: SecurityException) {
            Toast.makeText(this, "CALL_PHONE permission required to place calls", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot place call: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
