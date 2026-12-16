package ai.venice.bsbot

import kotlin.math.hypot

object Bot {
    var aimOn = true
    var dodgeOn = true
    var range = 11f
    var lead = 1.0f
    var projSpeed = 2200f
    var cooldownMs = 550L
    var horizon = 0.45f
    var radius = 1.6f
    var latency = 0.06f

    /** Цель тапа: (x, y, дистанция). null — стрелять некуда. */
    fun aim(): Triple<Float, Float, Float>? {
        if (!aimOn) return null
        val me = State.me ?: return null
        var best: Ent? = null
        var bd = Float.MAX_VALUE
        for (e in State.ents.values) {
            if (e.id == me.id) continue
            if (me.team != 0 && e.team == me.team) continue
            val d = hypot(e.x - me.x, e.y - me.y)
            if (d > range) continue
            val score = d / (if (e.hp in 1f..800f) 1.5f else 1f)
            if (score < bd) {
                bd = score
                best = e
            }
        }
        val t = best ?: return null
        val d = hypot(t.x - me.x, t.y - me.y)
        val tt = d / projSpeed + latency
        return Triple(t.x + t.vx * tt * lead, t.y + t.vy * tt * lead, d)
    }

    /** Направление уклонения (единичный вектор) — его ждёт TouchService.stick. */
    fun dodge(): Pair<Float, Float>? {
        if (!dodgeOn) return null
        val me = State.me ?: return null
        val now = System.currentTimeMillis()
        var worst = Float.MAX_VALUE
        var wvx = 0f
        var wvy = 0f
        var wpx = 0f
        var wpy = 0f
        for (p in State.proj) {
            val age = (now - p.born) / 1000f
            val px = p.x + p.vx * age
            val py = p.y + p.vy * age
            val sp2 = p.vx * p.vx + p.vy * p.vy
            if (sp2 < 1f) continue
            val tta = ((me.x - px) * p.vx + (me.y - py) * p.vy) / sp2
            if (tta < 0f || tta > horizon) continue
            val miss = hypot(me.x - (px + p.vx * tta), me.y - (py + p.vy * tta))
            if (miss > radius) continue
            if (tta < worst) {
                worst = tta
                wvx = p.vx
                wvy = p.vy
                wpx = px
                wpy = py
            }
        }
        if (worst == Float.MAX_VALUE) return null
        val sp = hypot(wvx, wvy)
        if (sp < 1f) return null
        val nx = -wvy / sp
        val ny = wvx / sp
        val side = if ((me.x - wpx) * nx + (me.y - wpy) * ny > 0f) 1f else -1f
        return Pair(nx * side, ny * side)
    }
}
