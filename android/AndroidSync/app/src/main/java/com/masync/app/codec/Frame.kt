package com.masync.app.codec

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Length-prefixed framing: 4-byte BE length + body. Body is opaque bytes
 * (either a JSON envelope, an AES-GCM sealed combined blob, or a JSON handshake hello).
 */
object Frame {
    const val MAX_FRAME = 16 * 1024 * 1024

    @Throws(IOException::class)
    fun write(out: DataOutputStream, body: ByteArray) {
        require(body.size <= MAX_FRAME) { "frame too large: ${body.size}" }
        out.writeInt(body.size)
        out.write(body)
        out.flush()
    }

    @Throws(IOException::class)
    fun read(inp: DataInputStream): ByteArray? {
        val len = inp.readInt()
        if (len <= 0 || len > MAX_FRAME) throw IOException("invalid frame length $len")
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val r = inp.read(buf, read, len - read)
            if (r < 0) return null // EOF mid-frame
            read += r
        }
        return buf
    }
}