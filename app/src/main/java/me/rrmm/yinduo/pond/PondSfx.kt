package me.rrmm.yinduo.pond

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** 划水音量包络（iOS PondSwishEnvelope）：一碰就有声，随手速变化，抬手 0.4 秒淡出。 */
class SwishEnvelope {
    var level = 0f; private set
    private var target = 0f
    private var lastDrag = -1.0
    private var fadeStart = -1.0
    private var fadeFrom = 0f

    fun drag(speed: Float, now: Double) {
        if (level <= QUIET) level = START
        target = START + (0.9f - START) * (speed / 1.4f).coerceIn(0f, 1f).pow(0.7f)
        lastDrag = now; fadeStart = -1.0
    }

    fun tick(now: Double, dt: Double): Float {
        if (lastDrag >= 0 && now - lastDrag <= HOLD) level += (target - level) * (1 - exp(-dt / 0.06)).toFloat()
        else if (level > 0) {
            if (fadeStart < 0) { fadeStart = now; fadeFrom = level }
            val p = ((now - fadeStart) / 0.4).toFloat()
            level = if (p >= 1) 0f else fadeFrom * (1 - p)
        }
        return level
    }

    fun idle(now: Double) = level <= QUIET && (lastDrag < 0 || now - lastDrag > HOLD)
    companion object { const val START = 0.2f; private const val HOLD = 0.12; private const val QUIET = 0.002f }
}

/**
 * 鱼池水声（iOS PondSFX）：手指点水、划水。
 * iOS 设置里只有「水声」一个开关，字入水 / 鱼吃字的声音默认关、环境底声默认关，且都没有入口，所以这里只带用得到的 4 个素材。
 * 走媒体音量，不抢音频焦点，不影响正在放的歌。素材来源见 assets/sounds/CREDITS.txt（CC0）。
 */
class PondSfx(ctx: Context) {
    companion object { const val KEY = "pondSFX"; private val MASTER = 0.5f.pow(1.5f) }

    /** 开关（省电时也关）。 */
    @Volatile var enabled = true
    private val main = Handler(Looper.getMainLooper())
    private val pool = SoundPool.Builder().setMaxStreams(7).setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val touch: List<Int>
    private val swish: Int
    private val envelope = SwishEnvelope()
    private var stream = 0
    private var pan = 0.5f
    private var lastTouch = 0.0
    private var lastTick = 0.0

    init {
        fun load(n: String) = ctx.assets.openFd("sounds/$n.wav").use { pool.load(it, 1) }
        touch = listOf("a", "b", "c").map { load("pond_touch_b3_$it") }
        swish = load("pond_swish_e6")
    }

    /** 场景事件从 GL 线程来，转到主线程播。 */
    fun handle(e: PondEvent) {
        if (!enabled) return
        when (e) {
            is PondEvent.Touch -> main.post { touch(e.x, e.strength) }
            is PondEvent.Drag -> main.post { drag(e.x, e.speed) }
            else -> {}
        }
    }

    private fun now() = SystemClock.elapsedRealtimeNanos() / 1e9
    /** 左右声道音量：声像 -0.8…0.8，等功率。 */
    private fun sides(x: Float, gain: Float): Pair<Float, Float> {
        val a = ((x.coerceIn(0f, 1f) * 0.8f + 0.1f) * PI / 2).toFloat(); val g = gain * MASTER
        return cos(a) * g to sin(a) * g
    }

    private fun touch(x: Float, strength: Float) {
        val t = now()
        if (t - lastTouch <= 0.07) return
        lastTouch = t
        val (l, r) = sides(x, 0.6f + 0.4f * strength)
        val id = pool.play(touch.random(), l, r, 2, 0, 1f)
        if (me.rrmm.yinduo.BuildConfig.DEBUG) android.util.Log.i("YinDuo", "水声 点水 流=$id")
    }

    private fun drag(x: Float, speed: Float) {
        val t = now()
        envelope.drag(speed, t); pan = x
        if (stream != 0) return
        val (l, r) = sides(x, envelope.level)
        stream = pool.play(swish, l, r, 1, -1, 1f)
        if (stream == 0) return
        if (me.rrmm.yinduo.BuildConfig.DEBUG) android.util.Log.i("YinDuo", "水声 划水开始 流=$stream")
        lastTick = t; main.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (stream == 0) return
            val t = now()
            val (l, r) = sides(pan, envelope.tick(t, t - lastTick)); lastTick = t
            pool.setVolume(stream, l, r)
            if (envelope.idle(t)) {
                pool.stop(stream); stream = 0
                if (me.rrmm.yinduo.BuildConfig.DEBUG) android.util.Log.i("YinDuo", "水声 划水停")
            } else main.postDelayed(this, 16)
        }
    }

    fun release() { main.removeCallbacksAndMessages(null); stream = 0; pool.release() }
}
