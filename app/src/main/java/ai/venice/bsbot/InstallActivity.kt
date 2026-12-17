package ai.venice.bsbot

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File

class InstallActivity : AppCompatActivity(), InstallHelper.Listener, InstallBus.Sink {
    private lateinit var stage: TextView
    private lateinit var bar: ProgressBar
    private lateinit var stats: TextView
    private lateinit var log: TextView
    private lateinit var errBox: LinearLayout
    private lateinit var errTitle: TextView
    private lateinit var errDetails: TextView
    private lateinit var cancelBtn: Button
    private var pkg: String? = null
    private var fallback: File? = null
    private var lastDone = 0L
    private var lastAt = 0L

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val uri = intent?.data
        if (uri == null) {
            finish()
            return
        }
        setContentView(buildUi())
        lastAt = SystemClock.elapsedRealtime()
        InstallHelper.start(this, uri, this)
    }

    private fun buildUi(): android.view.View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        root.addView(TextView(this).apply {
            text = "Установка игры"
            textSize = 22f
            setPadding(0, 0, 0, 24)
        })

        stage = TextView(this).apply {
            textSize = 15f
            text = "Подготовка…"
        }
        root.addView(stage)

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            setPadding(0, 16, 0, 8)
        }
        root.addView(bar)

        stats = TextView(this).apply {
            textSize = 13f
            text = "0%"
        }
        root.addView(stats)

        log = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        root.addView(
            ScrollView(this).apply {
                addView(log)
                layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            },
            LinearLayout.LayoutParams(-1, 0, 1f)
        )

        cancelBtn = Button(this).apply {
            text = "Отмена"
            setOnClickListener {
                InstallHelper.cancel()
                text = "Отмена…"
                isEnabled = false
            }
        }
        root.addView(cancelBtn)

        errBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = LinearLayout.GONE
            setPadding(0, 24, 0, 0)
        }
        errTitle = TextView(this).apply {
            textSize = 17f
            setPadding(0, 0, 0, 12)
        }
        errDetails = TextView(this).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        errBox.addView(errTitle)
        errBox.addView(
            ScrollView(this).apply {
                addView(errDetails)
                layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            },
            LinearLayout.LayoutParams(-1, 0, 1f)
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        row.addView(Button(this).apply {
            text = "Копировать отчёт"
            setOnClickListener {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("log", errDetails.text))
                Toast.makeText(this@InstallActivity, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(Button(this).apply {
            text = "Удалить игру"
            setOnClickListener {
                pkg?.let { p ->
                    runCatching { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$p"))) }
                }
            }
        })
        row.addView(Button(this).apply {
            text = "Системный установщик"
            setOnClickListener { openSystemInstaller() }
        })
        errBox.addView(row)
        root.addView(errBox, LinearLayout.LayoutParams(-1, 0, 1f))

        return root
    }

    private fun openSystemInstaller() {
        val f = fallback ?: return
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.onFailure {
            Toast.makeText(this, "Не открылось: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        InstallBus.sink = this
    }

    override fun onPause() {
        super.onPause()
        if (InstallBus.sink === this) InstallBus.sink = null
    }

    override fun stage(text: String) {
        stage.text = text
        log.append("• $text\n")
    }

    override fun progress(done: Long, total: Long) {
        if (total > 0) bar.progress = ((done.toDouble() / total) * 1000).toInt().coerceIn(0, 1000)
        val pct = if (total > 0) done * 100 / total else 0
        val now = SystemClock.elapsedRealtime()
        var speed = 0.0
        if (now - lastAt > 300) {
            speed = (done - lastDone) * 1000.0 / (now - lastAt)
            lastAt = now
            lastDone = done
        }
        stats.text = "$pct%  ·  ${mb(done)} / ${mb(total)}" +
                if (speed > 0) "  ·  ${"%.1f".format(speed / 1048576.0)} МБ/с" else ""
    }

    override fun handedToSystem() {
        bar.progress = 1000
        stage.text = "Файлы переданы системе"
        log.append("• ждём ответ установщика\n")
        cancelBtn.isEnabled = false
    }

    override fun failed(f: InstallHelper.Failure) {
        pkg = f.pkg
        fallback = f.fallback
        errTitle.text = "Ошибка: ${f.title}"
        errDetails.text = f.details
        errBox.visibility = LinearLayout.VISIBLE
        bar.progress = 0
        cancelBtn.isEnabled = false
        log.append("• ошибка: ${f.title}\n")
    }

    override fun onResult(status: Int, message: String?, pkg: String?) {
        when {
            status == android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                stage.text = "Готово: игра установлена"
                bar.progress = 1000
                Toast.makeText(this, "Установлено", Toast.LENGTH_LONG).show()
            }
            status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                stage.text = "Подтверди установку в окне системы"
            }
            else -> failed(
                InstallHelper.Failure(
                    "Приложение не установлено",
                    message ?: "Установщик не дал описание ошибки"
                )
            )
        }
    }

    private fun mb(v: Long) = "%.1f".format(v / 1048576.0)
}
