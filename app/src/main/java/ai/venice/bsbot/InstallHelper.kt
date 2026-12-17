package ai.venice.bsbot

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

/**
 * Установка пропатченной игры.
 * Всё тяжёлое — в отдельном потоке, прогресс уходит в Listener (главный поток).
 * Ошибки собираются целиком (код статуса + сообщение системы + диагностика),
 * пишутся в лог и prefs, чтобы не теряться при перезапуске процесса.
 */
object InstallHelper {
    const val TAG = "bsbot-install"
    private const val PREFS = "install"

    interface Listener {
        fun stage(text: String)
        fun progress(done: Long, total: Long)
        fun handedToSystem()
        fun failed(f: Failure)
    }

    class Failure(
        val title: String,
        val details: String,
        val pkg: String? = null,
        val canUninstall: Boolean = false,
        val fallback: File? = null
    ) : Exception(title)

    private class Cancelled : Exception("отменено")

    fun start(ctx: Context, uri: Uri, l: Listener) {
        val app = ctx.applicationContext
        val cancel = AtomicBoolean(false)
        Canceller.set(cancel)
        val h = Handler(Looper.getMainLooper())
        val ui: (() -> Unit) -> Unit = { block -> h.post { block() } }

        Thread {
            try {
                val src = File(app.filesDir, "incoming.bin")
                val total = querySize(app, uri)
                ui { l.stage("Копирование файла") }
                copy(app, uri, src, total, cancel) { d -> ui { l.progress(d, total) } }

                ui { l.stage("Проверка архива") }
                val plan = plan(app, src, cancel)

                ui { l.stage("Проверки перед установкой") }
                preflight(app, plan, total)

                ui { l.stage("Установка") }
                commit(app, plan, l, ui, cancel)
            } catch (e: Cancelled) {
                ui { l.failed(Failure("Отменено", "Установка прервана пользователем")) }
            } catch (e: Failure) {
                save(app, e)
                ui { l.failed(e) }
            } catch (e: Throwable) {
                val f = Failure("Сбой подготовки установки", describe(e))
                save(app, f)
                ui { l.failed(f) }
            }
        }.apply { name = "bsbot-install" }.start()
    }

    fun cancel() {
        Canceller.get()?.set(true)
    }

    // ---------- подготовка ----------

    private class Plan(val pkg: String, val parts: List<Part>, val obb: List<File>) {
        class Part(val name: String, val file: File)
        fun totalBytes(): Long = parts.sumOf { it.file.length() }
    }

