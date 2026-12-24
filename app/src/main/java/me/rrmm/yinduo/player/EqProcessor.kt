package me.rrmm.yinduo.player

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh

/** 均衡器预设（iOS EffectPlayer.swift EQPreset）：10 段，-12…+12 dB。 */
enum class EqPreset(val title: String, val gains: FloatArray) {
    FLAT("原声", floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    POP("流行", floatArrayOf(-1f, 1f, 3f, 4f, 3f, 0f, -1f, 1f, 2f, 3f)),
    ROCK("摇滚", floatArrayOf(5f, 4f, 2f, -1f, -2f, -1f, 2f, 4f, 5f, 5f)),
    VOCAL("人声", floatArrayOf(-3f, -2f, -1f, 1f, 3f, 4f, 4f, 2f, 0f, -1f)),
    BASS("重低音", floatArrayOf(7f, 6f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f)),
    CLASSICAL("古典", floatArrayOf(4f, 3f, 2f, 1f, -1f, -1f, 0f, 2f, 3f, 4f)),
    ELECTRONIC("电子", floatArrayOf(6f, 5f, 1f, 0f, -2f, 1f, 0f, 1f, 5f, 6f)),
    SOFT("柔和", floatArrayOf(1f, 1f, 0f, 0f, 0f, 0f, -1f, -2f, -3f, -4f));

    companion object {
        val frequencies = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
        val labels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    }
}

/** 用户均衡器的当前值，界面和播放服务（同一进程）共用；存 yd_settings 的 eqGains / eqPreset。 */
object EqState {
    @Volatile var gains: FloatArray = EqPreset.FLAT.gains.copyOf(); private set
    @Volatile var preset: String = EqPreset.FLAT.title; private set
    @Volatile var version = 0; private set
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val sp = ctx.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)
        sp.getString("eqGains", null)?.split(",")?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 10 }?.let { gains = it.toFloatArray() }
        preset = sp.getString("eqPreset", null) ?: EqPreset.FLAT.title
        version++
    }

    fun set(ctx: Context, g: FloatArray, name: String) {
        gains = g.copyOf(); preset = name; version++
        ctx.getSharedPreferences("yd_settings", Context.MODE_PRIVATE).edit()
            .putString("eqGains", g.joinToString(",") { it.toInt().toString() }).putString("eqPreset", name).apply()
    }
}

/**
 * 10 段参量均衡（纯计算，单测直接跑）：每段一个峰值滤波器（带宽 1 个倍频程，同 iOS AVAudioUnitEQ parametric / bandwidth 1.0），
 * 有提升时整体压 max*0.5 dB 防削波（同 iOS applyUserEQ 的 globalGain）。
 */
class EqCore(sampleRate: Int, gains: FloatArray, private val channels: Int) {
    private val coef = ArrayList<DoubleArray>()
    private val pre: Double
    private val z: Array<DoubleArray>
    val flat: Boolean

    init {
        for ((i, f) in EqPreset.frequencies.withIndex()) {
            val db = gains.getOrElse(i) { 0f }.toDouble()
            if (db == 0.0 || f >= sampleRate * 0.45) continue
            val a = 10.0.pow(db / 40)
            val w0 = 2 * PI * f / sampleRate
            val alpha = sin(w0) * sinh(ln(2.0) / 2 * 1.0 * w0 / sin(w0))
            val a0 = 1 + alpha / a
            coef += doubleArrayOf((1 + alpha * a) / a0, -2 * cos(w0) / a0, (1 - alpha * a) / a0, -2 * cos(w0) / a0, (1 - alpha / a) / a0)
        }
        flat = coef.isEmpty()
        pre = 10.0.pow(-maxOf(0f, gains.maxOrNull() ?: 0f) * 0.5 / 20)
        z = Array(channels) { DoubleArray(coef.size * 2) }
    }

    /** 处理一个采样（-1…1 的线性值）。 */
    fun process(x: Double, ch: Int): Double {
        var v = x * pre
        val s = z[ch]
        for (i in coef.indices) {
            val c = coef[i]
            val y = c[0] * v + s[i * 2]
            s[i * 2] = c[1] * v - c[3] * y + s[i * 2 + 1]
            s[i * 2 + 1] = c[2] * v - c[4] * y
            v = y
        }
        return v
    }
}

/** 音频链上的均衡器（由 [FxSink] 调）：浮点原地处理，参数变了下一块数据就生效。 */
class EqStage {
    private var sampleRate = 44100
    private var channels = 2
    private var seen = -1
    private var core: EqCore? = null

    fun configure(rate: Int, ch: Int) { sampleRate = rate; channels = ch; seen = -1 }

    /** 这一块要不要处理；false = 原声直通。 */
    fun prepare(): Boolean {
        if (seen != EqState.version) {
            seen = EqState.version
            core = EqCore(sampleRate, EqState.gains, channels)
            android.util.Log.i("YinDuo", "均衡器 生效 预设=${EqState.preset} 采样率=$sampleRate 声道=$channels 增益=${EqState.gains.joinToString(",") { it.toInt().toString() }}")
        }
        return core?.flat == false
    }

    fun process(buf: ByteBuffer, samples: Int) {
        val c = core ?: return
        for (i in 0 until samples) buf.putFloat(i * 4, c.process(buf.getFloat(i * 4).toDouble(), i % channels).toFloat())
    }
}
