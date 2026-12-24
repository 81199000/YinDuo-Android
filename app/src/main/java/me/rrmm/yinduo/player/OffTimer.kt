package me.rrmm.yinduo.player

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** 定时关闭（长按播放键的菜单，iOS OffTimer）：跟睡眠模式同一套计时和淡出，只停音乐，不动画面。界面收到后台也照走。 */
object OffTimer {
    /** NONE = 没开 */
    var choice by mutableStateOf(SleepTimerChoice.NONE); private set
    var remainingMinutes by mutableStateOf<Int?>(null); private set
    val active get() = choice != SleepTimerChoice.NONE

    private val scope = MainScope()
    private var job: Job? = null
    private var timer: SleepTimer? = null
    private var player: PlayerController? = null

    private fun now() = SystemClock.elapsedRealtime() / 1000.0

    /** 从现在重新计时；NONE = 关掉。 */
    fun set(c: SleepTimerChoice, p: PlayerController) {
        stop()
        Log.i("YinDuo", "定时关闭 设为 ${c.label}")
        if (c == SleepTimerChoice.NONE) return
        player = p; choice = c
        val t = SleepTimer(c, now()); timer = t
        job = scope.launch {
            var last = now()
            while (true) {
                val n = now(); val gap = n - last; last = n
                val left = p.songRemaining
                val out = t.tick(n, left)
                if (out.pauseNow) {
                    // 隔了很久才醒来发现过点了：只清掉定时，不掐掉刚点的播放
                    val hit = left != null && gap < 5
                    if (hit) p.pause()
                    Log.i("YinDuo", "定时关闭 到点 停播=$hit")
                    stop()   // 音量一并恢复：下次点播放不会是哑的
                    break
                }
                if (p.fadeGain != out.gain && (left != null || out.gain == 1f)) p.fadeGain = out.gain
                val mins = out.remaining?.let { ceil(it / 60).toInt() }
                if (remainingMinutes != mins) remainingMinutes = mins
                delay(250)
            }
        }
    }

    private fun stop() {
        val j = job; job = null
        timer = null; choice = SleepTimerChoice.NONE; remainingMinutes = null
        player?.fadeGain = 1f; player = null
        j?.cancel()
    }

    /** 进睡眠模式：没走完的定时交给它接着走，不重新算。 */
    fun handOff(): SleepTimer? = timer.also { stop() }

    val statusText: String get() = when (choice) {
        SleepTimerChoice.NONE -> "到点自动停止播放"
        SleepTimerChoice.END_OF_SONG -> "放完这首就停"
        else -> "还剩 ${remainingMinutes ?: choice.minutes} 分钟"
    }
}
