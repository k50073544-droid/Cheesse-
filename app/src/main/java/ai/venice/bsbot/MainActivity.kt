package ai.venice.bsbot

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var content: FrameLayout
    private val dumps by lazy { DumpPanel(this) }
    private lateinit var status: TextView

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Crypto.device(this)
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content = FrameLayout(this)
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun tab(t: String, bot: Boolean) = Button(this).apply {
            text = t
            setOnClickListener {
                content.removeAllViews()
                content.addView(if (bot) botView() else dumps.view)
                if (!bot) dumps.refresh()
            }
        }
        tabs.addView(tab("Бот", true))
        tabs.addView(tab("Дампы", false))
        root.addView(tabs)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        content.addView(botView())
    }

    private fun botView(): android.view.View {
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 40)
        }
        status = TextView(this).apply { textSize = 14f }
        fun btn(t: String, a: () -> Unit) = v.addView(Button(this).apply {
            text = t; setOnClickListener { a() }
        })

        btn("ВКЛЮЧИТЬ ВСЁ") { enableAll() }
        v.addView(status)

        btn("Установить пропатченную игру") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }, 10)
        }
        btn("Мой ключ для патча") {
            val hex = Crypto.run { Crypto.device(this@MainActivity).publicKey.asBytes.hx() }
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("key", hex))
            Toast.makeText(this, "Скопирован", Toast.LENGTH_LONG).show()
        }
        btn("Страница патча в GitHub") {
            val repo = getSharedPreferences("cfg", 0).getString("repo", "") ?: ""
            if (repo.isBlank()) {
                Toast.makeText(this, "Адрес репозитория не задан", Toast.LENGTH_LONG).show()
            } else {
                startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("$repo/actions/workflows/patch.yml")))
            }
        }
        btn(if (getSharedPreferences("cfg", 0).getBoolean("dumpOn", false))
            "Дамп: ВКЛ" else "Дамп: ВЫКЛ") { toggleDump() }
        btn("Стоп") {
            stopService(Intent(this, OverlayService::class.java))
            stopService(Intent(this, DnsVpn::class.java))
            refresh()
        }

        v.addView(TextView(this).apply { text = "Подгонка карты"; textSize = 14f })
        v.addView(slider("mX", 2f))
        v.addView(slider("mW", 2f))
        v.addView(slider("mY", 2f))
        v.addView(slider("mH", 2f))
        btn("Сброс к авто") {
            AutoCalib.apply(this,
                resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            Toast.makeText(this, "Готово", Toast.LENGTH_SHORT).show()
        }

        AutoCalib.apply(this,
            resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        refresh()
        return ScrollView(this).apply { addView(v) }
    }

    private fun slider(key: String, step: Float) = SeekBar(this).apply {
        max = 100; progress = 50
        var last = 50
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                AutoCalib.shift(this@MainActivity, key, (p - last) * step)
                last = p
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun toggleDump() {
        val p = getSharedPreferences("cfg", 0)
        val on = !p.getBoolean("dumpOn", false)
        p.edit().putBoolean("dumpOn", on).apply()
        if (on) java.io.File(getExternalFilesDir(null), "dump").mkdirs()
        Toast.makeText(this, if (on) "Дамп включён" else "Дамп выключен", Toast.LENGTH_LONG).show()
    }

    private fun enableAll() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разреши оверлей, потом нажми ещё раз", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
            return
        }
        if (TouchService.inst == null) {
            Toast.makeText(this, "Включи BS Bot в спец. возможностях и вернись", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (!DnsVpn.running) {
            val prep = VpnService.prepare(this)
            if (prep != null) {
                startActivityForResult(prep, 2)
                Toast.makeText(this, "Разреши VPN, потом нажми ещё раз", Toast.LENGTH_LONG).show()
                return
            }
            startService(Intent(this, DnsVpn::class.java))
        }
        startForegroundService(Intent(this, OverlayService::class.java))
        Toast.makeText(this, "Запущено. Заходи в бой", Toast.LENGTH_LONG).show()
        status.postDelayed({ refresh() }, 800)
    }

    private fun refresh() {
        val o = if (Settings.canDrawOverlays(this)) "есть" else "нет"
        val a = if (TouchService.inst != null) "есть" else "нет"
        val v = if (DnsVpn.running) "есть" else "нет"
        status.text = "оверлей: $o · служба: $a · VPN: $v"
    }

    private fun showLastResult() {
        val p = getSharedPreferences("install", 0)
        if (!p.getBoolean("unseen", false)) return
        p.edit().putBoolean("unseen", false).apply()
        val title = p.getString("lastTitle", "") ?: return
        val details = p.getString("lastDetails", "") ?: ""
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(details)
            .setPositiveButton("Ок", null)
            .setNeutralButton("Копировать") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("log", details))
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refresh()
        showLastResult()
    }

    override fun onActivityResult(r: Int, c: Int, d: Intent?) {
        super.onActivityResult(r, c, d)
        if (r == 2 && c == RESULT_OK) startService(Intent(this, DnsVpn::class.java))
        if (r == 10 && d?.data != null) {
            val u = d.data!!
            runCatching {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent(this, InstallActivity::class.java).setData(u))
        }
    }
}
