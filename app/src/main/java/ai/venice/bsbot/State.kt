package ai.venice.bsbot

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class Ent(var id: Int, var x: Float, var y: Float, var vx: Float = 0f, var vy: Float = 0f,
               var hp: Int = 3000, var team: Int = 1, var ts: Long = 0)
data class Proj(val x: Float, val y: Float, val vx: Float, val vy: Float, val born: Long)

object State {
    var me: Ent? = null
    val ents = ConcurrentHashMap<Int, Ent>()
    val proj = CopyOnWriteArrayList<Proj>()
    var mapW = 33f
    var mapH = 21f
    @Volatile var lastAim: Pair<Float, Float>? = null
    @Volatile var packets = 0

    fun reset() { me = null; ents.clear(); proj.clear() }
    fun prune(now: Long) { ents.values.removeIf { now - it.ts > 1500 }; proj.removeIf { now - it.born > 2000 } }
}
