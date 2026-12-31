package me.rrmm.yinduo

import me.rrmm.yinduo.player.ShortInterruption
import me.rrmm.yinduo.player.ShortInterruption.Next
import org.junit.Assert.assertEquals
import org.junit.Test

class ShortInterruptionTest {
    /** 每 300 毫秒问一次，返回第一个不是「等」的结果和时刻。 */
    private fun run(busy: (Long) -> Boolean): Pair<Next, Long> {
        val r = ShortInterruption(0); var t = 0L
        while (true) { t += ShortInterruption.STEP; val n = r.tick(t, busy(t)); if (n != Next.WAIT) return n to t }
    }

    @Test fun resumesAfterShortUse() { val (n, t) = run { it < 8_000 }; assertEquals(Next.RESUME, n); assert(t in 9_500..10_200) }
    @Test fun keepsQuietWhileOtherPlays() = assertEquals(Next.GIVE_UP, run { true }.first)
    @Test fun doesNotGrabBackBeforeOtherStarts() = assertEquals(Next.GIVE_UP, run { false }.first)
    @Test fun ownTailIsNotOther() = assertEquals(Next.GIVE_UP, run { it < 900 }.first)
    @Test fun gapBetweenSoundsIsNotEnd() { val (n, t) = run { it < 5_000 || it in 6_000..20_000 }; assertEquals(Next.RESUME, n); assert(t > 21_000) }
    @Test fun longUseGivesUp() = assertEquals(Next.GIVE_UP, run { it < 59_500 }.first)
}
