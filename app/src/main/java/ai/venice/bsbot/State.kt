package ai.venice.bsbot

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Актор на карте. vx/vy считаются по дельте позиции, а не читаются из памяти. */
data class Ent(
    val id: Long,
    var x: Float,
    var y: Float,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var hp: Float = 0f,
    var team: Int = 0,
    var seenAt: Long = 0L
)

/** Снаряд: x/y/born — последняя известная точка и время её получения. */
data class Proj(
    val id: Long,
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var born: Long
)

object State {
    /** Размер карты в игровых единицах, парсер перезаписывает из START_BATTLE. */
    var mapW = 33f
    var mapH = 33f

    @Volatile var meId = 0L
    @Volatile var me: Ent? = null
    var lastAim: Pair<Float, Float>? = null
    var packets = 0

    val ents = ConcurrentHashMap<Long, Ent>()
    val proj = CopyOnWriteArrayList<Proj>()

    private const val STALE_ENT = 1500L
    private const val STALE_PROJ = 2000L

    fun reset() {
        ents.clear()
        proj.clear()
        me = null
        meId = 0L
        lastAim = null
    }

    /** Обновляет актора, считает скорость по дельте. hp/team < 0 — не менять. */
    fun touch(id: Long, x: Float, y: Float, hp: Float, team: Int, now: Long): Ent {
        val e = ents[id] ?: Ent(id, x, y, seenAt = now).also { ents[id] = it }
        val dt = (now - e.seenAt).coerceAtLeast(1L) / 1000f
        e.vx = (x - e.x) / dt
        e.vy = (y - e.y) / dt
        e.x = x
        e.y = y
        if (hp >= 0f) e.hp = hp
        if (team >= 0) e.team = team
        e.seenAt = now
        if (id == meId) me = e
        return e
    }

    fun addProj(id: Long, x: Float, y: Float, vx: Float, vy: Float, now: Long) {
        proj += Proj(id, x, y, vx, vy, now)
    }

    fun prune(now: Long) {
        for (e in ents.values) if (now - e.seenAt > STALE_ENT) ents.remove(e.id)
        for (p in proj) if (now - p.born > STALE_PROJ) proj.remove(p)
        val m = me
        if (m != null && now - m.seenAt > STALE_ENT) me = null
    }
}
