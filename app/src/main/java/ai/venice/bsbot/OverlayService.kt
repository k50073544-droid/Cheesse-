package ai.venice.bsbot

import android.app.Service
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var view: View? = null
    private var panel: View? = null
    private lateinit var vpnBtn: Button
    @Volatile private var running = false
    private var lastAttack = 0L

    private val main = Handler(Looper.getMainLooper())
    private var lastRotation = -1

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            runCatching { vpnBtn.text = vpnLabel() }
            main.postDelayed(this, 500)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            main.postDelayed({ syncOrientation() }, 250)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(8, Notif.build(this, "Бот запущен"))
        Crypto.device(this)
        ProxyServer.onEvent = { d, t, p -> Parser.feed(d, t, p) }
        val dir = File(getExternalFilesDir(null), "dump").apply { mkdirs() }
        // проверяем флаг внутри лямбды — тогда дамп можно включать на ходу
        ProxyServer.dump = { t, d, p ->
            if (getSharedPreferences("cfg", 0).getBoolean("dumpOn", false))
                runCatching { File(dir, "$t-$d-${System.currentTimeMillis()}.bin").writeBytes(p) }
        }
        lastRotation = rotation()
        (getSystemService(DisplayManager::class.java))
            .registerDisplayListener(displayListener, main)
        runCatching { ProxyServer.start() }
        addOverlay()
        addPanel()
        running = true
        main.post(tick)
        thread { loop() }
    }

    private fun rotation(): Int =
        getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0

    private fun realSize(): IntArray {
        val s = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = s.currentWindowMetrics.bounds
            intArrayOf(b.width(), b.height())
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") s.defaultDisplay.getRealMetrics(m)
            intArrayOf(m.widthPixels, m.heightPixels)
        }
    }

    private fun syncOrientation() {
        val r = rotation()
        if (r == lastRotation) return
        lastRotation = r
        val s = realSize()
        AutoCalib.apply(this, s[0], s[1])
        State.reset()
        view?.let { runCatching { wm.updateViewLayout(it, overlayParams()) } }
    }

    private fun overlayParams() = WindowManager.LayoutParams(
        -1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    )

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
        wm.addView(v, overlayParams())
        view = v
    }

    private fun vpnLabel() = if (DnsVpn.running) "VPN: вкл" else "VPN: выкл"

    private fun addPanel() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(10, 4, 10, 4)
            background = GradientDrawable().apply {
                cornerRadius = 24f
                setColor(0xCC000000.toInt())
                setStroke(2, 0xFF33CCFF.toInt())
            }
        }
        val handle = TextView(this).apply {
            text = "⠿"
            textSize = 18f
            setTextColor(0xFF33CCFF.toInt())
            setPadding(0, 0, 16, 0)
        }
        fun b(t: String, a: () -> Unit) = Button(this).apply {
            text = t
            textSize = 11f
            minWidth = 0
            setOnClickListener { a() }
        }
        vpnBtn = b(vpnLabel()) { toggleVpn() }
        box.addView(handle)
        box.addView(vpnBtn)
        box.addView(b("Дамп") { toggleDump() })
        box.addView(b("Стоп") { stopAll() })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24; y = 160
        }
        handle.setOnTouchListener(object : View.OnTouchListener {
            var dx = 0f; var dy = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dx = e.rawX - lp.x; dy = e.rawY - lp.y; return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = (e.rawX - dx).toInt()
                        lp.y = (e.rawY - dy).toInt()
                        runCatching { wm.updateViewLayout(box, lp) }
                        return true
                    }
                }
                return false
            }
        })
        wm.addView(box, lp)
        panel = box
    }

    private fun toggleVpn() {
        if (DnsVpn.running) {
            stopService(Intent(this, DnsVpn::class.java))
            vpnBtn.text = vpnLabel()
            Toast.makeText(this, "VPN выключен", Toast.LENGTH_SHORT).show()
            return
        }
        val prep = VpnService.prepare(this)
        if (prep != null) {
            prep.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(prep)
            Toast.makeText(this, "Разреши VPN и нажми ещё раз", Toast.LENGTH_LONG).show()
            return
        }
        startService(Intent(this, DnsVpn::class.java))
        vpnBtn.text = vpnLabel()
        Toast.makeText(this, "VPN включён", Toast.LENGTH_SHORT).show()
    }

    private fun toggleDump() {
        val p = getSharedPreferences("cfg", 0)
        val on = !p.getBoolean("dumpOn", false)
        p.edit().putBoolean("dumpOn", on).apply()
        if (on) File(getExternalFilesDir(null), "dump").mkdirs()
        Toast.makeText(this, if (on) "Дамп включён" else "Дамп выключен", Toast.LENGTH_SHORT).show()
    }

    private fun stopAll() {
        stopService(Intent(this, DnsVpn::class.java))
        stopSelf()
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
        runCatching {
            (getSystemService(DisplayManager::class.java)).unregisterDisplayListener(displayListener)
        }
        main.removeCallbacksAndMessages(null)
        ProxyServer.stop()
        view?.let { runCatching { wm.removeView(it) } }
        panel?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }
}
