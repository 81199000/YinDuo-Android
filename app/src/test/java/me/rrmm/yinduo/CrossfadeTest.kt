package me.rrmm.yinduo

import me.rrmm.yinduo.player.CrossfadeChoice
import me.rrmm.yinduo.player.CrossfadeCurve
import me.rrmm.yinduo.player.CrossfadePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 照 iOS scripts/test-crossfade.sh 的核心断言。 */
class CrossfadeTest {
    @Test fun choice() {
        assertEquals(CrossfadeChoice.S2, CrossfadeChoice.of(null))
        assertEquals(CrossfadeChoice.OFF, CrossfadeChoice.of(0))
        assertEquals(0.0, CrossfadeChoice.OFF.manualSeconds, 0.0)
        assertEquals(0.4, CrossfadeChoice.S8.manualSeconds, 0.0)
        assertEquals(0.4, CrossfadeChoice.SHORT.naturalSeconds, 0.0)
        assertEquals("2s", CrossfadeChoice.S2.title)
    }

    @Test fun equalPower() {
        for (i in 0..20) {
            val p = i / 20.0
            val a = CrossfadeCurve.fadeIn(p); val b = CrossfadeCurve.fadeOut(p)
            assertEquals(1.0, a * a + b * b, 1e-9)
        }
        assertEquals(0.5, CrossfadeCurve.value(1.0, 0.5, 1.0), 1e-9)
        assertEquals(1.0, CrossfadeCurve.value(1.0, 0.0, 0.0), 1e-9)
    }

    @Test fun plan() {
        // 4 分钟歌、2s 档：剩 3s 不起，剩 2s 起 2s，剩 0.1s 太晚
        assertNull(CrossfadePlan.naturalStart(3.0, 240.0, 2.0, false))
        assertEquals(2.0, CrossfadePlan.naturalStart(2.0, 240.0, 2.0, false)!!, 1e-9)
        assertNull(CrossfadePlan.naturalStart(0.1, 240.0, 2.0, false))
        // 睡眠定时收音量时不做；关档不做
        assertNull(CrossfadePlan.naturalStart(2.0, 240.0, 2.0, true))
        assertNull(CrossfadePlan.naturalStart(2.0, 240.0, 0.0, false))
        // 下一首还没取好不起，让这首自己放完
        assertNull(CrossfadePlan.naturalStart(2.0, 240.0, 2.0, false, nextReady = false))
        // 8 秒片段配 8s 档：最多四分之一 = 2s
        assertEquals(2.0, CrossfadePlan.effectiveSeconds(8.0, 8.0), 1e-9)
        assertEquals(0.4, CrossfadePlan.effectiveSeconds(8.0, 1.0), 1e-9)
    }
}
