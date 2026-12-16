package ai.venice.bsbot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DumpPanel(private val act: AppCompatActivity) {
    private val needed = setOf(24112, 22952, 10502, 24111)
    private val checked = mutableSetOf<File>()
    private var showAll = false

    private val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val counter = TextView(act).apply { textSize = 13f }
    private val filterBtn = Button(act).apply {
        text = "Показывать: только нужные"
        setOnClickListener {
            showAll = !showAll
            text = if (showAll) "Показывать: все" else "Показывать: только нужные"
            refresh()
        }
    }

    val view: View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(40, 40, 40, 40)
        addView(TextView(act).apply {
            text = "Собери 10–20 файлов с 22952 и 24112 из тренировки."
            textSize = 14f
        })
        addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(filterBtn)
            addView(Button(act).apply { text = "Выбрать нужные"; setOnClickListener { selectAll() } })
        })
        addView(counter)
        addView(ScrollView(act).apply { addView(list) })
        addView(Button(act).apply { text = "Скопировать hex"; setOnClickListener { copyHex() } })
        addView(Button(act).apply { text = "Собрать архив и отправить"; setOnClickListener { share() } })
        addView(Button(act).apply {
            text = "Очистить папку"
            setOnClickListener { dir()?.listFiles()?.forEach { it.delete() }; checked.clear(); refresh() }
        })
    }

    private fun dir(): File? = act.getExternalFilesDir("dump")
    private fun idOf(f: File) = f.name.substringBefore('-').toIntOrNull() ?: 0

    fun refresh() {
        list.removeAllViews()
        val files = dir()?.listFiles()?.filter { it.isFile }
            ?.filter { showAll || idOf(it) in needed }
            ?.sortedByDescending { it.lastModified() }
            ?.take(300) ?: emptyList()

        checked.retainAll(files.toSet())
        counter.text = "Показано: ${files.size} · выбрано: ${checked.size}"

        for (f in files) {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(CheckBox(act).apply {
                isChecked = f in checked
                setOnCheckedChangeListener { _, v ->
                    if (v) checked.add(f) else checked.remove(f)
                    counter.text = "Показано: ${files.size} · выбрано: ${checked.size}"
                }
            })
            row.addView(TextView(act).apply {
                text = "${idOf(f)} · ${f.length()} б"
                textSize = 13f
                setPadding(0, 24, 0, 24)
            })
            list.addView(row)
        }
        if (files.isEmpty()) list.addView(TextView(act).apply {
            text = "Пусто. Включи дамп и сыграй бой."; textSize = 14f
        })
    }

    private fun selectAll() {
        dir()?.listFiles()?.filter { idOf(it) in needed }?.forEach { checked.add(it) }
        refresh()
    }

    // дампы в буфер как текст: имя файла + hex, чтобы вставить в чат без архива
    private fun copyHex() {
        if (checked.isEmpty()) {
            Toast.makeText(act, "Ничего не выбрано", Toast.LENGTH_SHORT).show(); return
        }
        val sb = StringBuilder()
        var chars = 0
        for (f in checked.sortedBy { idOf(it) }) {
            if (chars > 400_000) break
            val hex = f.readBytes().joinToString("") { "%02x".format(it) }
            sb.append(f.name).append('\n').append(hex).append('\n')
            chars += hex.length
        }
        act.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("dumps", sb.toString()))
        Toast.makeText(act, "Скопировано ${checked.size} файлов, ${sb.length} симв.",
            Toast.LENGTH_LONG).show()
    }

    private fun share() {
        if (checked.isEmpty()) {
            Toast.makeText(act, "Ничего не выбрано", Toast.LENGTH_SHORT).show(); return
        }
        val outDir = act.getExternalFilesDir("out") ?: File(act.filesDir, "out")
        outDir.mkdirs()
        val out = File(outDir, "bsbot-dumps-${System.currentTimeMillis()}.zip")
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            z.putNextEntry(ZipEntry("manifest.txt"))
            z.write(buildString {
                appendLine("device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("android=${android.os.Build.VERSION.SDK_INT}")
                appendLine("map=${State.mapW}x${State.mapH}")
                checked.sortedBy { idOf(it) }.forEach { appendLine("${it.name} ${it.length()}") }
            }.toByteArray())
            z.closeEntry()
            for (f in checked) {
                z.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.files", out)
        act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Отправить дамп"))
        Toast.makeText(act, "Архив: ${checked.size} файлов", Toast.LENGTH_LONG).show()
    }
}
