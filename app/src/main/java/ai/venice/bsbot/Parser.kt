package ai.venice.bsbot

object Parser {
    const val CLIENT_INPUT = 10502
    const val SERVER_COMMAND = 24111
    const val BATTLE_EVENT = 22952
    const val START_BATTLE = 24112
    const val F = 100f

    // Раскладка BATTLE_EVENT. Смещения меняются между версиями игры — сверяй по дампам.
    private const val OP_ACTOR = 1
    private const val OP_PROJ = 2
    private const val OP_DEATH = 3

    fun feed(dir: String, type: Int, b: ByteArray) {
        State.packets++
        val now = System.currentTimeMillis()
        when (type) {
            START_BATTLE -> onStart(b)
            BATTLE_EVENT -> onEvent(b, now)
            CLIENT_INPUT -> onInput(b)
        }
    }

    private fun onStart(b: ByteArray) {
        State.reset()
        if (b.size < 8) return
        val w = i32(b, 0)
        val h = i32(b, 4)
        if (w > 1f && h > 1f) {
            State.mapW = w
            State.mapH = h
        }
    }

    private fun onEvent(b: ByteArray, now: Long) {
        if (b.isEmpty()) return
        when (b[0].toInt() and 0xFF) {
            OP_ACTOR -> if (b.size >= 18) {
                State.touch(
                    raw(b, 1).toLong(), i32(b, 5), i32(b, 9),
                    i32(b, 13), b[17].toInt() and 0xFF, now
                )
            }
            OP_PROJ -> if (b.size >= 21) {
                State.addProj(raw(b, 1).toLong(), i32(b, 5), i32(b, 9), i32(b, 13), i32(b, 17), now)
            }
            OP_DEATH -> if (b.size >= 5) State.ents.remove(raw(b, 1).toLong())
        }
    }

    private fun onInput(b: ByteArray) {
        if (b.size < 4) return
        val id = raw(b, 0).toLong()
        if (id == 0L) return
        State.meId = id
        State.me = State.ents[id]
    }

    fun i32(b: ByteArray, o: Int): Float = raw(b, o) / F

    fun raw(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)
}
