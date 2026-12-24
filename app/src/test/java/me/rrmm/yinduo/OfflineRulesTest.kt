package me.rrmm.yinduo

import me.rrmm.yinduo.data.OfflineRules
import me.rrmm.yinduo.data.Probed
import me.rrmm.yinduo.data.RowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRulesTest {
    private val names = mapOf("qishui" to "汽水", "qq" to "QQ", "netease" to "网易云")
    private fun st(lit: List<String>, downloaded: Boolean = false, loggedIn: Boolean = false, blocked: String? = null,
                   rerouted: String? = null, probed: List<Probed>? = null) =
        OfflineRules.rowState("qishui", "汽水", loggedIn, lit, downloaded, blocked, rerouted, probed) { names[it] ?: it }

    @Test fun ownLitIsNormal() = assertEquals(RowState.Normal, st(listOf("qq", "qishui"), blocked = "旧结论"))

    @Test fun loggedOutBeforeProbeIsGrey() {
        val s = st(listOf("qq"))
        assertEquals("汽水未登录", s.note); assertTrue(s.isGrey)
        assertEquals("汽水已关闭", st(listOf("qq"), loggedIn = true).note)
    }

    @Test fun probedPicksFirstLitPlayable() {
        val s = st(listOf("netease", "qq"), probed = listOf(Probed("qq", true, true), Probed("netease", true, true)))
        assertEquals("改用网易云", s.note); assertFalse(s.isGrey)
    }

    @Test fun probedNothing() {
        assertEquals("汽水未登录，别家没有这首", st(listOf("qq"), probed = listOf(Probed("qq", false, false))).note)
        assertEquals("汽水未登录，别家也放不了", st(listOf("qq"), probed = listOf(Probed("qq", false, true))).note)
    }

    @Test fun downloadedStaysPlayable() {
        val s = st(emptyList(), downloaded = true)
        assertEquals("来源已退出", s.note); assertFalse(s.isGrey)
    }

    @Test fun noPlatformIsBlocked() = assertTrue(st(emptyList()) is RowState.Blocked)

    @Test fun reroutedToPlatformThatWentDark() = assertTrue(st(listOf("qq"), rerouted = "netease") is RowState.OffUnknown)

    @Test fun failureSkipsBlockedAndStops() {
        assertEquals(OfflineRules.Skip.Next(3), OfflineRules.afterFailure(0, 5, 1) { it in 1..2 })
        assertEquals(OfflineRules.Skip.End, OfflineRules.afterFailure(0, 3, 1) { true })
        assertEquals(OfflineRules.Skip.Stop, OfflineRules.afterFailure(0, 5, 3) { false })
    }

    @Test fun queueDropsBlocked() {
        val b = RowState.Blocked("x"); val n = RowState.Normal
        assertEquals(listOf(1, 3) to 1, OfflineRules.keepInQueue(listOf(b, n, b, n), 3))
        assertNull(OfflineRules.keepInQueue(listOf(b, n), 0))
        assertEquals(listOf(0, 1) to 0, OfflineRules.pruneQueue(listOf(b, n, b), 0))
    }
}
