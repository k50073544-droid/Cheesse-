package ai.venice.bsbot

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.*
import kotlin.concurrent.thread

class DnsVpn : VpnService() {
    companion object { @Volatile var running = false }
    private var fd: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        startForeground(7, Notif.build(this, "DNS-режим активен"))
        fd = Builder()
            .addAddress("10.11.12.1", 32)
            .addDnsServer("10.11.12.2")
            .addRoute("10.11.12.2", 32)
            .addDisallowedApplication(packageName)
            .setSession("bsbot-dns")
            .establish()
        thread { loop() }
        return START_STICKY
    }

    private fun loop() {
        val input = FileInputStream(fd!!.fileDescriptor)
        val output = FileOutputStream(fd!!.fileDescriptor)
        val buf = ByteArray(4096)
        while (true) {
            val n = try { input.read(buf) } catch (e: Exception) { break }
            if (n <= 0) continue
            val pkt = buf.copyOf(n)
            thread { reply(pkt, output) }
        }
    }

    private fun reply(pkt: ByteArray, out: FileOutputStream) {
        val dnsOff = (pkt[0].toInt() and 0x0F) * 4 + 16
        if (pkt.size < dnsOff + 12) return
        var i = dnsOff + 12
        val sb = StringBuilder()
        while (i < pkt.size && pkt[i].toInt() != 0) { sb.append(pkt[i].toInt().toChar()); i++ }
        val rewrite = sb.toString() == "game.brawlstarsgame.com"
        val answers: ByteArray = if (rewrite) {
            byteArrayOf(
                0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 0, 0x3C, 0, 4, 127, 0, 0, 1
            )
        } else {
            forward(pkt, dnsOff, pkt.size - dnsOff) ?: return
        }
        val qEnd = i + 5
        val header = pkt.copyOfRange(0, dnsOff)
        header[2] = 0x81.toByte(); header[3] = 0x80.toByte()
        header[6] = 0; header[7] = 1
        header[8] = 0; header[9] = 0; header[10] = 0; header[11] = 0
        send(header + pkt.copyOfRange(dnsOff, qEnd) + answers, out)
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

    private fun send(dns: ByteArray, out: FileOutputStream) {
        val total = 28 + dns.size
        val p = ByteArray(total)
        p[0] = 0x45; p[2] = (total ushr 8).toByte(); p[3] = total.toByte()
        p[8] = 64; p[9] = 17
        p[12] = 10; p[13] = 11; p[14] = 12; p[15] = 2
        p[16] = 127; p[17] = 0; p[18] = 0; p[19] = 1
        p[20] = 0x04; p[21] = 0xD2; p[22] = 0; p[23] = 0x35
        val udpLen = 8 + dns.size
        p[24] = (udpLen ushr 8).toByte(); p[25] = udpLen.toByte()
        System.arraycopy(dns, 0, p, 28, dns.size)
        runCatching { out.write(p) }
    }

    override fun onDestroy() { running = false; runCatching { fd?.close() }; super.onDestroy() }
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
