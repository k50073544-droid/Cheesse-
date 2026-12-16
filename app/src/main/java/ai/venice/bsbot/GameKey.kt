package ai.venice.bsbot

object GameKey {
    val HEX: String get() = GeneratedKey.HEX

    fun bytes(): ByteArray =
        ByteArray(HEX.length / 2) { HEX.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
