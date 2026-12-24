package me.rrmm.yinduo

import me.rrmm.yinduo.pond.PondBeatAnalyzer
import me.rrmm.yinduo.pond.PondBeatMap
import me.rrmm.yinduo.pond.PondBeatRing
import me.rrmm.yinduo.pond.SwishEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

class PondBeatTest {
    private val sr = 44100

    /** iOS PondBeatDemo 同款：带颤音的和声，可选 120 BPM 底鼓。 */
    private fun demo(seconds: Int, kick: Boolean) = FloatArray(sr * seconds) { i ->
        val t = i.toDouble() / sr
        val ph = 220 * t - 220 * 0.01 / (2 * PI * 5.5) * cos(2 * PI * 5.5 * t)
        var v = 0.0
        for (h in 1..12) v += 0.05 / sqrt(h.toDouble()) * sin(2 * PI * ph * h + h)
        val k = i % (sr / 2)
        if (kick && k < sr / 4) { val kt = k.toDouble() / sr; v += 0.55 * exp(-kt / 0.08) * sin(2 * PI * (60 + 60 * exp(-kt / 0.03)) * kt) }
        v.toFloat()
    }

    private fun onsets(pcm: FloatArray): List<Double> {
        val a = PondBeatAnalyzer(); val out = ArrayList<Double>(); var p = 0
        while (p + PondBeatAnalyzer.FFT <= pcm.size) {
            a.analyze(pcm.copyOfRange(p, p + PondBeatAnalyzer.FFT), sr)
            if (PondBeatMap.pulseStrength(a.takeOnset(), 0.6f) > 0) out.add(p.toDouble() / sr)
            p += PondBeatAnalyzer.HOP
        }
        return out
    }

    @Test fun kicksAreCountedOncePerBeat() {
        val late = onsets(demo(12, true)).filter { it > 2 }
        assertTrue("10 秒 20 拍，测到 ${late.size}", late.size in 18..21)
        late.zipWithNext { a, b -> b - a }.forEach { assertTrue("间隔 $it", it in 0.4..1.1) }
    }

    @Test fun vibratoAndSilenceAreNotBeats() {
        assertTrue(onsets(demo(12, false)).count { it > 2 } <= 1)
        assertEquals(0, onsets(FloatArray(sr * 3)).size)
    }

    @Test fun ringMixesToMonoAndLeavesBufferAlone() {
        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(16384).putShort(0).putShort(-16384).putShort(-16384).flip()
        val r = PondBeatRing(); r.write(b, 2, 48000, now = 1.0)
        val out = FloatArray(2); r.read(out, 0)
        assertEquals(0.25f, out[0], 1e-4f); assertEquals(-0.5f, out[1], 1e-4f)
        assertEquals(8, b.remaining()); assertEquals(2L, r.head().written); assertEquals(48000, r.head().sampleRate)
    }

    @Test fun swishStartsAtOnceAndFadesAfterLift() {
        val e = SwishEnvelope(); assertTrue(e.idle(0.0))
        e.drag(1.4f, 0.0); assertEquals(0.2f, e.level, 1e-4f)
        var t = 0.0
        while (t < 0.3) { t += 0.016; e.drag(1.4f, t); e.tick(t, 0.016) }
        assertTrue(e.level > 0.8f)
        while (t < 0.9) { t += 0.016; e.tick(t, 0.016) }
        assertTrue(e.idle(t))
    }
}
