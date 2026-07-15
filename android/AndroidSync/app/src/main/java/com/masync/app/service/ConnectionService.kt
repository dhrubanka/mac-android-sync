package com.masync.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.masync.app.MasyncApp
import com.masync.app.Session
import com.masync.app.R
import com.masync.app.discovery.NsdDiscover
import com.masync.app.security.SecureChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import android.net.wifi.WifiManager.MulticastLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

class ConnectionService : Service() {
    companion object {
        const val TAG = "masync"
        const val CHANNEL = "masync.connection"
        const val NOTIF_ID = 0xA1
        const val ACTION_STOP = "com.masync.STOP"
        const val ACTION_CONNECT = "com.masync.CONNECT"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"

        val connectionState = MutableStateFlow("Idle")
        var manualHost: String? = null
        var manualPort: Int = 47191
    }

    enum class Phase { DISCONNECTED, SEARCHING, CONNECTING, CONNECTED, PAIRED }

    val phase = MutableStateFlow(Phase.DISCONNECTED)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nsd: NsdDiscover? = null
    private var loopJob: Job? = null
    private var multicastLock: MulticastLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "ConnectionService.onCreate")
        PairingStore.init(this)
        ensureChannel(this)
        startForeground(NOTIF_ID, buildNotification("MacSync running"))
        acquireMulticastLock()
        acquireWakeLock()
        discoveryAndConnect()
    }

    private fun acquireMulticastLock() {
        try {
            val wifi = getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("masync").apply {
                setReferenceCounted(false); acquire()
            }
            Log.i(TAG, "MulticastLock acquired")
        } catch (e: Exception) { Log.e(TAG, "MulticastLock failed: $e") }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "masync:connection").apply {
                setReferenceCounted(false); acquire()
            }
            Log.i(TAG, "WakeLock acquired")
        } catch (e: Exception) { Log.e(TAG, "WakeLock failed: $e") }
    }

    private fun discoveryAndConnect() {
        loopJob?.cancel()
        loopJob = scope.launch {
            // 1. If we have a stored paired host, try that first (auto-reconnect).
            val storedHost = PairingStore.pairedMacHost
            val storedPort = PairingStore.pairedMacPort
            if (storedHost != null) {
                phase.value = Phase.CONNECTING
                connectionState.value = "Reconnecting to $storedHost…"
                Log.i(TAG, "Auto-reconnecting to stored host: $storedHost:$storedPort")
                try {
                    connectOnce(storedHost, storedPort)
                    return@launch
                } catch (e: Exception) {
                    Log.w(TAG, "Auto-reconnect to $storedHost failed: $e — falling back to mDNS")
                }
            }

            // 2. Fall back to mDNS discovery.
            phase.value = Phase.SEARCHING
            connectionState.value = "Searching for Mac…"
            Log.i(TAG, "Starting mDNS discovery for _masync._tcp")
            val discover = NsdDiscover(this@ConnectionService).also { nsd = it }
            val found = MutableStateFlow<Pair<String, Int>?>(null)
            discover.browse { name, host, port ->
                Log.i(TAG, "mDNS found: $name at $host:$port")
                connectionState.value = "Found Mac: $name"
                found.value = host to port
            }

            var attempts = 0
            while (true) {
                val target = manualHost?.let { it to manualPort } ?: found.value
                if (target != null) {
                    phase.value = Phase.CONNECTING
                    connectionState.value = "Connecting to ${target.first}:${target.second}"
                    try {
                        connectOnce(target.first, target.second)
                        return@launch
                    } catch (e: Exception) {
                        Log.e(TAG, "Connection failed: $e")
                        connectionState.value = "Connection failed: ${e.message}"
                        phase.value = Phase.SEARCHING
                    }
                } else {
                    attempts++
                    if (attempts % 5 == 0) {
                        Log.w(TAG, "No Mac found via mDNS ($attempts retries)")
                        connectionState.value = "Searching for Mac…"
                    }
                }
                delay(2000)
            }
        }
    }

    private suspend fun connectOnce(host: String, port: Int): Unit = withContext(Dispatchers.IO) {
        Log.i(TAG, "connectOnce: TCP to $host:$port")
        val sock = Socket()
        sock.connect(InetSocketAddress(host, port), 5000)
        sock.tcpNoDelay = true
        Log.i(TAG, "connectOnce: TCP connected, starting handshake")

        val ch = SecureChannel(
            MasyncApp.identity,
            DataInputStream(sock.getInputStream()),
            DataOutputStream(sock.getOutputStream())
        )
        ch.handshake()
        Log.i(TAG, "connectOnce: handshake complete, peer=${ch.peerDeviceId.take(12)}")
        MasyncApp.session.value = Session(ch, sock)

        // Store host for auto-reconnect next time.
        PairingStore.pairedMacHost = host
        PairingStore.pairedMacPort = port

        // Check if this peer is already paired.
        val pairedId = PairingStore.pairedMacDeviceId
        if (pairedId != null && ch.peerDeviceId == pairedId && PairingStore.isPaired) {
            phase.value = Phase.PAIRED
            connectionState.value = "Connected to Mac"
            DeviceRouter.pairingState.value = "Paired with Mac ✓"
            Log.i(TAG, "Already paired with this Mac — skipping PIN")
        } else {
            phase.value = Phase.CONNECTED
            connectionState.value = "Connected — waiting for pairing"
            DeviceRouter.pairingState.value = "Enter PIN shown on Mac"
        }

        inboundLoop(ch)
        Log.i(TAG, "connectOnce: disconnected")
        MasyncApp.session.value = null
        phase.value = Phase.DISCONNECTED
        connectionState.value = "Disconnected"
        Unit
    }

    private suspend fun inboundLoop(ch: SecureChannel) {
        while (true) {
            val env = ch.readOne() ?: break
            Log.d(TAG, "recv: ${env.type} from ${env.deviceId.take(8)}")
            DeviceRouter.handle(env)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val host = intent.getStringExtra(EXTRA_HOST)
                val port = intent.getIntExtra(EXTRA_PORT, 47191)
                if (host != null) {
                    if (MasyncApp.session.value != null) {
                        Log.i(TAG, "Manual connect ignored — session already alive")
                    } else {
                        manualHost = host; manualPort = port
                        Log.i(TAG, "Manual connect: $host:$port")
                        discoveryAndConnect()
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel(c: Context) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "MacSync", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun buildNotification(text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setContentTitle("MacSync").setContentText(text)
        .setSmallIcon(R.mipmap.ic_launcher).setOngoing(true).build()

    override fun onDestroy() {
        Log.i(TAG, "ConnectionService.onDestroy")
        wakeLock?.release(); multicastLock?.release()
        nsd?.stop(); loopJob?.cancel(); scope.cancel()
        super.onDestroy()
    }
}