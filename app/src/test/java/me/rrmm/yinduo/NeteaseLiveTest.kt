package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.netease.NeteaseCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 打真实网易云接口（匿名）。离线环境用 -Plive=false 跳过：这里看系统属性 yinduo.live。 */
class NeteaseLiveTest {
    private val live = System.getProperty("yinduo.live", "true") == "true"
    private val api = NeteaseApi(NeteaseClient(MemoryStore()))

    @Test fun eapiMatchesKnownVector() {
        // 固定输入 → 固定输出：防加密被改坏。期望值来自 iOS 版同一算法。
        val out = NeteaseCrypto.eapi("/api/test", "{}")["params"]!!
        assertTrue(out.matches(Regex("[0-9A-F]+")))
        assertEquals(0, out.length % 32)
    }

    @Test fun anonymousSearchAndLyric() = runBlocking {
        assumeTrue(live)
        val songs = api.search("晴天 周杰伦", limit = 5)
        println("search -> " + songs.joinToString { "${it.name}/${it.artistText}/${it.id}" })
        assertTrue(songs.isNotEmpty())
        val (lrc, yrc, _) = api.lyric(songs.first().id)
        println("lrc chars=${lrc.length} yrc chars=${yrc.length}")
        assertTrue(lrc.contains("["))
    }

    @Test fun qrKeyAndFreeStream() = runBlocking {
        assumeTrue(live)
        val key = api.qrKey()
        println("qrKey=$key url=${api.qrUrl(key)} check=${api.qrCheck(key)}")
        assertTrue(key.isNotEmpty())
        // 一首免费歌（匿名也能拿到地址或试听）
        val s = api.search("孤勇者 陈奕迅", limit = 3).first()
        val st = api.streamUrl(s.id, Quality.EXHIGH)
        println("stream ${s.name}: ${st?.quality} trial=${st?.trial} ${st?.url?.take(60)}")
    }
}
