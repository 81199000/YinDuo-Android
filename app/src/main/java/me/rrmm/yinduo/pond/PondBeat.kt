package me.rrmm.yinduo.pond

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// 音乐频谱带动鱼池（iOS App/PondBeat.swift）：
// 均衡器处理完的样本 → PondBeatRing（音频线程只拷贝）→ 鱼池每帧（GL 线程）分析 → 重拍荡一圈涟漪、人声让焦散更亮、暂停后水面收平。
// 只在本机算，不录音、不需要麦克风权限。

/** 音频线程写、GL 线程读的单声道样本环。 */
class PondBeatRing {
    companion object { const val CAPACITY = 1 shl 17; private const val MASK = CAPACITY - 1 }
    class Head(val written: Long, val sampleRate: Int, val at: Double)

    private val buf = FloatArray(CAPACITY)
    private var written = 0L
    private var sampleRate = 44100
    private var at = 0.0

    /** 16bit 或浮点 PCM，不动传进来的读写位置。 */
    fun write(pcm: ByteBuffer, channels: Int, rate: Int, now: Double = System.nanoTime() / 1e9, float: Boolean = false) {
        val b = pcm.duplicate().order(pcm.order())
        val frames = b.remaining() / ((if (float) 4 else 2) * channels)
        if (frames <= 0) return
        synchronized(this) {
            repeat(frames) {
                var v = 0f
                repeat(channels) { v += if (float) b.float else b.short / 32768f }
                buf[(written++ and MASK.toLong()).toInt()] = v / channels
            }
            sampleRate = rate; at = now
        }
    }

    fun head(): Head = synchronized(this) { Head(written, sampleRate, at) }
    fun read(dst: FloatArray, from: Long) = synchronized(this) { for (i in dst.indices) dst[i] = buf[((from + i) and MASK.toLong()).toInt()] }
}

/** 低频起拍：正向频谱变化对移动噪底 + 冷却。 */
class PondOnsetDetector {
    private var average = 0f; private var deviation = 0f; private var cooldown = 0f; private var primed = false
    fun advance(flux: Float, audible: Boolean, dt: Float): Float {
        cooldown = max(0f, cooldown - dt)
        if (!primed) { primed = true; average = flux; return 0f }
        val threshold = max(0.012f, average + deviation * 1.5f)
        val onset = if (audible && cooldown == 0f && flux > threshold) min(1f, (flux - threshold) / max(0.05f, threshold * 2)) else 0f
        val k = 1 - exp(-dt / 0.45f)
        deviation += (abs(flux - average) - deviation) * k
        average += (flux - average) * k
        if (onset > 0) cooldown = 0.12f
        return onset
    }
}

/** 6 段频谱 + 低频起拍 + 人声亮度，标定同 iOS。 */
class PondBeatAnalyzer {
    companion object {
        const val FFT = 1024; const val HOP = 512; private const val BINS = FFT / 2
        private val LOW = floatArrayOf(40f, 120f, 300f, 800f, 2000f, 5000f)
        private val HIGH = floatArrayOf(120f, 300f, 800f, 2000f, 5000f, 12000f)
        private val FLOOR = floatArrayOf(-44f, -44f, -46f, -60f, -68f, -76f)
        private val CEIL = floatArrayOf(-18f, -20f, -26f, -34f, -44f, -54f)
        private const val SILENCE = -70f
        /** 归一化汉宁窗（同 vDSP_HANN_NORM）。 */
        private val WINDOW = FloatArray(FFT) { (0.8164966 * (1 - cos(2 * PI * it / FFT))).toFloat() }
        private val COS = FloatArray(BINS) { cos(2 * PI * it / FFT).toFloat() }
        private val SIN = FloatArray(BINS) { -sin(2 * PI * it / FFT).toFloat() }
    }

    val levels = FloatArray(6)
    var glow = 0f; private set
    private var onsetPeak = 0f
    private var readPos = 0L
    private var rate = 0
    private val lo = IntArray(6); private val hi = IntArray(6)
    private val hiDB = FloatArray(6); private val loDB = FloatArray(6)
    private var fluxLo = 1; private var fluxHi = 1
    private var detector = PondOnsetDetector()
    private var kick1 = -200f; private var kick2 = -200f
    private val re = FloatArray(FFT); private val im = FloatArray(FFT)
    private val mags = FloatArray(BINS); private val prev = FloatArray(BINS)
    private val block = FloatArray(FFT)

    init { adopt(44100) }

    private fun adopt(sr: Int) {
        rate = sr
        val bw = sr.toFloat() / FFT
        for (i in 0 until 6) {
            lo[i] = max(1, (LOW[i] / bw).toInt()); hi[i] = min(BINS - 1, (HIGH[i] / bw).toInt())
            hiDB[i] = CEIL[i]; loDB[i] = FLOOR[i]
        }
        fluxLo = max(1, (40 / bw).toInt()); fluxHi = min(BINS - 1, (150 / bw).toInt())
    }

    /** 停播：电平归零，起拍检测重新学噪底。 */
    fun reset() {
        levels.fill(0f); glow = 0f; onsetPeak = 0f; detector = PondOnsetDetector(); kick1 = -200f; kick2 = -200f; prev.fill(0f); adopt(rate)
    }

    fun takeOnset(): Float = onsetPeak.also { onsetPeak = 0f }

