package ai.venice.bsbot

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.widget.Toast
import java.io.File
import java.util.zip.ZipFile

object InstallHelper {
    const val PKG = "com.supercell.brawlstars"

    fun install(ctx: Context, uri: Uri) {
        try {
            val tmp = File(ctx.cacheDir, "game.bin")
            ctx.contentResolver.openInputStream(uri)!!.use { i ->
                tmp.outputStream().use { o -> i.copyTo(o) }
            }

            val parts = mutableListOf<File>()
            val isZip = runCatching {
                ZipFile(tmp).use { z -> z.entries().toList().any { it.name.endsWith(".apk") } }
            }.getOrDefault(false)

            if (isZip) {
                val dir = File(ctx.cacheDir, "splits").apply { deleteRecursively(); mkdirs() }
                ZipFile(tmp).use { z ->
                    var i = 0
                    for (e in z.entries()) {
                        if (!e.name.endsWith(".apk")) continue
                        val f = File(dir, (i++).toString().padStart(2, '0') + ".apk")
                        z.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it) } }
                        parts.add(f)
                    }
                }
            } else {
                parts.add(tmp)
            }
            if (parts.isEmpty()) { toast(ctx, "В файле нет APK"); return }

            val pi = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(PKG)
            val id = pi.createSession(params)

            pi.openSession(id).use { s ->
                parts.forEachIndexed { idx, f ->
                    val name = if (idx == 0) "base.apk" else "split_$idx.apk"
                    s.openWrite(name, 0, f.length()).use { out ->
                        f.inputStream().use { it.copyTo(out) }
                        s.fsync(out)
                    }
                }
                val cb = PendingIntent.getBroadcast(
                    ctx, id,
                    Intent(ctx, InstallReceiver::class.java).setPackage(ctx.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                s.commit(cb.intentSender)
            }
        } catch (e: Exception) {
            toast(ctx, "Ошибка установки: ${e.message}")
        }
    }

    private fun toast(ctx: Context, m: String) =
        Toast.makeText(ctx, m, Toast.LENGTH_LONG).show()
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val ok = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) ==
                PackageInstaller.STATUS_SUCCESS
        val msg = if (ok) "Игра установлена" else
            "Не установилось: " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
    }
}
