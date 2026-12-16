package ai.venice.bsbot

object Parser {
    const val CLIENT_INPUT = 10502
    const val SERVER_COMMAND = 24111
    const val BATTLE_EVENT = 22952
    const val START_BATTLE = 24112
    const val F = 100f

    fun feed(dir: String, type: Int, b: ByteArray) {
        State.packets++
        when (type) {
            START_BATTLE -> State.reset()
            BATTLE_EVENT -> {
                // TODO: State.ents[id] = Ent(id, i32(b, o), i32(b, o + 4), team = ...)
                // TODO: State.proj += Proj(x, y, vx, vy, System.currentTimeMillis())
            }
            CLIENT_INPUT -> { }
        }
    }

    fun i32(b: ByteArray, o: Int): Float =
        java.nio.ByteBuffer.wrap(b, o, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int / F
}
