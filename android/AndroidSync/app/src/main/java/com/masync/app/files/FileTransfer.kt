package com.masync.app.files

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.util.Base64
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter
import com.masync.app.service.Transfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

object FileTransfer {
    private val chunkSize = 512 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbound = HashMap<String, ArrayList<ByteArray?>>()
    private val outbound = HashMap<String, OutboundState>()

    private data class OutboundState(val uri: Uri, val offer: Envelope, val totalChunks: Int)

    fun send(uri: Uri, mimeOverride: String? = null, displayName: String? = null) {
        scope.launch {
            val cr = MasyncApp.instance.contentResolver
            val size = try { cr.openFileDescriptor(uri, "r")?.statSize ?: 0 } catch (e: Exception) { 0L }
            val name = displayName ?: uri.lastPathSegment?.substringAfterLast('/') ?: UUID.randomUUID().toString()
            var mime = mimeOverride ?: cr.getType(uri)
            if (mime == null) {
                val ext = name.substringAfterLast('.', "").lowercase()
                mime = when (ext) {
                    "png" -> "image/png"
                    "jpg", "jpeg" -> "image/jpeg"
                    "gif" -> "image/gif"
                    "webp" -> "image/webp"
                    "bmp" -> "image/bmp"
                    "pdf" -> "application/pdf"
                    "txt" -> "text/plain"
                    "mp4" -> "video/mp4"
                    "mp3" -> "audio/mpeg"
                    "zip" -> "application/zip"
                    else -> "application/octet-stream"
                }
            }
            val total = maxOf(1, ((size + chunkSize - 1) / chunkSize).toInt())
            val fileId = UUID.randomUUID().toString()
            val p = Payload(fileId = fileId, name = name, mime = mime, sizeBytes = size,
                            chunkSize = chunkSize, totalChunks = total,
                            ts = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX").format(java.util.Date()))
            val env = Envelope.make(Envelope.FILE_OFFER, MasyncApp.identity.deviceId, payload = p)
            outbound[fileId] = OutboundState(uri, env, total)
            DeviceRouter.transfers.value = DeviceRouter.transfers.value + Transfer(id = fileId, kind = "fileOut",
                                                                                   name = name, total = size,
                                                                                   state = "pending")
            DeviceRouter.send(env)
        }
    }

    fun receiveAccept(env: Envelope) {
        val id = env.payload.fileId ?: return
        val st = outbound[id] ?: return
        scope.launch {
            val cr = MasyncApp.instance.contentResolver
            cr.openInputStream(st.uri)?.use { inp ->
                val buf = ByteArray(chunkSize)
                var idx = 0
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    val chunk = if (n == chunkSize) buf else buf.copyOfRange(0, n)
                    val p = Payload(fileId = id, chunkIndex = idx, offset = (idx * chunkSize).toLong(),
                                    dataB64 = Base64.encodeToString(chunk, Base64.NO_WRAP))
                    DeviceRouter.send(Envelope.make(Envelope.FILE_CHUNK, MasyncApp.identity.deviceId, payload = p))
                    idx++
                }
            }
        }
    }

    fun receiveChunk(env: Envelope) {
        val id = env.payload.fileId ?: return
        val idx = env.payload.chunkIndex ?: return
        val b64 = env.payload.dataB64 ?: return
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        val list = inbound.getOrPut(id) { ArrayList() }
        while (list.size <= idx) list.add(null)
        list[idx] = bytes
        val p = Payload(fileId = id, chunkIndex = idx)
        DeviceRouter.send(Envelope.make(Envelope.FILE_ACK, MasyncApp.identity.deviceId, payload = p))
        if (list.size == env.payload.totalChunks && list.all { it != null }) {
            assemble(id, env)
        }
    }

    private fun assemble(id: String, offerEnv: Envelope) {
        scope.launch {
            val pieces = inbound[id] ?: return@launch
            val dl = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), offerEnv.payload.name ?: id)
            FileOutputStream(dl).use { out -> pieces.forEach { out.write(it!!) } }
            val md = MessageDigest.getInstance("SHA-256").let { it.update(dl.readBytes()); it.digest() }
            val shaB64 = Base64.encodeToString(md, Base64.NO_WRAP)
            val p = Payload(fileId = id, ok = true, sha256B64 = shaB64)
            DeviceRouter.send(Envelope.make(Envelope.FILE_DONE, MasyncApp.identity.deviceId, payload = p))
            inbound.remove(id)
        }
    }

    fun receiveAck(env: Envelope) {
        val id = env.payload.fileId ?: return
        val st = outbound[id] ?: return
        // v1 simple: count acks; when all in, send FileDone with local hash.
        scope.launch { /* bookkeeping only */ }
    }

    fun receiveOffer(env: Envelope) {
        scope.launch {
            val id = env.payload.fileId ?: return@launch
            inbound[id] = ArrayList()
            DeviceRouter.transfers.value = DeviceRouter.transfers.value +
                Transfer(id = id, kind = "fileIn", name = env.payload.name ?: id, total = env.payload.sizeBytes ?: 0,
                         state = "accepting")
            val p = Payload(fileId = id, accept = true)
            DeviceRouter.send(Envelope.make(Envelope.FILE_ACCEPT, MasyncApp.identity.deviceId, payload = p))
        }
    }

    fun receiveDone(env: Envelope) {
        val id = env.payload.fileId ?: return
        inbound.remove(id); outbound.remove(id)
        DeviceRouter.transfers.value = DeviceRouter.transfers.value.map {
            if (it.id == id) it.copy(state = if (env.payload.ok == true) "done" else "failed") else it
        }
    }
}