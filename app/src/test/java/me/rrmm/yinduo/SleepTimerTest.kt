package me.rrmm.yinduo

import me.rrmm.yinduo.player.SleepTimer
import me.rrmm.yinduo.player.SleepTimer.Phase
import me.rrmm.yinduo.player.SleepTimerChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
    @Test fun timed15() {
        val t = SleepTimer(SleepTimerChoice.M15, 0.0)
        var o = t.tick(10.0, 200.0)
        assertEquals(Phase.RUNNING, o.phase); assertEquals(1f, o.gain); assertEquals(890.0, o.remaining!!, 0.001)
        o = t.tick(900.0 - 90, 200.0)               // 最后 3 分钟淡出，剩一半 → 0.25
        assertEquals(Phase.FADING, o.phase); assertEquals(0.25f, o.gain, 0.001f)
        o = t.tick(900.0, 200.0)
        assertTrue(o.pauseNow); assertEquals(Phase.DIMMING, o.phase); assertEquals(1.0, o.light, 0.001)
        o = t.tick(915.0, null)                     // 30 秒渐暗到一半
        assertEquals(0.5, o.light, 0.001); assertFalse(o.pauseNow); assertFalse(o.releaseNow)
        o = t.tick(930.0, null)
        assertTrue(o.releaseNow); assertEquals(Phase.DONE, o.phase); assertEquals(0.0, o.light, 0.001)
        assertFalse(t.tick(931.0, null).releaseNow) // 只发一次
    }

    @Test fun endOfSong() {
        val t = SleepTimer(SleepTimerChoice.END_OF_SONG, 0.0)
        var o = t.tick(0.0, 100.0)
        assertEquals(Phase.RUNNING, o.phase); assertEquals(99.6, o.remaining!!, 0.001)
        o = t.tick(94.0, 6.4)                       // 最后 12 秒才淡：剩 6 秒 → 0.25
        assertEquals(Phase.FADING, o.phase); assertEquals(0.25f, o.gain, 0.001f)
        o = t.tick(96.0, null)                      // 暂停中：倒计时冻住，不会到点
        assertEquals(Phase.FADING, o.phase); assertFalse(o.pauseNow)
        o = t.tick(97.0, 200.0)                     // 切到下一首了 = 上一首放完，到点
        assertTrue(o.pauseNow)
    }

    @Test fun noTimerNeverStops() {
        val t = SleepTimer(SleepTimerChoice.NONE, 0.0)
        val o = t.tick(99999.0, 3.0)
        assertEquals(Phase.RUNNING, o.phase); assertNull(o.remaining); assertEquals(1f, o.gain)
    }

    @Test fun askRules() {
        assertTrue(SleepTimer.shouldAsk(true, true, true, "2026-12-20", "2026-12-21", false))
        assertFalse(SleepTimer.shouldAsk(true, true, true, "2026-12-21", "2026-12-21", false))   // 今晚弹过
        assertFalse(SleepTimer.shouldAsk(true, false, true, "", "2026-12-21", false))            // 没充电
        assertFalse(SleepTimer.shouldAsk(false, true, true, "", "2026-12-21", false))            // 不是夜里
        assertFalse(SleepTimer.shouldAsk(true, true, true, "", "2026-12-21", true))              // 已在睡眠
        // 凌晨 2 点算前一天晚上
        val cal = java.util.Calendar.getInstance().apply { set(2026, 11, 22, 2, 0, 0) }
        assertEquals("2026-12-21", SleepTimer.nightKey(cal.timeInMillis))
    }
}
