package me.rrmm.yinduo.player

/** 睡眠定时（iOS SleepTimerChoice）：15/30/45/60/90 分钟、放完这首、不定时。minutes：放完这首 = -1，不定时 = 0。 */
enum class SleepTimerChoice(val minutes: Int) {
    M15(15), M30(30), M45(45), M60(60), M90(90), END_OF_SONG(-1), NONE(0);
    val short: String get() = when (this) { END_OF_SONG -> "这首完"; NONE -> "不定时"; else -> "$minutes′" }
    val label: String get() = when (this) { END_OF_SONG -> "放完这首"; NONE -> "不定时"; else -> "$minutes 分钟" }
    companion object { fun of(m: Int) = entries.firstOrNull { it.minutes == m } ?: M45 }
}

/**
 * 定时到点的流程（iOS SleepClock，纯逻辑，单测直接跑）：
 * 照常放 → 最后 3 分钟音乐慢慢淡到 0 → 暂停 → 鱼池 30 秒慢慢暗成全黑 → 交还系统息屏。
 */
class SleepTimer(val choice: SleepTimerChoice, now: Double) {
    enum class Phase { RUNNING, FADING, DIMMING, DONE }
    data class Output(val gain: Float, val light: Double, val phase: Phase, val remaining: Double?, val pauseNow: Boolean = false, val releaseNow: Boolean = false)

    var deadline: Double? = if (choice.minutes > 0) now + choice.minutes * 60.0 else null; private set
    var stoppedAt: Double? = null; private set
    var phase = Phase.RUNNING; private set
    private var lastSongLeft: Double? = null

    val fadeLength: Double get() = when (choice) {
        SleepTimerChoice.END_OF_SONG -> SONG_FADE
        SleepTimerChoice.NONE -> 0.0
        else -> minOf(MUSIC_FADE, choice.minutes * 60.0)
    }

    /** 每拍调用。songLeft = 当前这首还剩几秒（没在放 / 不知道 = null）。 */
    fun tick(now: Double, songLeft: Double?): Output {
        stoppedAt?.let { st ->
            val since = now - st
            val x = (1 - since / DIM_TIME).coerceAtLeast(0.0)
            val light = x * x * (3 - 2 * x)          // smoothstep：开始和结尾都很缓，不会一下黑
            if (since >= DIM_TIME && phase != Phase.DONE) { phase = Phase.DONE; return Output(0f, light, Phase.DONE, 0.0, releaseNow = true) }
            return Output(0f, light, phase, 0.0)
        }
        if (choice == SleepTimerChoice.END_OF_SONG) {
            val last = lastSongLeft
            if (songLeft != null) {
                // 歌已经切到下一首（剩余时间猛地变长）= 上一首放完了，也算到点
                deadline = if (last != null && last < SONG_FADE && songLeft > last + 5) now else now + (songLeft - SONG_STOP_LEAD).coerceAtLeast(0.0)
                lastSongLeft = songLeft
            } else if (last != null) deadline = now + (last - SONG_STOP_LEAD).coerceAtLeast(0.0)   // 暂停中：倒计时冻住
        }
        val d = deadline ?: return Output(1f, 1.0, Phase.RUNNING, null)
        val left = d - now
        if (left <= 0) { stoppedAt = now; phase = Phase.DIMMING; return Output(0f, 1.0, Phase.DIMMING, 0.0, pauseNow = true) }
        val fade = fadeLength
        if (left > fade) { phase = Phase.RUNNING; return Output(1f, 1.0, Phase.RUNNING, left) }
        phase = Phase.FADING
        return Output(gain(left / fade), 1.0, Phase.FADING, left)
    }

    companion object {
        /** 定时：最后 3 分钟淡出（定时比 3 分钟短就整段淡）。 */
        const val MUSIC_FADE = 180.0
        /** 放完这首：只在最后 12 秒淡。 */
        const val SONG_FADE = 12.0
        /** 放完这首：剩这么多秒就算到点（赶在自动切下一首之前停）。 */
        const val SONG_STOP_LEAD = 0.4
        /** 音乐停后鱼池暗成全黑用的时间。 */
        const val DIM_TIME = 30.0
        /** 音量曲线：平方，听感上近似匀速变小。 */
        fun gain(x: Double): Float { val c = x.coerceIn(0.0, 1.0); return (c * c).toFloat() }
        /** 夜晚提示条件：在夜晚时段、在充电、正在放歌、今晚还没弹过、不在睡眠中。 */
        fun shouldAsk(night: Boolean, charging: Boolean, playing: Boolean, askedNight: String, tonight: String, sleeping: Boolean) =
            night && charging && playing && !sleeping && askedNight != tonight
        /** 「一晚」的键：凌晨 5 点前算前一天晚上。 */
        fun nightKey(millis: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(millis - 5 * 3600_000L))
    }
}
