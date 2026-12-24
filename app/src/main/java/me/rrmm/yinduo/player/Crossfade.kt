package me.rrmm.yinduo.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// 照 iOS App/CrossfadeCore.swift（纯逻辑，CrossfadeTest 直接测）。
// 设置 → 播放 →「切歌过渡」：开 = 默认 2s，关 = 硬切（iOS 设置页只露开关，档位键还在）。
// 自然播完 = 这首最后 N 秒渐弱、下一首同时渐入（两个播放器叠放，见 PlaybackService）；手动切歌 = 0.4 秒，只为不爆音。

enum class CrossfadeChoice(val raw: Int) {
    OFF(0), SHORT(1), S2(2), S4(4), S8(8);

    val title: String get() = when (this) { OFF -> "关"; SHORT -> "短"; else -> "${raw}s" }

    /** 自然播完时的渐变长度（0 = 不做）。 */
    val naturalSeconds: Double get() = when (this) { OFF -> 0.0; SHORT -> SHORT_SECONDS; else -> raw.toDouble() }

    /** 手动切歌的渐变长度（0 = 硬切）。 */
    val manualSeconds: Double get() = if (this == OFF) 0.0 else SHORT_SECONDS

    companion object {
        const val KEY = "crossfadeMode"
        val DEFAULT = S2
        const val SHORT_SECONDS = 0.4
        fun of(raw: Int?): CrossfadeChoice = entries.firstOrNull { it.raw == raw } ?: DEFAULT
    }
}

/** 等功率曲线：淡入 sin、淡出 cos，in² + out² ≡ 1。 */
object CrossfadeCurve {
    fun fadeIn(p: Double): Double = if (p >= 1) 1.0 else if (p <= 0) 0.0 else sin(p * PI / 2)
    fun fadeOut(p: Double): Double = if (p >= 1) 0.0 else if (p <= 0) 1.0 else cos(p * PI / 2)

    /** 从 from 走到 to，进度 p（0…1）。往上走用淡入形，往下走用淡出形。 */
    fun value(from: Double, to: Double, p: Double): Double =
        if (to >= from) from + (to - from) * fadeIn(p) else to + (from - to) * fadeOut(p)
}

/** 什么时候起自然渐变。 */
object CrossfadePlan {
    /** 计时器轮询有间隔，提前这么多秒起。 */
    const val LEAD = 0.05
    /** 剩得比这还少就不起了，让它自然播完走老路。 */
    const val TOO_LATE = 0.15

    /** 渐变最多占这首的四分之一（30 秒片段配 8s 过渡会整首都在淡）。 */
    fun effectiveSeconds(seconds: Double, songDuration: Double): Double {
        if (seconds <= 0) return 0.0
        return max(min(seconds, CrossfadeChoice.SHORT_SECONDS), min(seconds, songDuration / 4))
    }

    /** remaining = 这首还剩几秒。null = 现在不起；否则 = 这次渐变秒数。sleepFading：睡眠定时正在收音量时不做；nextReady：下一首地址没取好也不做，让这首自己放完。 */
    fun naturalStart(remaining: Double, songDuration: Double, seconds: Double, sleepFading: Boolean, nextReady: Boolean = true): Double? {
        if (seconds <= 0 || !nextReady || sleepFading || songDuration <= 0) return null
        val fade = effectiveSeconds(seconds, songDuration)
        if (remaining > fade + LEAD || remaining <= TOO_LATE) return null
        return min(fade, remaining)
    }
}
