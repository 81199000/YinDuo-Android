package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.bodian.BodianApi
import me.rrmm.yinduo.net.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BodianTest {
    @Test fun lyricWordsAndTranslation() {
        // [kuwo:013] 八进制 = 11，两个系数都是 1：起点 |a+b|/2，时长 |a-b|/2
        val r = BodianApi.parseLyric("[kuwo:013]\n[00:10.000]<400,-400>Hi<1000,200>yo\n[00:10.000]<0,0>你好\n[00:12.500]<200,-200>ok")
        assertEquals(listOf("Hiyo", "ok"), r.map { it.text })
        assertEquals("你好", r[0].translation); assertNull(r[1].translation)
        assertEquals(10_000L, r[0].words[0].startMs); assertEquals(400L, r[0].words[0].durMs)
        assertEquals(10_600L, r[0].words[1].startMs); assertEquals(400L, r[0].words[1].durMs)
    }

    @Test fun idsRejectJunk() {
        assertEquals("123", BodianApi.id("123")); assertNull(BodianApi.id("0123")); assertNull(BodianApi.id("1a")); assertNull(BodianApi.id(null))
    }

    /** 匿名只读：搜索、榜单、歌词、出码；不登录、不写。 */
    @Test fun anonymousCatalog() = runBlocking {
        assumeTrue(System.getProperty("yinduo.live", "true") == "true")
        val api = BodianApi(MemoryStore())
        val songs = api.search("Someone Like You Adele", 5)
        assertTrue(songs.any { it.durationMs > 60_000 && it.artistText.contains("Adele") })
        val charts = api.charts(); assertTrue(charts.size > 5)
        assertTrue(api.chartSongs(charts.first().id, 10).isNotEmpty())
        assertTrue(api.lyrics(songs.first().id).size > 5)
        assertTrue(api.recommendPlaylists().isNotEmpty()); assertTrue(api.hotWords().isNotEmpty())
        assertTrue(api.categoryPlaylists(88, 1).first.isNotEmpty())
        assertTrue(api.comments("2238175", false, 0).items.isNotEmpty())
        val home = api.homeRows(); println("bd home " + home.joinToString { "${it.type}:歌单${it.lists.size}/歌${it.songs.size}" }); assertTrue(home.isNotEmpty())
        home.flatMap { it.lists }.firstOrNull { it.id.startsWith("ai:") }?.let { val n = api.playlistSongs(it.id).size; println("bd ai $n"); assertTrue(n > 0) }
        val qr = api.qrCode(); assertEquals(BodianApi.QrState.Waiting, api.poll(qr)); assertFalse(api.isLoggedIn)
    }
}
