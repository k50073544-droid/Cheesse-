package ai.venice.bsbot

import com.goterl.lazysodium.utils.KeyPair
import java.net.*
import kotlin.concurrent.thread

fun resolveDirect(host: String): InetAddress {
    val q = byteArrayOf(0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0, host.length.toByte()) +
            host.toByteArray() + byteArrayOf(0, 0, 1, 0, 1)
    DatagramSocket().use { s ->
        s.soTimeout = 3000
        s.send(DatagramPacket(q, q.size, InetAddress.getByName("8.8.8.8"), 53))
        val buf = ByteArray(512)
        val p = DatagramPacket(buf, buf.size)
        s.receive(p)
        var i = 12
        while (buf[i].toInt() != 0) i += buf[i].toInt() + 1
        i += 5
        while (i < p.length - 15) {
            if (buf[i].toInt() and 0xC0 == 0xC0) i += 2 else {
                while (buf[i].toInt() != 0) i += buf[i].toInt() + 1
                i++
            }
            val type = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            val rdlen = ((buf[i + 8].toInt() and 0xFF) shl 8) or (buf[i + 9].toInt() and 0xFF)
            if (type == 1 && rdlen == 4) return InetAddress.getByAddress(buf.copyOfRange(i + 10, i + 14))
            i += 10 + rdlen
        }
    }
    return InetAddress.getByName(host)
}

class Side {
    // device() без аргумента берёт сохранённую пару через контекст приложения,
    // поэтому ключ здесь всегда тот же, что показан в «Мой ключ для патча».
    val kp: KeyPair = Crypto.device()
    val pub: ByteArray = kp.publicKey.asBytes
    var key: ByteArray? = null
    var nonce: ByteArray? = null
    var clientNonce: ByteArray? = null
    var clientPub: ByteArray? = null
    var sessionKey: ByteArray = ByteArray(24)
}

object ProxyServer {
    const val HOST = "game.brawlstarsgame.com"
    const val PORT = 9339
    @Volatile var running = false
    @Volatile var onEvent: ((String, Int, ByteArray) -> Unit)? = null
    @Volatile var dump: ((Int, String, ByteArray) -> Unit)? = null
    private var server: ServerSocket? = null

