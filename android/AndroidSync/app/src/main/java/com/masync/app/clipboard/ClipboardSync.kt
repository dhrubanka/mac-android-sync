package com.masync.app.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Base64
import com.masync.app.MasyncApp
import com.masync.app.codec.Envelope
import com.masync.app.codec.Payload
import com.masync.app.service.DeviceRouter
import com.masync.app.service.PairingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

object ClipboardSync : ClipboardManager.OnPrimaryClipChangedListener {
    private var cm: ClipboardManager? = null
    private var suppressCount: Int? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(context: Context) {
        cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm?.addPrimaryClipChangedListener(this)
    }

    override fun onPrimaryClipChanged() {
        val cur = cm?.primaryClipDescription?.hashCode() ?: return
        if (suppressCount != null && cur == suppressCount) { suppressCount = null; return }
        broadcastNow(cur)
    }

    fun broadcastNow(descriptionHash: Int = -1) {
        if (!PairingStore.isPaired) return
        scope.launch {
            val cm = cm ?: return@launch
            if (!cm.hasPrimaryClip()) return@launch
            val item = cm.primaryClip?.getItemAt(0) ?: return@launch
            val p = Payload(originDeviceId = MasyncApp.identity.deviceId,
                            ts = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX").format(java.util.Date()))
            val txt = item.text?.toString()
            if (txt != null) {
                p.kind = "text"; p.text = txt
            } else if (item.uri != null && cm.primaryClipDescription?.hasMimeType("image/*") == true) {
                p.kind = "image"
                p.imageB64 = Base64.encodeToString(readUri(item.uri!!), Base64.NO_WRAP)
            } else if (item.uri != null) {
                p.kind = "fileRef"
                val cr = MasyncApp.instance.contentResolver
                var displayName: String? = null
                var mimeType: String? = null
                try {
                    cr.query(item.uri!!, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                        }
                    }
                } catch (e: Exception) { /* ignore */ }
                try { mimeType = cr.getType(item.uri!!) } catch (e: Exception) { /* ignore */ }
                p.fileRef = com.masync.app.codec.FileRef(
                    name = displayName ?: item.uri?.lastPathSegment ?: UUID.randomUUID().toString(),
                    mime = mimeType ?: cm.primaryClipDescription?.getMimeType(0) ?: "application/octet-stream",
                    sizeBytes = 0, uri = item.uri.toString()
                )
            } else {
                Unit
            }
            if (p.kind != null) {
                DeviceRouter.send(Envelope.make(Envelope.CLIPBOARD_SYNC, MasyncApp.identity.deviceId, payload = p))
            }
        }
    }

    fun receive(env: Envelope) {
        val cm = cm ?: return
        val kind = env.payload.kind ?: return
        scope.launch(Dispatchers.Main) {
            when (kind) {
                "text" -> {
                    val clip = ClipData.newPlainText("MacSync", env.payload.text ?: "")
                    cm.setPrimaryClip(clip)
                }
                "image" -> {
                    val data = env.payload.imageB64?.let { Base64.decode(it, Base64.NO_WRAP) }
                    if (data == null) return@launch
                    val tmp = java.io.File.createTempFile("masync_clip", ".png", MasyncApp.instance.cacheDir).apply { writeBytes(data) }
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        MasyncApp.instance, "com.masync.app.fileprovider", tmp)
                    val clip = ClipData.newUri(MasyncApp.instance.contentResolver, "MacSync image", uri)
                    cm.setPrimaryClip(clip)
                }
                "fileRef" -> { /* lazy upload; v1 just records the name */ }
                else -> {}
            }
            suppressCount = cm.primaryClipDescription?.hashCode()
        }
    }

    private fun readUri(uri: android.net.Uri): ByteArray {
        val cr = MasyncApp.instance.contentResolver
        cr.openInputStream(uri)?.use { return it.readBytes() }
        return ByteArray(0)
    }
}