package me.rrmm.yinduo

import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.WarmEntry
import me.rrmm.yinduo.player.WarmRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WarmRulesTest {
    private fun e(id: String, at: Long, bytes: Long = 10, home: Platform = Platform.NETEASE, from: Platform = home) =
        WarmEntry(Song(home, id, id, emptyList(), "", null, null, 0), from, "lossless", emptyList(), "$id.audio", bytes, at)

    @Test fun evictsOldestByCountAndBytes() {
        val all = (1..5).map { e("$it", it.toLong()) }
        val (keep, drop) = WarmRules.evict(all, maxCount = 3)
        assertEquals(listOf("5", "4", "3"), keep.map { it.song.id }); assertEquals(listOf("2", "1"), drop.map { it.song.id })
        assertEquals(listOf("5", "4"), WarmRules.evict(all, maxBytes = 25).first.map { it.song.id })
    }

    @Test fun startPickAvoidsLatest() {
        assertNull(WarmRules.startPick(emptyList(), Random(1)))
        assertEquals("1", WarmRules.startPick(listOf(e("1", 1)), Random(1))!!.song.id)
        val all = (1..4).map { e("$it", it.toLong()) }
        repeat(50) { assertNotEquals("4", WarmRules.startPick(all, Random(it))!!.song.id) }
        assertTrue(WarmRules.startBackup(all, "netease:2", Random(1)).none { it.song.id == "2" })
    }

    @Test fun usableNeedsBothPlatformsLit() {
        val borrowed = e("1", 1, home = Platform.NETEASE, from = Platform.QQ)
        assertEquals(0, WarmRules.usable(listOf(borrowed), setOf(Platform.NETEASE)).size)
        assertEquals(1, WarmRules.usable(listOf(borrowed), setOf(Platform.NETEASE, Platform.QQ)).size)
    }

    @Test fun safeNamesDoNotCollide() {
        assertNotEquals(WarmRules.safeName("qishui:1"), WarmRules.safeName("qishui_1"))
        assertTrue(WarmRules.safeName("qq:a/../b").none { it == '/' || it == '.' || it == ':' })
    }
}
