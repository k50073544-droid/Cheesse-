package ai.venice.bsbot

import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.Box
import com.goterl.lazysodium.utils.KeyPair
import java.security.SecureRandom

object Crypto {
    val sodium = LazySodiumAndroid(SodiumAndroid())
    val rnd = SecureRandom()
    val GAME_PUB = hex("5C344B84451436796B735CB62EE38DF813A31798D21294F8C05E0F2B4CA4C047")

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    fun ByteArray.hx() = joinToString("") { "%02x".format(it) }

    fun nonce(vararg parts: ByteArray): ByteArray {
        val out = ByteArray(24)
        val all = parts.reduce { a, b -> a + b }
        sodium.cryptoGenericHash(out, 24, all, all.size.toLong())
        return out
    }

    fun inc(n: ByteArray): ByteArray {
        val b = n.copyOf()
        var v = (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or
                ((b[2].toInt() and 0xFF) shl 16) or ((b[3].toInt() and 0xFF) shl 24)
        v += 2
        b[0] = v.toByte(); b[1] = (v ushr 8).toByte()
        b[2] = (v ushr 16).toByte(); b[3] = (v ushr 24).toByte()
        return b
    }

    // KeyPair из lazysodium уже содержит Key — ByteArray в конструктор не подходит
    fun keypair(): KeyPair = sodium.cryptoBoxKeypair()

    // всё ниже возвращает Boolean (true = успех), а не int
    fun cryptoBoxBeforeNm(pubKey: ByteArray, secKey: ByteArray): ByteArray {
        val k = ByteArray(32) // crypto_box_BEFORENMBYTES
        if (!sodium.cryptoBoxBeforeNm(k, pubKey, secKey))
            throw IllegalStateException("cryptoBoxBeforeNm failed")
        return k
    }

    fun cryptoBoxAfterNm(message: ByteArray, n: ByteArray, k: ByteArray): ByteArray {
        val c = ByteArray(message.size + Box.MACBYTES)
        if (!sodium.cryptoBoxEasyAfterNm(c, message, message.size.toLong(), n, k))
            throw IllegalStateException("cryptoBoxEasyAfterNm failed")
        return c
    }

    fun cryptoBoxOpenAfterNm(cipher: ByteArray, n: ByteArray, k: ByteArray): ByteArray? {
        if (cipher.size < Box.MACBYTES) return null
        val m = ByteArray(cipher.size - Box.MACBYTES)
        return if (sodium.cryptoBoxOpenEasyAfterNm(m, cipher, cipher.size.toLong(), n, k)) m else null
    }
}
