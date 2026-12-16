package ai.venice.bsbot

import android.content.Context
import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.Box
import com.goterl.lazysodium.utils.Key
import com.goterl.lazysodium.utils.KeyPair
import java.security.SecureRandom

object Crypto {
    val sodium = LazySodiumAndroid(SodiumAndroid())
    val rnd = SecureRandom()

    // Ключ сервера. Приходит из GameKey.kt, который заполняет workflow по дампу libg.so.
    val GAME_PUB: ByteArray by lazy { hex(GameKey.HEX) }

    @Volatile private var deviceKp: KeyPair? = null
    @Volatile private var app: Context? = null

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    fun ByteArray.hx() = joinToString("") { "%02x".format(it) }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        device(app)
    }

    // Контекст берём сами, чтобы не зависеть от того, кто вызвал.
    private val ctxOrNull: Context?
        get() = app ?: runCatching {
            Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()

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

    fun keypair(): KeyPair = sodium.cryptoBoxKeypair()

    // Ключ устройства: один на всё время, хранится в prefs.
    // Без этого каждое «Мой ключ для патча» давало новую пару и пропатченная игра не пускала.
    fun device(ctx: Context? = null): KeyPair {
        deviceKp?.let { return it }
        val c = ctx ?: ctxOrNull
        if (c != null) {
            val p = c.getSharedPreferences("keys", 0)
            val sk = p.getString("sk", null)
            val pk = p.getString("pk", null)
            if (sk != null && pk != null) {
                val kp = KeyPair(Key.fromBytes(hex(pk)), Key.fromBytes(hex(sk)))
                deviceKp = kp
                return kp
            }
            val kp = keypair()
            p.edit().putString("sk", kp.secretKey.asBytes.hx())
                .putString("pk", kp.publicKey.asBytes.hx()).apply()
            deviceKp = kp
            return kp
        }
        return keypair()
    }

    fun cryptoBoxBeforeNm(pubKey: ByteArray, secKey: ByteArray): ByteArray {
        val k = ByteArray(32)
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
