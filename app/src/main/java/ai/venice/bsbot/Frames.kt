package ai.venice.bsbot

import java.io.ByteArrayOutputStream

class Splitter {
    private val buf = ByteArrayOutputStream()

    fun push(chunk: ByteArray, onPacket: (type: Int, version: Int, payload: ByteArray) -> Unit) {
        buf.write(chunk)
        while (true) {
            val a = buf.toByteArray()
            if (a.size < 7) return
            val len = ((a[2].toInt() and 0xFF) shl 16) or ((a[3].toInt() and 0xFF) shl 8) or (a[4].toInt() and 0xFF)
            if (a.size < 7 + len) return
            val type = ((a[0].toInt() and 0xFF) shl 8) or (a[1].toInt() and 0xFF)
            val version = ((a[5].toInt() and 0xFF) shl 8) or (a[6].toInt() and 0xFF)
            val payload = a.copyOfRange(7, 7 + len)
            buf.reset()
            buf.write(a, 7 + len, a.size - 7 - len)
            onPacket(type, version, payload)
        }
    }
}

fun frame(type: Int, version: Int, payload: ByteArray): ByteArray {
    val h = ByteArray(7)
    h[0] = (type ushr 8).toByte(); h[1] = type.toByte()
    h[2] = (payload.size ushr 16).toByte(); h[3] = (payload.size ushr 8).toByte(); h[4] = payload.size.toByte()
    h[5] = (version ushr 8).toByte(); h[6] = version.toByte()
    return h + payload
}