    private fun plan(app: Context, src: File, cancel: AtomicBoolean): Plan {
        val dir = File(app.filesDir, "splits").apply { deleteRecursively(); mkdirs() }
        val obbDir = File(app.filesDir, "obb").apply { deleteRecursively(); mkdirs() }

        val apkEntries = runCatching {
            ZipFile(src).use { z -> z.entries().toList().filter { it.name.lowercase().endsWith(".apk") } }
        }.getOrDefault(emptyList())

        // одиночный APK
        if (apkEntries.isEmpty()) {
            val base = File(dir, "base.apk")
            src.copyTo(base, overwrite = true)
            val info = archiveInfo(app, base)
                ?: throw Failure(
                    "Не удалось прочитать APK",
                    "getPackageArchiveInfo вернул null. Файл битый или это не APK.\n\n${diag(app)}"
                )
            return Plan(info.packageName, listOf(Plan.Part("base.apk", base)), emptyList())
        }

        val order = LinkedHashSet<String>()
        val obb = mutableListOf<File>()

        ZipFile(src).use { z ->
            val manifest = runCatching {
                z.getEntry("manifest.json")?.let { e -> z.getInputStream(e).bufferedReader().readText() }
            }.getOrNull()

            if (manifest != null) {
                runCatching {
                    JSONObject(manifest).optJSONArray("split_apks")?.let { a ->
                        for (i in 0 until a.length())
                            a.optJSONObject(i)?.optString("file")
                                ?.takeIf { it.isNotBlank() }?.let { order += it }
                    }
                }
            }
            z.entries().toList().forEach { e -> if (e.name.lowercase().endsWith(".apk")) order += e.name }

            z.entries().toList().forEach { e ->
                if (cancel.get()) throw Cancelled()
                val n = e.name.lowercase()
                if (n.endsWith(".apk")) {
                    val f = File(dir, safeName(e.name))
                    z.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it) } }
                } else if (n.endsWith(".obb")) {
                    val f = File(obbDir, safeName(e.name))
                    z.getInputStream(e).use { i -> f.outputStream().use { i.copyTo(it) } }
                    obb += f
                }
            }
        }

        val files = order.mapNotNull { n -> File(dir, safeName(n)).takeIf { it.isFile } }
        if (files.isEmpty()) throw Failure("В архиве нет APK", "Найдено записей: ${order.size}")

        val base = files.firstOrNull { it.name.equals("base.apk", true) }
            ?: files.firstOrNull { isBase(app, it) }
            ?: throw Failure(
                "В архиве нет base.apk",
                "Файлы: " + files.joinToString { it.name } + "\n\n${diag(app)}"
            )

        val info = archiveInfo(app, base)
            ?: throw Failure(
                "base.apk не читается",
                "Не удалось разобрать манифест base.apk.\n\n${diag(app)}"
            )

        val baseNamed = if (base.name == "base.apk") base else File(dir, "base.apk").also {
            base.copyTo(it, overwrite = true)
            base.delete()
        }

        val parts = mutableListOf(Plan.Part("base.apk", baseNamed))
        files.filter { it != base && it.isFile }.forEach { f ->
            val split = f.name.removeSuffix(".apk")
            parts += Plan.Part(split + ".apk", f)
        }
        return Plan(info.packageName, parts, obb)
    }

    private fun preflight(app: Context, plan: Plan, fileSize: Long) {
        val pm = app.packageManager

        if (!pm.canRequestPackageInstalls())
            throw Failure(
                "Нет разрешения на установку",
                "Разреши «Установка неизвестных приложений» для BS Bot и повтори.\n" +
                        "Настройки → Приложения → BS Bot → Установка неизвестных приложений."
            )

        val base = plan.parts.first().file
        val newInfo = archiveInfo(app, base)
            ?: throw Failure("APK не читается", "Манифест base.apk не разобран.\n\n${diag(app)}")
        val newSigner = signerHash(newInfo)

        val installed = installedInfo(pm, plan.pkg)

        if (installed != null) {
            val oldSigner = signerHash(installed)
            if (oldSigner != null && newSigner != null && oldSigner != newSigner)
                throw Failure(
                    "Подписи не совпадают",
                    "Установленная игра подписана другим ключом (${oldSigner.take(16)}…), патч — другим " +
                            "(${newSigner.take(16)}…).\n\n" +
                            "Android не умеет обновлять приложение с чужой подписью. Удали игру и поставь патч " +
                            "заново. Прогресс в Brawl Stars привязан к Supercell ID, аккаунт не потеряется.\n\n" +
                            diag(app),
                    pkg = plan.pkg, canUninstall = true, fallback = base
                )

            val oldVer = versionOf(installed)
            val newVer = versionOf(newInfo)
            if (newVer < oldVer)
                throw Failure(
                    "Откат версии",
                    "Установлено $oldVer, в файле $newVer. Понижение версии запрещено.\n" +
                            "Удали игру и поставь патч заново.\n\n${diag(app)}",
                    pkg = plan.pkg, canUninstall = true, fallback = base
                )
        }

        val need = if (fileSize > 0) fileSize * 2 else plan.totalBytes() * 2
        val free = runCatching { StatFs(app.filesDir.path).availableBytes }.getOrDefault(0L)
        if (need > 0 && free < need)
            throw Failure(
                "Мало места",
                "Нужно ~${mb(need)}, свободно ${mb(free)}.\nОсвободи место и повтори."
            )
    }

    private fun commit(
        app: Context,
        plan: Plan,
        l: Listener,
        ui: (() -> Unit) -> Unit,
        cancel: AtomicBoolean
    ) {
        val pi = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(plan.pkg)
        val total = plan.totalBytes()
        if (total > 0) params.setSize(total + plan.obb.sumOf { it.length() })

        val id = pi.createSession(params)
        var ok = false
        try {
            pi.openSession(id).use { s ->
                var done = 0L
                for (part in plan.parts) {
                    if (cancel.get()) throw Cancelled()
                    s.openWrite(part.name, 0, part.file.length()).use { out ->
                        part.file.inputStream().use { inp ->
                            val buf = ByteArray(1 shl 20)
                            while (true) {
                                val n = inp.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                ui { l.progress(done, total) }
                            }
                        }
                        s.fsync(out)
                    }
                }
                val cb = PendingIntent.getBroadcast(
                    app, id,
                    Intent(app, InstallReceiver::class.java).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                s.commit(cb.intentSender)
                ok = true
            }
        } finally {
            if (!ok) runCatching { pi.abandonSession(id) }
        }

        copyObb(app, plan)
        ui { l.handedToSystem() }
    }

    private fun copyObb(app: Context, plan: Plan) {
        if (plan.obb.isEmpty()) return
        val target = File("/storage/emulated/0/Android/obb", plan.pkg)
        if (!target.exists() && !target.mkdirs()) return
        plan.obb.forEach { f -> runCatching { f.copyTo(File(target, f.name), overwrite = true) } }
    }

    // ---------- копирование ----------

    private fun copy(
        app: Context,
        uri: Uri,
        dst: File,
        total: Long,
        cancel: AtomicBoolean,
        onProgress: (Long) -> Unit
    ) {
        val input = app.contentResolver.openInputStream(uri)
            ?: throw Failure("Файл не открывается", "ContentResolver вернул null для $uri")
        input.use { i ->
            dst.outputStream().use { o ->
                val buf = ByteArray(1 shl 20)
                var done = 0L
                var last = 0L
                while (true) {
                    if (cancel.get()) throw Cancelled()
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - last > 120) {
                        last = now
                        onProgress(done)
                    }
                }
                o.flush()
                onProgress(done)
            }
        }
        if (dst.length() < 1024) throw Failure("Файл пустой", "Прочитано ${dst.length()} байт.")
    }

    private fun querySize(app: Context, uri: Uri): Long = runCatching {
        app.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)

    // ---------- утилиты ----------

    private fun archiveInfo(app: Context, f: File): android.content.pm.PackageInfo? {
        val flags = (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES) or PackageManager.GET_ACTIVITIES
        return runCatching { app.packageManager.getPackageArchiveInfo(f.absolutePath, flags) }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun installedInfo(pm: PackageManager, pkg: String): android.content.pm.PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
        return runCatching { pm.getPackageInfo(pkg, flags) }.getOrNull()
    }

    private fun isBase(app: Context, f: File): Boolean {
        val i = archiveInfo(app, f) ?: return false
        return i.activities?.isNotEmpty() == true
    }

    @Suppress("DEPRECATION")
    private fun signerHash(info: android.content.pm.PackageInfo): String? {
        val sig = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.firstOrNull()
        } else {
            info.signatures?.firstOrNull()
        }
        if (sig == null) return null
        return runCatching {
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun versionOf(i: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else i.versionCode.toLong()

    private fun safeName(path: String): String =
        path.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "part.apk" }

    private fun mb(v: Long) = "%.0f МБ".format(v / 1048576.0)

    fun diag(ctx: Context): String = buildString {
        appendLine("android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("устройство: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("abi: ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("свободно: ${mb(runCatching { StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L))}")
        appendLine("install-разрешение: ${ctx.packageManager.canRequestPackageInstalls()}")
        appendLine(
            "время: " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
        )
    }

    private fun describe(e: Throwable) = buildString {
        appendLine(e.javaClass.simpleName + ": " + (e.message ?: "нет текста"))
        e.stackTrace.take(12).forEach { appendLine("  at $it") }
    }

    fun explain(ctx: Context, status: Int, msg: String?): String = buildString {
        appendLine("статус: ${codeName(status)} ($status)")
        appendLine("сообщение системы: " + (msg?.takeIf { it.isNotBlank() } ?: "пустое (система не дала причину)"))
        appendLine()
        appendLine(hint(status))
        appendLine()
        appendLine("--- устройство ---")
        appendLine(diag(ctx))
    }

    private fun codeName(s: Int) = when (s) {
        PackageInstaller.STATUS_FAILURE -> "STATUS_FAILURE"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "STATUS_FAILURE_BLOCKED"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "STATUS_FAILURE_ABORTED"
        PackageInstaller.STATUS_FAILURE_INVALID -> "STATUS_FAILURE_INVALID"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "STATUS_FAILURE_CONFLICT"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "STATUS_FAILURE_STORAGE"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "STATUS_FAILURE_INCOMPATIBLE"
        else -> "неизвестный код"
    }

    private fun hint(s: Int) = when (s) {
        PackageInstaller.STATUS_FAILURE_BLOCKED ->
            "Установку блокирует Play Protect или политика устройства. Отключи проверку в Play Маркете → Play Protect."
        PackageInstaller.STATUS_FAILURE_CONFLICT ->
            "Конфликт с уже установленной игрой: другая подпись или версия. Удали игру и повтори."
        PackageInstaller.STATUS_FAILURE_INVALID ->
            "APK битый или не совпадают имена сплитов. Пересобери патч в Actions."
        PackageInstaller.STATUS_FAILURE_STORAGE ->
            "Не хватает места под установку."
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            "Сборка не для этого устройства (ABI/SDK)."
        PackageInstaller.STATUS_FAILURE_ABORTED ->
            "Установка прервана (закрыл окно, не хватило времени, убил процесс)."
        else -> "Смотри полный отчёт ниже."
    }

    fun save(ctx: Context, f: Failure) {
        val text = buildString {
            appendLine("=== ${f.title} ===")
            appendLine(f.details)
            appendLine("--- устройство ---")
            appendLine(diag(ctx))
        }
        Log.e(TAG, text)
        runCatching { File(ctx.getExternalFilesDir(null), "install.log").appendText(text + "\n") }
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putString("lastTitle", f.title)
            .putString("lastDetails", text)
            .putBoolean("unseen", true)
            .apply()
    }

    fun saveOk(ctx: Context, pkg: String) {
        ctx.getSharedPreferences(PREFS, 0).edit()
            .putString("lastTitle", "Игра установлена")
            .putString("lastDetails", "Пакет $pkg установлен успешно.")
            .putBoolean("unseen", true)
            .apply()
    }
}

object Canceller {
    @Volatile private var ref: AtomicBoolean? = null
    fun set(c: AtomicBoolean) { ref = c }
    fun get(): AtomicBoolean? = ref
}

object InstallBus {
    interface Sink { fun onResult(status: Int, message: String?, pkg: String?) }
    @Volatile var sink: Sink? = null
}

@Suppress("DEPRECATION")
private fun pendingUserIntent(intent: Intent): Intent? =
    if (Build.VERSION.SDK_INT >= 33)
        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
    else
        intent.getParcelableExtra(Intent.EXTRA_INTENT)

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val i = pendingUserIntent(intent)
            if (i != null) runCatching {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            InstallBus.sink?.onResult(status, "Система просит подтвердить установку", pkg)
            return
        }

        if (status == PackageInstaller.STATUS_SUCCESS) {
            InstallHelper.saveOk(ctx, pkg ?: "")
            InstallBus.sink?.onResult(status, null, pkg)
            return
        }

        val f = InstallHelper.Failure("Приложение не установлено", InstallHelper.explain(ctx, status, msg))
        InstallHelper.save(ctx, f)
        InstallBus.sink?.onResult(status, f.details, pkg)
    }
}
