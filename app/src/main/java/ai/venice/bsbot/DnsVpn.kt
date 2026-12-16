package ai.venice.bsbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

class DnsVpn : VpnService() {
    companion object {
        const val HOST = "game.brawlstarsgame.com"
        @Volatile var running = false
    }

    private var fd: ParcelFileDescriptor? = null

    // ответ на A-запрос: game.brawlstarsgame.com -> 127.0.0.1
    private val answer = byteArrayOf(
        0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 0, 0x3C, 0, 4, 127, 0, 0, 1
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_STICKY
        startForeground(7, Notif.build(this, "DNS-режим активен"))
        val p = Builder()
            .addAddress("10.11.12.1", 32)
            .addDnsServer("10.11.12.2")
            .addRoute("10.11.12.2", 32)
            .addDisallowedApplication(packageName)
            .setSession("bsbot-dns")
            .establish()
        if (p == null) { stopSelf(); return START_NOT_STICKY }
        fd = p
        running = true
        thread { loop() }
        return START_STICKY
    }

    private fun loop() {
        val f = fd ?: return
        val input = FileInputStream(f.fileDescriptor)
        val output = FileOutputStream(f.fileDescriptor)
        val buf = ByteArray(4096)
        while (running) {
            val n = try { input.read(buf) } catch (e: Exception) { break }
            if (n <= 0) continue
            val pkt = buf.copyOf(n)
            thread { reply(pkt, output) }
        }
    }

    private fun reply(pkt: ByteArray, out: FileOutputStream) {
        if (pkt.size < 28) return
        val dnsOff = (pkt[0].toInt() and 0x0F) * 4 + 8
        if (dnsOff + 12 > pkt.size) return

        var i = dnsOff + 12
        val sb = StringBuilder()
        while (i < pkt.size && pkt[i].toInt() != 0) {
            val l = pkt[i].toInt() and 0xFF
            if (i + 1 + l > pkt.size) return
            sb.append(String(pkt, i + 1, l))
            i += 1 + l
        }
        if (i + 5 > pkt.size) return
        val qEnd = i + 5
        val qType = ((pkt[i + 1].toInt() and 0xFF) shl 8) or (pkt[i + 2].toInt() and 0xFF)

        val dns: ByteArray = if (sb.toString() == HOST) {
            val hdr = pkt.copyOfRange(dnsOff, dnsOff + 12)
            hdr[2] = 0x81.toByte(); hdr[3] = 0x80.toByte()
            hdr[6] = 0.toByte()
            hdr[7] = if (qType == 1) 1.toByte() else 0.toByte()
            hdr[8] = 0.toByte(); hdr[9] = 0.toByte()
            hdr[10] = 0.toByte(); hdr[11] = 0.toByte()
            // AAAA и прочее отдаём пустым ответом, чтобы игра не ушла по IPv6
            val a = if (qType == 1) answer else ByteArray(0)
            hdr + pkt.copyOfRange(dnsOff + 12, qEnd) + a
        } else {
            forward(pkt, dnsOff, pkt.size - dnsOff) ?: return
        }
        send(pkt, dns, out)
    }

    private fun forward(pkt: ByteArray, off: Int, len: Int): ByteArray? = try {
        DatagramSocket().use { s ->
            s.soTimeout = 3000
            s.send(DatagramPacket(pkt, off, len, InetAddress.getByName("1.1.1.1"), 53))
            val r = ByteArray(1500)
            val rp = DatagramPacket(r, r.size)
            s.receive(rp)
            r.copyOf(rp.length)
        }
    } catch (e: Exception) { null }

    private fun send(req: ByteArray, dns: ByteArray, out: FileOutputStream) {
        val total = 28 + dns.size
        val p = ByteArray(total)
        p[0] = 0x45
        p[2] = (total ushr 8).toByte(); p[3] = total.toByte()
        p[6] = 0x40
        p[8] = 64; p[9] = 17
        // src = адрес DNS-сервера из запроса, dst = отправитель запроса
        System.arraycopy(req, 16, p, 12, 4)
        System.arraycopy(req, 12, p, 16, 4)
        // порты меняем местами
        System.arraycopy(req, 22, p, 20, 2)
        System.arraycopy(req, 20, p, 22, 2)
        val udpLen = 8 + dns.size
        p[24] = (udpLen ushr 8).toByte(); p[25] = udpLen.toByte()
        p[28] = 0; p[29] = 0 // UDP-чексумма не считается, для IPv4 допустимо
        System.arraycopy(dns, 0, p, 28, dns.size)

        var sum = 0
        var k = 0
        while (k < 20) { sum += ((p[k].toInt() and 0xFF) shl 8) or (p[k + 1].toInt() and 0xFF); k += 2 }
        while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        val ck = sum.inv() and 0xFFFF
        p[10] = (ck ushr 8).toByte(); p[11] = ck.toByte()

        runCatching { out.write(p) }
    }

    override fun onRevoke() { stopSelf() }

    override fun onDestroy() {
        running = false
        runCatching { fd?.close() }
        super.onDestroy()
    }
}

object Notif {
    fun build(ctx: Context, text: String): Notification {
        val ch = "bsbot"
        val m = ctx.getSystemService(NotificationManager::class.java)
        if (m.getNotificationChannel(ch) == null)
            m.createNotificationChannel(NotificationChannel(ch, "BS Bot", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(ctx, ch)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("BS Bot").setContentText(text).setOngoing(true).build()
    }
}