    fun start() {
        if (running) return
        Crypto.device()   // прогреть ключ до первого коннекта
        running = true
        runCatching {
            server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("127.0.0.1", PORT))
            }
        }
        thread {
            while (running) {
                val c = try { server?.accept() } catch (e: Exception) { break } ?: break
                thread { handle(c) }
            }
        }
    }

    fun stop() { running = false; runCatching { server?.close() } }

    private fun frame(t: Int, v: Int, payload: ByteArray): ByteArray {
        val header = byteArrayOf(
            ((payload.size + 7) ushr 8).toByte(),
            (payload.size + 7).toByte(),
            (t ushr 8).toByte(), t.toByte(),
            (v ushr 8).toByte(), v.toByte(),
            0, 0
        )
        return header + payload
    }

    private fun handle(client: Socket) {
        val cs = Side(); val ss = Side()
        val csSplit = Splitter(); val ssSplit = Splitter()
        var loggedIn = false
        val srv = Socket()
        runCatching { srv.connect(InetSocketAddress(resolveDirect(HOST), PORT), 5000) }
        val cin = client.getInputStream(); val cout = client.getOutputStream()
        val sin = srv.getInputStream(); val sout = srv.getOutputStream()

        thread {
            val b = ByteArray(16384)
            try {
                while (true) {
                    val n = sin.read(b); if (n < 0) break
                    ssSplit.push(b.copyOf(n)) { t, v, p ->
                        if (t == 20100) {
                            ss.sessionKey = p.copyOfRange(4, 28)
                            val sk = ByteArray(24).also { Crypto.rnd.nextBytes(it) }
                            cout.write(frame(20100, v, ByteArray(4) + sk)); cout.flush()
                            return@push
                        }
                        if (t == 20104 && ss.key != null) {
                            val inner = Crypto.cryptoBoxOpenAfterNm(
                                p, Crypto.nonce(ss.clientNonce!!, ss.pub, Crypto.GAME_PUB), ss.key!!
                            ) ?: return@push
                            ss.key = inner.copyOfRange(24, 56)
                            ss.nonce = inner.copyOfRange(0, 24)
                            val n3 = Crypto.nonce(cs.clientNonce!!, cs.clientPub!!, cs.pub)
                            val newNonce = ByteArray(24).also { Crypto.rnd.nextBytes(it) }
                            val nk = ByteArray(32).also { Crypto.rnd.nextBytes(it) }
                            val body = Crypto.cryptoBoxAfterNm(
                                newNonce + nk + inner.copyOfRange(56, inner.size), n3, cs.key!!
                            )
                            cs.key = nk; cs.nonce = newNonce
                            cout.write(frame(20104, v, body)); cout.flush()
                            loggedIn = true
                            dump?.invoke(t, "S", inner.copyOfRange(56, inner.size))
                            return@push
                        }
                        if (!loggedIn) { cout.write(frame(t, v, p)); cout.flush(); return@push }
                        ss.nonce = Crypto.inc(ss.nonce!!)
                        val plain = Crypto.cryptoBoxOpenAfterNm(p, ss.nonce!!, ss.key!!) ?: return@push
                        cs.nonce = Crypto.inc(cs.nonce!!)
                        cout.write(frame(t, v, Crypto.cryptoBoxAfterNm(plain, cs.nonce!!, cs.key!!)))
                        cout.flush()
                        onEvent?.invoke("S", t, plain); dump?.invoke(t, "S", plain)
                    }
                }
            } catch (e: Exception) { }
            runCatching { client.close(); srv.close() }
        }

        thread {
            val b = ByteArray(16384)
            try {
                while (true) {
                    val n = cin.read(b); if (n < 0) break
                    csSplit.push(b.copyOf(n)) { t, v, p ->
                        if (t == 10100) { sout.write(frame(10100, v, p)); sout.flush(); return@push }
                        if (t == 10101) {
                            cs.clientPub = p.copyOfRange(0, 32)
                            cs.key = Crypto.cryptoBoxBeforeNm(cs.clientPub!!, cs.kp.secretKey.asBytes)
                            val inner = Crypto.cryptoBoxOpenAfterNm(
                                p.copyOfRange(32, p.size), Crypto.nonce(cs.clientPub!!, cs.pub), cs.key!!
                            ) ?: return@push
                            cs.clientNonce = inner.copyOfRange(24, 48)
                            val login = inner.copyOfRange(48, inner.size)
                            ss.clientNonce = ByteArray(24).also { Crypto.rnd.nextBytes(it) }
                            val out = ss.pub + Crypto.cryptoBoxAfterNm(
                                ss.sessionKey + ss.clientNonce!! + login,
                                Crypto.nonce(ss.pub, Crypto.GAME_PUB), ss.key!!
                            )
                            sout.write(frame(10101, v, out)); sout.flush()
                            dump?.invoke(t, "C", login)
                            return@push
                        }
                        if (!loggedIn) { sout.write(frame(t, v, p)); sout.flush(); return@push }
                        cs.nonce = Crypto.inc(cs.nonce!!)
                        val plain = Crypto.cryptoBoxOpenAfterNm(p, cs.nonce!!, cs.key!!) ?: return@push
                        ss.nonce = Crypto.inc(ss.nonce!!)
                        sout.write(frame(t, v, Crypto.cryptoBoxAfterNm(plain, ss.nonce!!, ss.key!!)))
                        sout.flush()
                        onEvent?.invoke("C", t, plain); dump?.invoke(t, "C", plain)
                    }
                }
            } catch (e: Exception) { }
            runCatching { client.close(); srv.close() }
        }
    }
}
