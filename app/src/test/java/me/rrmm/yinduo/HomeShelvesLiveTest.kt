package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.qishui.QishuiApi
import me.rrmm.yinduo.qq.QQMusicApi
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 今天页货架的免登录接口（iOS homeDiscovery / discoveryPlaylists / newSongs / discoveryRadios）。 */
class HomeShelvesLiveTest {
    private val live = System.getProperty("yinduo.live", "true") == "true"

    @Test fun neteaseShelves() = runBlocking {
        assumeTrue(live)
        val (lists, songs) = NeteaseApi(NeteaseClient(MemoryStore())).homeShelves()
        println("网易云 推荐歌单=${lists.size} 首个=${lists.firstOrNull()?.name}  热播/新歌=${songs.size} 首个=${songs.firstOrNull()?.name}")
        assertTrue(lists.isNotEmpty() || songs.isNotEmpty())
    }

    @Test fun qqShelves() = runBlocking {
        assumeTrue(live)
        val api = QQMusicApi(MemoryStore())
        val lists = api.discoveryPlaylists(); val songs = api.newSongs()
        println("QQ 推荐歌单=${lists.size} 首个=${lists.firstOrNull()?.name}  新歌=${songs.size} 首个=${songs.firstOrNull()?.name}")
        assertTrue(lists.isNotEmpty()); assertTrue(songs.isNotEmpty())
    }

    @Test fun qishuiRadios() = runBlocking {
        assumeTrue(live)
        val r = QishuiApi(MemoryStore()).discoveryRadios()
        println("汽水 电台=${r.size} ${r.take(4).joinToString { it.name + "/" + (it.desc ?: "-") + "/#" + (it.tint ?: "-") }}")
        assertTrue(r.isNotEmpty())
    }
}
