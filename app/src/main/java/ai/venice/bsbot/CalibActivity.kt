package ai.venice.bsbot

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class CalibActivity : AppCompatActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(40, 120, 40, 40)
        }
        v.addView(TextView(this).apply {
            text = "Подгонка карты. Двигай ползунки, пока зелёная рамка в игре не совпадёт с полем."
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        for ((key, step) in listOf("mX" to 2f, "mW" to 2f, "mY" to 2f, "mH" to 2f)) {
            v.addView(TextView(this).apply { text = key; textSize = 12f; setTextColor(Color.WHITE) })
            v.addView(SeekBar(this).apply {
                max = 100; progress = 50
                var last = 50
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        AutoCalib.shift(this@CalibActivity, key, (p - last) * step)
                        last = p
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })
        }
        v.addView(Button(this).apply {
            text = "Сброс к авто"
            setOnClickListener {
                AutoCalib.apply(this@CalibActivity,
                    resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            }
        })
        v.addView(Button(this).apply { text = "Готово"; setOnClickListener { finish() } })
        setContentView(ScrollView(this).apply { addView(v) })
    }
}
