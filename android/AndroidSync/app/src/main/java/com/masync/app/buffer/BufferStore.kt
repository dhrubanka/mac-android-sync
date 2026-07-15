package com.masync.app.buffer

import com.masync.app.codec.BufferEntry
import com.masync.app.codec.Envelope
import java.util.LinkedList

/** v1 in-memory ring buffer (cap 200). TODO Phase 3: Room-backed history + search UI. */
object BufferStore {
    private val entries = LinkedList<BufferEntry>()
    private const val CAP = 200

    fun append(env: Envelope) {
        val e = env.payload.entry ?: return
        synchronized(entries) {
            entries.removeAll { sameContent(it, e) }
            entries.addFirst(e)
            while (entries.size > CAP) entries.removeLast()
        }
    }

    fun snapshot(): List<BufferEntry> = synchronized(entries) { entries.toList() }

    private fun sameContent(a: BufferEntry, b: BufferEntry): Boolean {
        if (a.kind != b.kind) return false
        return when (a.kind) {
            "text" -> a.text == b.text
            "image" -> a.imageB64 == b.imageB64
            "fileRef" -> a.fileRef?.name == b.fileRef?.name && a.fileRef?.sizeBytes == b.fileRef?.sizeBytes
            else -> false
        }
    }
}