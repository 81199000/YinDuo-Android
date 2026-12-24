package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.qq.QQMusicApi
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class QQLiveTest {
    private val live = System.getProperty("yinduo.live", "true") == "true"
    private val api = QQMusicApi(MemoryStore())

    @Test fun hash5381() { assertTrue(QQMusicApi.hash5381("") == 5381) }

    @Test fun searchLyricStream() = runBlocking {
        assumeTrue(live)
        val songs = api.search("稻香 周杰伦", limit = 5)
        println("qq search -> " + songs.joinToString { "${it.name}/${it.artistText}/${it.id}/media=${it.mediaMid}" })
        assertTrue(songs.isNotEmpty())
        val (lrc, tr) = api.lyric(songs.first().id)
        println("qq lrc chars=${lrc.length} trans=${tr.length} head=${lrc.take(40).replace("\n"," ")}")
        val free = api.search("孤勇者 陈奕迅", limit = 3).first()
        val st = api.streamUrl(free, Quality.EXHIGH)
        println("qq stream ${free.name}: ${st?.quality} ${st?.url?.take(80)}")
        val rec = api.recommendSongs(10)
        println("qq rec -> " + rec.take(5).joinToString { it.name })
        assertTrue(rec.isNotEmpty())
        var ok = 0
        for (s in rec.filter { !it.vip }.take(6)) {
            val r = api.streamUrl(s, Quality.EXHIGH)
            if (r != null) ok++
            println("qq free ${s.name} vip=${s.vip} -> ${r?.quality} ${r?.url?.take(70)}")
        }
        println("qq free stream ok=$ok")
    }

    /** 主搜索被风控（2001）时的兜底：联想接口拿 mid + 歌曲信息接口补全。 */
    @Test fun smartboxFallback() = runBlocking {
        assumeTrue(live)
        val songs = api.smartboxSearch("成都 赵雷", 5)
        println("qq smartbox -> " + songs.joinToString { "${it.name}/${it.artistText}/${it.id}/media=${it.mediaMid}/${it.durationMs}" })
        val s = songs.first()
        assertTrue(s.name == "成都" && s.artistText.contains("赵雷"))
        assertTrue("要有时长和 media_mid 才能对歌、取流", s.durationMs > 0 && !s.mediaMid.isNullOrEmpty())
    }
}
