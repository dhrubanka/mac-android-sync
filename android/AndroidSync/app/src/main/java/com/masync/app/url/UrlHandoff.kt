package com.masync.app.url

import android.content.Intent
import android.net.Uri
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope

object UrlHandoff {
    fun open(env: Envelope) {
        val s = env.payload.url ?: return
        if (!s.startsWith("http://") && !s.startsWith("https://")) return
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(s)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        MasyncApp.instance.startActivity(i)
    }
}