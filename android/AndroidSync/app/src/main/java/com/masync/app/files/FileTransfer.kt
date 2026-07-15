package com.masync.app.files

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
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
import java.util.UUID

object FileTransfer {
    private val chunkSize = 512 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbound = HashMap<String, InboundState>()
    private val outbound = HashMap<String, OutboundState>()

    private data class InboundState(val offer: Envelope, val chunks: ArrayList<ByteArray?>)
    private data class OutboundState(val uri: Uri, val offer: Envelope, val totalChunks: Int)

    private fun queryDisplayName(cr: ContentResolver, uri: Uri): String? {
        return try {
            cr.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (e: Exception) { null }
    }

    fun send(uri: Uri, mimeOverride: String? = null, displayName: String? = null) {
        scope.launch {
            val cr = MasyncApp.instance.contentResolver
            val size = try { cr.openFileDescriptor(uri, "r")?.statSize ?: 0 } catch (e: Exception) { 0L }
            val name = displayName ?: queryDisplayName(cr, uri)
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.contains('.') }
                ?: UUID.randomUUID().toString()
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
        val state = inbound.getOrPut(id) { InboundState(env, ArrayList()) }
        val list = state.chunks
        while (list.size <= idx) list.add(null)
        list[idx] = bytes
        val p = Payload(fileId = id, chunkIndex = idx)
        DeviceRouter.send(Envelope.make(Envelope.FILE_ACK, MasyncApp.identity.deviceId, payload = p))
        val totalChunks = state.offer.payload.totalChunks ?: return
        if (list.size >= totalChunks && list.all { it != null }) {
            assemble(id, state.offer)
        }
    }

    private fun assemble(id: String, offerEnv: Envelope) {
        scope.launch {
            val state = inbound[id] ?: return@launch
            val pieces = state.chunks
            val name = offerEnv.payload.name ?: id
            val mime = offerEnv.payload.mime ?: "application/octet-stream"
            val cr = MasyncApp.instance.contentResolver

            var saved = false
            var localUri: String? = null
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        cr.openOutputStream(uri)?.use { out ->
                            pieces.forEach { out.write(it!!) }
                        }
                        saved = true
                        localUri = uri.toString()
                    }
                } else {
                    val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val dl = File(dlDir, name)
                    FileOutputStream(dl).use { out -> pieces.forEach { out.write(it!!) } }
                    saved = true
                    localUri = dl.absolutePath
                }
            } catch (e: Exception) {
                android.util.Log.e("masync", "File save failed", e)
            }

            val p = Payload(fileId = id, ok = saved, sha256B64 = "")
            DeviceRouter.send(Envelope.make(Envelope.FILE_DONE, MasyncApp.identity.deviceId, payload = p))
            DeviceRouter.transfers.value = DeviceRouter.transfers.value.map {
                if (it.id == id) it.copy(state = if (saved) "done" else "failed", localPath = localUri) else it
            }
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
            inbound[id] = InboundState(offer = env, chunks = ArrayList())
            DeviceRouter.transfers.value = DeviceRouter.transfers.value +
                Transfer(id = id, kind = "fileIn", name = env.payload.name ?: id, total = env.payload.sizeBytes ?: 0,
                         state = "accepting")
            val p = Payload(fileId = id, accept = true)
            DeviceRouter.send(Envelope.make(Envelope.FILE_ACCEPT, MasyncApp.identity.deviceId, payload = p))
        }
    }

    fun receiveDone(env: Envelope) {
        val id = env.payload.fileId ?: return
        outbound.remove(id)
        // Only update state if assembly hasn't already done so; inbound cleanup is handled by assemble().
        DeviceRouter.transfers.value = DeviceRouter.transfers.value.map {
            if (it.id == id && it.state != "done") {
                it.copy(state = if (env.payload.ok == true) "done" else "failed")
            } else it
        }
    }
}