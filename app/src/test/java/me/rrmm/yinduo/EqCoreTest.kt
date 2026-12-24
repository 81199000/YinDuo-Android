package me.rrmm.yinduo

import me.rrmm.yinduo.player.EqCore
import me.rrmm.yinduo.player.EqPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class EqCoreTest {
    /** 给一个频率的正弦，量出过均衡器后的增益（dB）。 */
    private fun gainDb(freq: Double, gains: FloatArray, sr: Int = 44100): Double {
        val core = EqCore(sr, gains, 1)
        var inSq = 0.0; var outSq = 0.0
        for (i in 0 until sr * 2) {
            val x = 0.25 * sin(2 * PI * freq * i / sr)
            val y = core.process(x, 0)
            if (i >= sr) { inSq += x * x; outSq += y * y }   // 丢掉前 1 秒的起振
        }
        return 20 * log10(sqrt(outSq / inSq))
    }

    @Test fun flatIsBypass() {
        assertTrue(EqCore(44100, EqPreset.FLAT.gains, 2).flat)
        assertEquals(0.0, gainDb(1000.0, EqPreset.FLAT.gains), 0.01)
    }

    @Test fun singleBandBoostAndHeadroom() {
        val g = FloatArray(10); g[5] = 6f   // 只推 1k +6dB；整体压 3dB 防削波
        assertEquals(3.0, gainDb(1000.0, g), 0.2)
        assertEquals(-3.0, gainDb(60.0, g), 0.3)
    }

    @Test fun cutBand() {
        val g = FloatArray(10); g[5] = -6f
        assertEquals(-6.0, gainDb(1000.0, g), 0.2)
        assertEquals(0.0, gainDb(31.0, g), 0.3)
    }

    @Test fun bassPresetLiftsLowsOverHighs() {
        val low = gainDb(62.0, EqPreset.BASS.gains); val high = gainDb(8000.0, EqPreset.BASS.gains)
        assertTrue("低频应比高频高 6dB 以上：$low vs $high", low - high > 6)
    }
}
