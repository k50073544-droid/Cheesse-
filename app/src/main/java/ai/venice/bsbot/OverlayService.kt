package ai.venice.bsbot

import android.app.Service
import android.content.Intent
import android.graphics.*
import android.os.IBinder
import android.view.View
import android.view.WindowManager
import java.io.File
import kotlin.concurrent.thread

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var view: View? = null
    @Volatile private var running = false
    private var lastAttack = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(8, Notif.build(this, "Бот запущен"))
        ProxyServer.onEvent = { d, t, p -> Parser.feed(d, t, p) }
        if (getSharedPreferences("cfg", 0).getBoolean("dumpOn", false)) {
            val dir = File(getExternalFilesDir(null), "dump").apply { mkdirs() }
            ProxyServer.dump = { t, d, p ->
                runCatching { File(dir, "$t-$d-${System.currentTimeMillis()}.bin").writeBytes(p) }
            }
        }
        runCatching { ProxyServer.start() }
        addOverlay()
        running = true
        thread { loop() }
    }

    private fun addOverlay() {
        val v = object : View(this) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(c: Canvas) {
                val p = getSharedPreferences("cfg", 0)
                val x0 = p.getFloat("mX", 0f); val y0 = p.getFloat("mY", 0f)
                val w = p.getFloat("mW", width.toFloat()); val h = p.getFloat("mH", height.toFloat())
                fun sx(x: Float) = x0 + x / State.mapW * w
                fun sy(y: Float) = y0 + y / State.mapH * h

                paint.style = Paint.Style.STROKE; paint.strokeWidth = 3f
                paint.color = 0x6600FF88; c.drawRect(x0, y0, x0 + w, y0 + h, paint)
                for (e in State.ents.values) {
                    paint.style = Paint.Style.FILL
                    paint.color = if (e.team == (State.me?.team ?: 1)) 0xAA00FF88.toInt() else 0xAAFF3355.toInt()
                    c.drawCircle(sx(e.x), sy(e.y), 14f, paint)
                }
                paint.color = 0xAAFFCC00.toInt()
                for (pr in State.proj) c.drawCircle(sx(pr.x), sy(pr.y), 5f, paint)
                State.me?.let {
                    paint.style = Paint.Style.STROKE; paint.strokeWidth = 4f; paint.color = 0xFF33CCFF.toInt()
                    c.drawCircle(sx(it.x), sy(it.y), 18f, paint)
                }
                State.lastAim?.let {
                    paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f; paint.color = 0x88FF0055.toInt()
                    c.drawLine(sx(State.me?.x ?: 0f), sy(State.me?.y ?: 0f), sx(it.first), sy(it.second), paint)
                }
                postInvalidateDelayed(50)
            }
        }
        val lp = WindowManager.LayoutParams(
            -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(v, lp)
        view = v
    }

    private fun loop() {
        val p = getSharedPreferences("cfg", 0)
        while (running) {
            Thread.sleep(50)
            State.prune(System.currentTimeMillis())
            val ts = TouchService.inst ?: continue
            if (State.me == null) continue
            val x0 = p.getFloat("mX", 0f); val y0 = p.getFloat("mY", 0f)
            val w = p.getFloat("mW", resources.displayMetrics.widthPixels.toFloat())
            val h = p.getFloat("mH", resources.displayMetrics.heightPixels.toFloat())
            fun sx(x: Float) = x0 + x / State.mapW * w
            fun sy(y: Float) = y0 + y / State.mapH * h

            if (Bot.dodgeOn) Bot.dodge()?.let { d ->
                ts.stick(p.getFloat("sX", 300f), p.getFloat("sY", 900f), d.first, d.second,
                    p.getFloat("sR", 120f), 300)
            }
            val a = if (Bot.aimOn) Bot.aim() else null
            State.lastAim = a?.let { Pair(it.first, it.second) }
            if (a != null && System.currentTimeMillis() - lastAttack > Bot.cooldownMs) {
                ts.tap(sx(a.first), sy(a.second))
                lastAttack = System.currentTimeMillis()
            }
        }
    }

    override fun onDestroy() {
        running = false
        ProxyServer.stop()
        view?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }
}
