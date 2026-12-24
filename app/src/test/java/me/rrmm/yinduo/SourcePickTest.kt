package me.rrmm.yinduo

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.data.SourcePick
import me.rrmm.yinduo.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePickTest {
    private val order = listOf(Platform.NETEASE, Platform.QQ, Platform.KUGOU)
    private fun pick(max: Int = 4, wait: Long = 400, hard: Long = 1200, probe: suspend (Platform) -> Int?) =
        runBlocking { SourcePick.best(order, max, { it: Int -> it }, wait, hard, probe) }

    @Test fun higherTierWins() =
        assertEquals(Platform.KUGOU to 3, pick { when (it) { Platform.NETEASE -> 2; Platform.QQ -> null; else -> 3 } })

    @Test fun sameTierFollowsOrder() =
        assertEquals(Platform.NETEASE to 3, pick { if (it == Platform.NETEASE) { delay(80); 3 } else 3 })

    @Test fun errorCountsAsMissing() =
        assertEquals(Platform.QQ to 1, pick { if (it == Platform.QQ) 1 else error("放不了") })

    @Test fun topTierReturnsAtOnce() {
        val t0 = System.nanoTime()
        assertEquals(Platform.NETEASE to 3, pick(max = 3, wait = 3000) { if (it == Platform.NETEASE) 3 else { delay(2500); 3 } })
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1500)
    }

    @Test fun slowBetterSourceIsNotWaitedForever() =
        assertEquals(Platform.QQ to 2, pick { when (it) { Platform.QQ -> 2; Platform.KUGOU -> { delay(5000); 4 }; else -> null } })

    @Test fun nothingInTimeKeepsWaitingForFirst() =
        assertEquals(Platform.KUGOU to 2, pick { if (it == Platform.KUGOU) { delay(700); 2 } else null })

    @Test fun noneAvailable() = assertNull(pick { null })
}
