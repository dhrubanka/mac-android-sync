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
import com.masync.app.R
import com.masync.app.Session
import com.masync.app.calls.CallStateMonitor
import com.masync.app.codec.Envelope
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
import kotlinx.coroutines.isActive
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
    private val foundService = MutableStateFlow<Pair<String, Int>?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nsd: NsdDiscover? = null
    private var loopJob: Job? = null
    private var pingJob: Job? = null
    private var multicastLock: MulticastLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val heartbeatIntervalMs = 15_000L
    private val heartbeatTimeoutMs = 45_000L

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "ConnectionService.onCreate")
        PairingStore.init(this)
        ensureChannel(this)
        startForeground(NOTIF_ID, buildNotification("MacSync running"))
        acquireMulticastLock()
        acquireWakeLock()
        CallStateMonitor.start(this)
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
        pingJob?.cancel()
        loopJob = scope.launch {
            while (isActive) {
                val target = manualHost?.let { it to manualPort }
                    ?: PairingStore.pairedMacHost?.let { it to PairingStore.pairedMacPort }
                    ?: foundService.value

                if (target != null) {
                    phase.value = Phase.CONNECTING
                    connectionState.value = "Connecting to ${target.first}:${target.second}…"
                    try {
                        connectOnce(target.first, target.second)
                    } catch (e: Exception) {
                        Log.e(TAG, "Connection lost: $e")
                        connectionState.value = "Disconnected: ${e.message?.take(40)}"
                        DeviceRouter.pairingState.value = "Connection lost"
                    }
                    phase.value = Phase.DISCONNECTED
                    MasyncApp.session.value = null
                    delay(3000)
                    continue
                }

                if (nsd == null) {
                    phase.value = Phase.SEARCHING
                    connectionState.value = "Searching for Mac…"
                    Log.i(TAG, "Starting mDNS discovery for _masync._tcp")
                    val discover = NsdDiscover(this@ConnectionService).also { nsd = it }
                    discover.browse { name, host, port ->
                        Log.i(TAG, "mDNS found: $name at $host:$port")
                        connectionState.value = "Found Mac: $name"
                        foundService.value = host to port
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

        // Reset heartbeat baseline for this session.
        DeviceRouter.lastPongAt.set(System.currentTimeMillis())

        pingJob = launch {
            while (isActive) {
                delay(heartbeatIntervalMs)
                val session = MasyncApp.session.value
                if (session == null || session.socket.isClosed) break
                val elapsed = System.currentTimeMillis() - DeviceRouter.lastPongAt.get()
                if (elapsed > heartbeatTimeoutMs) {
                    Log.w(TAG, "Heartbeat timeout, closing socket")
                    session.socket.close()
                    break
                }
                try {
                    ch.send(Envelope.make(Envelope.PING, MasyncApp.identity.deviceId))
                    Log.d(TAG, "heartbeat ping sent")
                } catch (e: Exception) {
                    Log.w(TAG, "Heartbeat ping failed: $e")
                    session.socket.close()
                    break
                }
            }
        }

        inboundLoop(ch)
        Log.i(TAG, "connectOnce: inboundLoop ended")
        pingJob?.cancel()
        MasyncApp.session.value?.socket?.close()
        MasyncApp.session.value = null
        phase.value = Phase.DISCONNECTED
        connectionState.value = "Disconnected"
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
                MasyncApp.session.value?.socket?.close()
                pingJob?.cancel(); loopJob?.cancel()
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
        CallStateMonitor.stop(this)
        MasyncApp.session.value?.socket?.close()
        pingJob?.cancel()
        wakeLock?.release(); multicastLock?.release()
        nsd?.stop(); loopJob?.cancel(); scope.cancel()
        super.onDestroy()
    }
}