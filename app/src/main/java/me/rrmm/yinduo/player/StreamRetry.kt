package me.rrmm.yinduo.player

/** 放到一半断了要不要重取（iOS SongPlayer.streamRetries）：同一首 30 秒内最多 2 次，再断就跳下一首，防死循环。 */
internal class StreamRetry(private val max: Int = 2, private val windowMs: Long = 30_000) {
    private var tries = listOf<Pair<String, Long>>()

    fun allow(key: String, now: Long): Boolean {
        tries = tries.filter { it.first == key && now - it.second < windowMs }
        if (tries.size >= max) { tries = emptyList(); return false }
        tries = tries + (key to now)
        return true
    }
}
