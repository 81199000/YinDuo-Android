package me.rrmm.yinduo.player

/**
 * 别的 App 整个拿走声音（语音输入这类常常不还）后，一分钟内安静下来就接着放（iOS SongPlayer.interruptionEnded）。
 * 系统会还声音的短打断（来电、导航播报）由播放器自己恢复，不走这里。
 */
class ShortInterruption(private val startedAt: Long) {
    enum class Next { WAIT, RESUME, GIVE_UP }
    private var heard = false
    private var quietSince = -1L

    /** busy = 别家在出声 / 录音 / 通话。要先见过对方占用，再安静满 1.5 秒才算结束，免得对方还在加载就抢回来。 */
    fun tick(now: Long, busy: Boolean): Next {
        if (now - startedAt > LIMIT) return Next.GIVE_UP
        if (now - startedAt < SETTLE) return Next.WAIT      // 自己的尾音还没散，不算别家
        if (busy) { heard = true; quietSince = -1; return Next.WAIT }
        if (!heard) return Next.WAIT
        if (quietSince < 0) quietSince = now
        return if (now - quietSince >= QUIET) Next.RESUME else Next.WAIT
    }

    companion object { const val LIMIT = 60_000L; const val SETTLE = 1_000L; const val QUIET = 1_500L; const val STEP = 300L }
}
