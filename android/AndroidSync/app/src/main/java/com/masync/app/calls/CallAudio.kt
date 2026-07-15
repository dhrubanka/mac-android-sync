package com.masync.app.calls

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import com.masync.app.MasyncApp
import com.masync.app.service.PairingStore
import kotlinx.coroutines.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket

/**
 * Streams call audio between Android and Mac over a secondary TCP socket.
 *
 * Audio format: 16 kHz, mono, 16-bit signed PCM, length-prefixed with 4 bytes BE.
 *
 * Direction 1 (Android → Mac): Captures call audio (downlink = caller's voice)
 *   via AudioRecord and sends to Mac.
 *
 * Direction 2 (Mac → Android): Receives Mac mic PCM and plays via AudioTrack
 *   with USAGE_VOICE_COMMUNICATION, which mixes into the call's uplink when
 *   the phone is in MODE_IN_CALL.
 */
object CallAudio {
    private const val SAMPLE_RATE = 16000
    private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
    private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
    private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    private const val TAG = "masync"

    private var job: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var audioManager: AudioManager? = null
    private var prevMode = AudioManager.MODE_NORMAL
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(macPort: Int) {
        val host = PairingStore.pairedMacHost
        if (host.isNullOrBlank()) {
            Log.e(TAG, "CallAudio: no paired Mac host")
            return
        }
        if (job != null) {
            Log.w(TAG, "CallAudio: already running")
            return
        }
        Log.i(TAG, "CallAudio: connecting to $host:$macPort")
        job = scope.launch {
            try {
                val sock = Socket(host, macPort)
                sock.tcpNoDelay = true
                Log.i(TAG, "CallAudio: TCP connected to $host:$macPort")

                audioManager = MasyncApp.instance.getSystemService(
                    android.content.Context.AUDIO_SERVICE
                ) as AudioManager

                // Enter call audio mode so our AudioTrack mixes into the uplink.
                prevMode = audioManager?.mode ?: AudioManager.MODE_NORMAL
                audioManager?.mode = AudioManager.MODE_IN_CALL
                Log.i(TAG, "CallAudio: audio mode set to MODE_IN_CALL (was $prevMode)")

                val out = DataOutputStream(sock.getOutputStream())
                val inp = DataInputStream(sock.getInputStream())
                startAudioTrack()
                startAudioRecord()

                val send = launch { sendLoop(out) }
                val recv = launch { receiveLoop(inp) }
                // Stop everything when EITHER direction fails.
                send.invokeOnCompletion { cause -> if (cause != null) recv.cancel() }
                recv.invokeOnCompletion { cause -> if (cause != null) send.cancel() }
                send.join()
                recv.join()

                Log.i(TAG, "CallAudio: both loops ended")
            } catch (e: Exception) {
                Log.e(TAG, "CallAudio: failed: $e", e)
            } finally {
                stopInternal()
            }
        }
    }

    fun stop() {
        Log.i(TAG, "CallAudio: stop")
        job?.cancel()
        job = null
        stopInternal()
    }

    private fun stopInternal() {
        try { audioRecord?.stop(); audioRecord?.release() } catch (_: Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
        audioRecord = null
        audioTrack = null
        audioManager?.mode = prevMode
        audioManager = null
    }

    /**
     * Try VOICE_CALL first (captures both uplink+downlink), then VOICE_DOWNLINK
     * (only caller audio), then MIC as last resort.
     */
    private fun startAudioRecord() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
        val bufSize = minBuf.coerceAtLeast(SAMPLE_RATE * 2 / 25)

        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_CALL to "VOICE_CALL",
            MediaRecorder.AudioSource.VOICE_DOWNLINK to "VOICE_DOWNLINK",
            MediaRecorder.AudioSource.MIC to "MIC"
        )

        for ((source, name) in sources) {
            try {
                val record = AudioRecord(source, SAMPLE_RATE, CHANNEL_IN, ENCODING, bufSize)
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    audioRecord = record
                    record.startRecording()
                    Log.i(TAG, "CallAudio: AudioRecord started with $name")
                    return
                } else {
                    Log.w(TAG, "CallAudio: $name AudioRecord not initialized (state=${record.state})")
                    record.release()
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "CallAudio: $name permission denied: $e")
            } catch (e: Exception) {
                Log.w(TAG, "CallAudio: $name failed: $e")
            }
        }
        Log.e(TAG, "CallAudio: all AudioRecord sources failed")
    }

    private fun startAudioTrack() {
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
        val bufSize = minBuf.coerceAtLeast(SAMPLE_RATE * 2 / 25)

        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(ENCODING)
                        .setChannelMask(CHANNEL_OUT)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack = track
            track.play()
            Log.i(TAG, "CallAudio: AudioTrack started (play state=${track.playState})")
        } catch (e: Exception) {
            Log.e(TAG, "CallAudio: AudioTrack failed: $e", e)
        }
    }

    private suspend fun sendLoop(out: DataOutputStream) {
        val record = audioRecord ?: run {
            Log.e(TAG, "CallAudio: sendLoop: no AudioRecord")
            return
        }
        val bufSize = SAMPLE_RATE * 2 / 50 // 20ms = 640 bytes
        val buf = ByteArray(bufSize)
        var framesSent = 0
        while (currentCoroutineContext().isActive) {
            val read = record.read(buf, 0, buf.size)
            if (read <= 0) continue
            try {
                out.writeInt(read)
                out.write(buf, 0, read)
                out.flush()
                framesSent++
                if (framesSent % 50 == 0) {
                    Log.d(TAG, "CallAudio: sent $framesSent frames ($read bytes each)")
                }
            } catch (e: Exception) {
                Log.w(TAG, "CallAudio: send error: ${e.message}")
                break
            }
        }
        Log.i(TAG, "CallAudio: sendLoop ended after $framesSent frames")
    }

    private suspend fun receiveLoop(inp: DataInputStream) {
        val track = audioTrack ?: run {
            Log.e(TAG, "CallAudio: receiveLoop: no AudioTrack")
            return
        }
        var framesReceived = 0
        while (currentCoroutineContext().isActive) {
            try {
                val len = inp.readInt()
                if (len <= 0 || len > 64 * 1024) {
                    Log.w(TAG, "CallAudio: invalid frame len=$len")
                    continue
                }
                val frame = ByteArray(len)
                var read = 0
                while (read < len) {
                    val r = inp.read(frame, read, len - read)
                    if (r < 0) {
                        Log.w(TAG, "CallAudio: EOF mid-frame")
                        return
                    }
                    read += r
                }
                track.write(frame, 0, len)
                framesReceived++
                if (framesReceived % 50 == 0) {
                    Log.d(TAG, "CallAudio: received $framesReceived frames ($len bytes each)")
                }
            } catch (e: Exception) {
                Log.w(TAG, "CallAudio: receive error: ${e.message}")
                break
            }
        }
        Log.i(TAG, "CallAudio: receiveLoop ended after $framesReceived frames")
    }
}
