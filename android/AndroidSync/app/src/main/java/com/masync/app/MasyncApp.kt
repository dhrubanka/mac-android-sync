package com.masync.app

import android.app.Application
import com.masync.app.identity.DeviceIdentity
import com.masync.app.security.SecureChannel
import kotlinx.coroutines.flow.MutableStateFlow
import java.net.Socket

class MasyncApp : Application() {
    companion object {
        lateinit var identity: DeviceIdentity
        lateinit var instance: MasyncApp
        val session = MutableStateFlow<Session?>(null)
    }

    override fun onCreate() {
        super.onCreate()
        identity = DeviceIdentity(this)
        instance = this
    }
}

class Session(val channel: SecureChannel, val socket: Socket) {
    val peerDeviceId: String get() = channel.peerDeviceId
}