package ai.venice.bsbot

import android.content.Context

object AutoCalib {
    fun apply(ctx: Context, w: Int, h: Int) {
        val p = ctx.getSharedPreferences("cfg", 0).edit()
        p.putFloat("mX", w * 0.10f)
        p.putFloat("mW", w * 0.80f)
        p.putFloat("mY", h * 0.06f)
        p.putFloat("mH", h * 0.88f)
        p.putFloat("sX", w * 0.14f)
        p.putFloat("sY", h * 0.78f)
        p.putFloat("sR", w * 0.10f)
        p.apply()
    }

    fun shift(ctx: Context, key: String, delta: Float) {
        val p = ctx.getSharedPreferences("cfg", 0)
        val cur = p.getFloat(key, 0f)
        p.edit().putFloat(key, (cur + delta).coerceAtLeast(0f)).apply()
    }
}
