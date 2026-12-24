package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.qishui.QishuiApi
import me.rrmm.yinduo.qq.QQEmoji
import me.rrmm.yinduo.qq.QQMusicApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 三家评论接口（匿名）打真实接口：有内容、能翻页、两页不重复。 */
class CommentsLiveTest {
    private val live = System.getProperty("yinduo.live", "true") == "true"

    @Test fun qqEmojiDecodes() {
        assertEquals("好听", QQEmoji.decode("好听[em]e999999[/em]"))
        assertTrue(QQEmoji.decode("[em]e400846[/em]").let { it.isNotEmpty() && !it.contains("[em]") })
    }

    @Test fun netease() = runBlocking {
        assumeTrue(live)
        val api = NeteaseApi(NeteaseClient(MemoryStore()))
        val id = api.search("晴天 周杰伦", limit = 3).first().id
        val hot = api.comments(id, latest = false, offset = 0)
        val p1 = api.comments(id, latest = true, offset = 0)
        val p2 = api.comments(id, latest = true, offset = 20)
        println("netease hot=${hot.items.size} total=${hot.total} more=${hot.more} | latest p1=${p1.items.size} p2=${p2.items.size} first=${hot.items.firstOrNull()?.content?.take(20)}")
        assertTrue(hot.items.isNotEmpty() && hot.total > 0)
        assertTrue(p1.items.isNotEmpty() && p2.items.isNotEmpty())
        assertTrue(p1.items.map { it.id }.intersect(p2.items.map { it.id }.toSet()).isEmpty())
    }

    @Test fun qq() = runBlocking {
        assumeTrue(live)
        val api = QQMusicApi(MemoryStore())
        val mid = api.search("稻香 周杰伦", limit = 3).first().id
        val p1 = api.comments(mid, 0)
        val p2 = api.comments(mid, 20)
        println("qq p1=${p1.items.size} total=${p1.total} more=${p1.more} p2=${p2.items.size} first=${p1.items.firstOrNull()?.content?.take(20)} nick=${p1.items.firstOrNull()?.nickname}")
        assertTrue(p1.items.isNotEmpty() && p1.total > 0)
        assertTrue(p2.items.isNotEmpty())
        assertTrue(p1.items.none { it.content.contains("[em]") })
    }

    @Test fun qishui() = runBlocking {
        assumeTrue(live)
        val api = QishuiApi(MemoryStore())
        // 搜索要走第三方签名服务（不稳），这里用不需要签名的榜单拿一首歌
        val id = api.chartSongs(api.charts().first().id).first().id
        val hot = api.comments(id, latest = false, offset = 0)
        val p2 = api.comments(id, latest = false, offset = 20)
        val latest = api.comments(id, latest = true, offset = 0)
        println("qishui hot=${hot.items.size} total=${hot.total} more=${hot.more} p2=${p2.items.size} latest=${latest.items.size} avatar=${hot.items.firstOrNull()?.avatar?.take(24)} t=${hot.items.firstOrNull()?.timeMs} first=${hot.items.firstOrNull()?.content?.take(20)}")
        assertTrue(hot.items.isNotEmpty())
        assertTrue(hot.items.map { it.id }.intersect(p2.items.map { it.id }.toSet()).isEmpty())
    }
}
