package ai.venice.bsbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class TouchService : AccessibilityService() {
    companion object {
        @Volatile var inst: TouchService? = null
        @Volatile var busy = false
    }

    override fun onServiceConnected() { inst = this }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun tap(x: Float, y: Float) = play(Path().apply { moveTo(x, y) }, 40L)

    fun stick(cx: Float, cy: Float, dx: Float, dy: Float, r: Float, ms: Long) =
        play(Path().apply { moveTo(cx, cy); lineTo(cx + dx * r, cy + dy * r) }, ms)

    private fun play(path: Path, ms: Long) {
        if (busy) return
        busy = true
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { busy = false }
            override fun onCancelled(d: GestureDescription?) { busy = false }
        }, null)
    }
}
