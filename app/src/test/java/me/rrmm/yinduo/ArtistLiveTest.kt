package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.qishui.QishuiApi
import me.rrmm.yinduo.qq.QQMusicApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 歌手页免登录接口（iOS YDAggArtist.albums / similar / detail / hotArtists 筛选）+ QQ 网页签名格式。 */
class ArtistLiveTest {
    private val live = System.getProperty("yinduo.live", "true") == "true"

    @Test fun neteaseArtist() = runBlocking {
        assumeTrue(live)
        val api = NeteaseApi(NeteaseClient(MemoryStore()))
        val id = "6452" // 周杰伦
        // 简介 / 相似 / 歌手榜要登录态 cookie（单测是空 cookie），在模拟器上实测；这里只验专辑
        val albums = api.artistAlbums(id)
        println("网易云 专辑=${albums.size} 首个=${albums.firstOrNull()?.let { it.name + "/" + it.year + "/" + it.size }}")
        assertTrue(albums.isNotEmpty())
    }

    @Test fun qqArtist() = runBlocking {
        assumeTrue(live)
        val api = QQMusicApi(MemoryStore())
        val mid = "0025NhlN2yWrP4" // 周杰伦
        val albums = api.singerAlbums(mid); val sim = runCatching { api.similarSingers(mid) }.getOrDefault(emptyList())
        val girls = api.singersPage(200, 1, 1); val p2 = api.singersPage(-100, -100, 2)
        println("QQ 专辑=${albums.size} 首个=${albums.firstOrNull()?.let { it.name + "/" + it.year + "/" + it.size }} 相似=${sim.take(3).map { it.name }} 内地女=${girls.size} 首个=${girls.firstOrNull()?.name} 第2页=${p2.size}")
        assertTrue(albums.isNotEmpty()); assertTrue(girls.isNotEmpty()); assertTrue(p2.isNotEmpty())
    }

    @Test fun qishuiArtistAlbums() = runBlocking {
        assumeTrue(live)
        val api = QishuiApi(MemoryStore())
        val a = runCatching { api.searchArtists("林俊杰").firstOrNull() }.getOrNull()   // 周杰伦在汽水上是 0 张专辑，不能拿来测
        assumeTrue("汽水搜歌手不可用（签名服务）", a != null); a!!
        // 汽水 PC 接口要签名服务；签名服务挂了（504）就跳过，不算失败
        val albums = runCatching { api.artistAlbums(a.id) }.getOrElse { e -> assumeTrue("签名服务不可用：$e", false); return@runBlocking }
        println("汽水 ${a.name} 专辑=${albums.size} 首个=${albums.firstOrNull()?.let { it.name + "/" + api.lastAlbumYears[it.id] + "/" + it.size }}")
        assertTrue(albums.isNotEmpty())
    }

    @Test fun zzcSignShape() {
        val s = QQMusicApi.zzcSign("{}".toByteArray())
        println("zzc 签名=$s")
        assertTrue(s.startsWith("zzc")); assertEquals(s, s.lowercase()); assertTrue(s.length in 30..45)
    }
}
