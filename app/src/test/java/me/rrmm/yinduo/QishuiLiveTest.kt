package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.data.SongMatcher
import me.rrmm.yinduo.model.Artist
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.qishui.QishuiApi
import me.rrmm.yinduo.qishui.QishuiLogin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class QishuiLiveTest {
    private val live = System.getProperty("yinduo.live", "true") == "true"
    private val api = QishuiApi(MemoryStore())

    private fun song(p: Platform, name: String, artist: String, ms: Long, album: String = "") =
        Song(p, name, name, listOf(Artist("", artist)), album, null, null, ms)

    @Test fun matcher() {
        val q = song(Platform.QISHUI, "晴天", "周杰伦", 269_000, "叶惠美")
        assertEquals("晴天", SongMatcher.best(q, listOf(
            song(Platform.NETEASE, "晴天 (Live)", "周杰伦", 269_500),
            song(Platform.NETEASE, "晴天", "舟子", 269_000),
            song(Platform.NETEASE, "晴天", "周杰伦", 280_000),
            song(Platform.NETEASE, "晴天", "周杰伦", 270_200),
        ))?.name)
        assertNull(SongMatcher.best(q, listOf(song(Platform.QQ, "晴天 伴奏", "周杰伦", 269_000))))
        assertEquals("晴天", SongMatcher.stripped("晴天（钢琴版） - Remaster"))
    }

    @Test fun krc() {
        val l = QishuiApi.parseKrc("[1000,2000]<0,500,0>你<500,500,0>好\n[3000,1000]<0,1000,0>呀")
        assertEquals(listOf("你好", "呀"), l.map { it.text })
        assertEquals(1500L, l[0].words[1].startMs)
    }

    @Test fun helpers() {
        assertEquals("""{"a":"x/y","b":[1,{"c":true}]}""", QishuiApi.sortedJson(JSONObject("""{"b":[1,{"c":true}],"a":"x/y"}""")))
        assertEquals(listOf("周杰伦", "晴天"), QishuiApi.keywordTexts(JSONObject("""{"sugs":[{"word":"周杰伦"},{"word":"晴"},{"query":"晴天"}]}"""), "晴"))
        val v = QishuiLogin.verificationParameters("""{"token":"t","code":"1","obj":{"k":1}}""")
        assertEquals(mapOf("code" to "1", "obj" to """{"k":1}"""), v)
        assertEquals("sessionid=abc;", QishuiApi.accountCookie(mapOf("sessionid" to "abc")))
        assertNull(QishuiApi.mediaURL("https://evil.com/a.mp3"))
        assertTrue(QishuiApi.mediaURL("https://v3-luna.douyinvod.com/x.m4a") != null)
    }

    /** 不登录能走的接口：榜单 → 歌 → 歌词 → 播放流（统计普通 / 加密）。 */
    @Test fun anonymousLive(): Unit = runBlocking {
        assumeTrue(live)
        val charts = api.charts()
        println("qishui charts -> " + charts.joinToString { "${it.name}/${it.id}" })
        assertTrue(charts.isNotEmpty())
        val songs = api.chartSongs(charts.first().id)
        println("qishui chart songs=${songs.size} head=" + songs.take(3).joinToString { "${it.name}/${it.artistText}/${it.durationMs}" })
        assertTrue(songs.isNotEmpty())
        val ly = api.lyrics(songs.first().id)
        println("qishui lyric lines=${ly.size} words=${ly.firstOrNull()?.words?.size} trans=${ly.count { it.translation != null }}")
        var plain = 0; var enc = 0; var fail = 0
        for (s in songs.take(8)) {
            val r = runCatching { api.streams(s.id) }
            r.onSuccess { st -> if (st.any { !it.encrypted }) plain++ else enc++ }.onFailure { fail++; println("  ${s.name}: ${it.message}") }
        }
        println("qishui anon streams(8): plain=$plain encrypted-only=$enc fail=$fail")
        // 换源命中率：网易云 / QQ 匿名搜索，按 SongMatcher 规则找同一首。
        val ne = me.rrmm.yinduo.netease.NeteaseApi(me.rrmm.yinduo.netease.NeteaseClient(MemoryStore()))
        val qq = me.rrmm.yinduo.qq.QQMusicApi(MemoryStore())
        var hit = 0
        for (s in songs.take(20)) {
            val alt = SongMatcher.findSubstitute(s) { p, kw -> runCatching { when (p) { Platform.NETEASE -> ne.search(kw); Platform.QQ -> qq.search(kw); else -> emptyList() } }.getOrDefault(emptyList()) }
            if (alt != null) hit++ else println("  no-sub: ${s.name}/${s.artistText}")
        }
        println("qishui substitute hit=$hit/20")
        runCatching { api.hotWords() }.onSuccess { println("qishui hot -> $it") }.onFailure { println("qishui hot fail: ${it.message}") }
        Unit
    }
}