    /**
     * 每帧调：分析到「此刻耳朵该听到」的位置为止。
     * 安卓的样本是送进播放缓冲之前拿到的，比出声早 [bufferFrames] 帧，要扣掉，不然水波会抢在鼓点前面。
     */
    fun advance(ring: PondBeatRing, bufferFrames: Int, now: Double = System.nanoTime() / 1e9) {
        val h = ring.head()
        if (h.written == 0L) return
        if (h.sampleRate != rate) adopt(h.sampleRate)
        val target = min(h.written, h.written - bufferFrames + (max(0.0, now - h.at) * h.sampleRate).toLong())
        if (target - readPos > h.sampleRate * 0.4 || readPos > h.written) readPos = max(0, target - FFT)
        var n = 0
        while (readPos + FFT <= target && n < 8) { ring.read(block, readPos); analyze(block, rate); readPos += HOP; n++ }
    }

    fun analyze(samples: FloatArray, sr: Int) {
        if (sr != rate) adopt(sr)
        val dt = HOP.toFloat() / sr
        for (i in 0 until FFT) { re[i] = samples[i] * WINDOW[i]; im[i] = 0f }
        fft()
        for (b in 0 until BINS) mags[b] = hypot(re[b], im[b]) / FFT

        val atk = 1 - exp(-dt / 0.03f); val rel = 1 - exp(-dt / 0.16f)
        val rise = 1 - exp(-dt / 0.15f); val fall = 1 - exp(-dt / 0.5f)
        var lowDB = -200f; var lowNow = 0f
        for (i in 0 until 6) {
            if (hi[i] < lo[i]) continue
            var sum = 0f
            for (b in lo[i]..hi[i]) sum += mags[b]
            val db = 20 * log10(max(sum / (hi[i] - lo[i] + 1), 1e-9f))
            var h = hiDB[i]; var l = loDB[i]
            if (db > -95f) {
                if (db > h) h += (db - h) * rise else h -= dt
                if (db < l) l += (db - l) * fall else l += dt
                if (h - l > 42f) l = h - 42f
                if (h - l < 6f) { val m = (h + l) / 2; h = m + 3; l = m - 3 }
            }
            hiDB[i] = h; loDB[i] = l
            val t = if (h > SILENCE) ((db - l) / (h - l)).coerceIn(0f, 1f) else 0f
            if (i == 0) { lowDB = db; lowNow = t }
            levels[i] += (t - levels[i]) * (if (t > levels[i]) atk else rel)
        }
        // 只看底鼓段 40–150Hz 的正向变化；要比前两跳最低处猛涨 4dB 以上才算鼓点，颤音不算
        var flux = 0f
        for (b in fluxLo..fluxHi) { val c = ln(1 + mags[b] * 1000); flux += max(0f, c - prev[b]); prev[b] = c }
        flux /= fluxHi - fluxLo + 1
        val jump = lowDB - min(kick1, kick2)
        kick2 = kick1; kick1 = lowDB
        val onset = detector.advance(flux, lowDB > SILENCE && lowNow > 0.45f && jump > 4, dt)
        onsetPeak = max(onsetPeak, onset * (0.5f + 0.5f * lowNow))
        val voice = levels[3] * 0.6f + levels[4] * 0.4f
        glow += (voice - glow) * (1 - exp(-dt / (if (voice > glow) 0.08f else 0.4f)))
    }

    private fun fft() {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t }   // 虚部全 0，不用换
        }
        var len = 2
        while (len <= FFT) {
            val half = len / 2; val step = FFT / len
            var i = 0
            while (i < FFT) {
                for (k in 0 until half) {
                    val c = COS[k * step]; val s = SIN[k * step]; val a = i + k; val b = a + half
                    val x = re[b] * c - im[b] * s; val y = re[b] * s + im[b] * c
                    re[b] = re[a] - x; im[b] = im[a] - y; re[a] += x; im[a] += y
                }
                i += len
            }
            len = len shl 1
        }
    }
}

object PondBeatMap {
    fun pulseStrength(onset: Float, intensity: Float) = if (onset < 0.12f || intensity <= 0) 0f else min(1f, intensity * (0.35f + 0.65f * min(onset, 1f)))
    fun glow(g: Float, intensity: Float) = min(1f, max(0f, g) * intensity * 1.35f)
}

/** 鱼池节拍驱动。开关和播放状态由界面线程写，tick 在 GL 线程（场景步进之前）调。 */
object PondBeat {
    const val KEY = "pondBeatOn"
    private const val INTENSITY = 0.6f   // iOS 默认强度，设置里不露
    val ring = PondBeatRing()
    @Volatile var enabled = true
    @Volatile var playing = false
    @Volatile var sleeping = false
    /** 播放缓冲里还没出声的帧数，播放服务建好音轨时报上来。 */
    @Volatile var bufferFrames = 0

    private val analyzer = PondBeatAnalyzer()
    private var wasLive = false
    private var glow = 0f
    private var count = 0
    private var countFrom = 0.0

    fun tick(scene: PondScene, dt: Double) {
        if (!(enabled && playing)) {
            if (wasLive) { scene.calm(1.5f); analyzer.reset(); wasLive = false }
            glow *= exp(-dt.toFloat() * 3)
            scene.beatGlow = glow
            return
        }
        if (!wasLive) { scene.cancelCalm(); wasLive = true; count = 0; countFrom = scene.time }
        analyzer.advance(ring, bufferFrames)
        val s = PondBeatMap.pulseStrength(analyzer.takeOnset(), INTENSITY)
        if (s > 0 && scene.pulse(if (sleeping) s * 0.4f else s)) count++
        glow = PondBeatMap.glow(analyzer.glow, INTENSITY) * (if (sleeping) 0.2f else 1f)
        scene.beatGlow = glow
        if (scene.time - countFrom >= 10) {
            if (me.rrmm.yinduo.BuildConfig.DEBUG) android.util.Log.i("YinDuo", "鱼池节拍 10 秒涟漪 $count 次 亮度=${"%.2f".format(glow)} 缓冲=$bufferFrames 帧")
            count = 0; countFrom = scene.time
        }
    }
}
