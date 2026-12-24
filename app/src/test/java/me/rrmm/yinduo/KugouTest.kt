package me.rrmm.yinduo

import kotlinx.coroutines.runBlocking
import me.rrmm.yinduo.kugou.KugouApi
import me.rrmm.yinduo.lyric.LyricParser
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.net.MemoryStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class KugouTest {
    @Test fun searchRow() {
        val s = KugouApi.song(JSONObject("""{"SongName":"<em>Hello</em>","SingerName":"A、B","FileHash":"AB12","HQFileHash":"CD","SQFileHash":"EF","MixSongID":"77","Audioid":"88","AlbumID":"5","AlbumName":"X","Duration":200,"PayType":3,"Image":"http://i.kg/{size}/a.jpg"}"""))!!
        assertEquals("Hello", s.name); assertEquals("A / B", s.artistText); assertEquals("ab12", s.id); assertEquals("77|cd|ef||88", s.mediaMid)
        assertEquals(200_000L, s.durationMs); assertTrue(s.vip); assertEquals("https://i.kg/400/a.jpg", s.cover); assertEquals(2, s.maxTier)
    }

    @Test fun playlistAndAlbumRows() {
        val p = KugouApi.song(JSONObject("""{"name":"A - Hello - Live.mp3","hash":"AB","mixsongid":9,"timelen":215000,"albuminfo":{"name":"X"},"singerinfo":[{"id":3,"name":"A"}]}"""))!!
        assertEquals("Hello - Live", p.name); assertEquals("A", p.artistText); assertEquals("3", p.artists[0].id); assertEquals(215_000L, p.durationMs); assertEquals("X", p.album)
        val a = KugouApi.song(JSONObject("""{"base":{"audio_name":"Hello","author_name":"A","album_audio_id":9,"album_id":5},"audio_info":{"hash_128":"AB","hash_flac":"EF","duration":215000},"album_info":{"album_name":"X"}}"""))!!
        assertEquals("Hello", a.name); assertEquals("9||ef||", a.mediaMid); assertEquals("5", a.albumId)
        assertEquals(null, KugouApi.song(JSONObject("""{"songname":"没有文件"}""")))
    }

    /** 匿名只读；不登录、不写。 */
    @Test fun anonymousCatalog() = runBlocking {
        assumeTrue(System.getProperty("yinduo.live", "true") == "true")
        val api = KugouApi(MemoryStore())
        val songs = api.search("Someone Like You Adele", 10); println("kg search " + songs.take(3).joinToString { "${it.name}/${it.artistText}/${it.durationMs}" })
        assertTrue(songs.any { it.durationMs > 60_000 && it.artistText.contains("Adele") })
        assertTrue(LyricParser.parse(api.lyric(songs.first())).size > 5)
        val charts = api.charts(); assertTrue(charts.size > 10)
        val top = api.chartSongs("8888", 50); println("kg top500 ${top.size} " + top.take(3).joinToString { "${it.name}/${it.artistText}/${it.durationMs}" })
        assertEquals(50, top.size); assertTrue(top.all { it.durationMs > 30_000 && it.artistText.isNotEmpty() })
        val lists = api.recommendPlaylists(); assertTrue(lists.isNotEmpty())
        val inList = api.playlistSongs(lists.first().id); println("kg playlist ${inList.size} " + inList.take(3).joinToString { "${it.name}/${it.artistText}/${it.durationMs}" })
        assertTrue(inList.isNotEmpty() && inList.all { it.durationMs > 1000 })
        // 逐项跑完再一起报，一个接口挂了不挡住后面的
        val bad = ArrayList<String>()
        suspend fun step(name: String, f: suspend () -> Boolean) {
            val r = runCatching { f() }; println("kg step $name ${r.fold({ if (it) "通过" else "结果不对" }, { "报错 ${it.message}" })}")
            if (r.getOrNull() != true) bad += name
        }
        step("网页歌单") { val web = api.sortedPlaylists(6); web.size > 10 && api.playlistSongs(web.first().id).isNotEmpty() }
        step("搜歌手") { api.searchArtists("Adele").isNotEmpty() }
        step("歌手歌曲") { api.artistSongs(api.searchArtists("Adele").first().id).size > 5 }
        step("歌手专辑") { api.artistAlbums("Adele").isNotEmpty() }
        step("专辑歌曲") { api.albumSongs(songs.first { it.albumId != null }.albumId!!).isNotEmpty() }
        step("热门歌手") { api.singers().size > 20 }
        step("歌手筛选") { api.singers(2, 2).isNotEmpty() }
        step("热搜") { api.hotWords().isNotEmpty() }
        step("联想") { api.suggest("adele").isNotEmpty() }
        // 同一首歌从榜单和搜索两条路拿到的评论编号要一致，不然会串到别的歌
        for (c in listOf(3, 1, 4)) step("卡片$c") { api.cardSongs(c).let { l -> l.size > 5 && l.all { it.durationMs > 30_000 && it.artistText.isNotEmpty() } } }
        step("新歌速递") { api.newSongs().let { l -> l.size > 5 && l.all { it.durationMs > 30_000 && it.artistText.isNotEmpty() } } }
        step("评论编号一致") { val t = top.first(); val q = api.search("${t.name} ${t.artistText}", 10).first { it.id == t.id }
            println("kg audio_id 榜单=${t.mediaMid?.substringAfterLast('|')} 搜索=${q.mediaMid?.substringAfterLast('|')}")
            t.mediaMid!!.substringAfterLast('|').let { it.isNotEmpty() && it == q.mediaMid?.substringAfterLast('|') } }
        step("歌单歌的评论编号") { inList.count { it.mediaMid!!.substringAfterLast('|').isNotEmpty() } == inList.size }
        step("评论") { val c = api.comments(top.first(), 0, 20); println("kg comments ${c.items.size}/${c.total} 时间=${c.items.firstOrNull()?.timeMs} 赞=${c.items.firstOrNull()?.likeCount}"); c.items.isNotEmpty() }
        // 匿名能放哪些由酷狗定，这里只看拿到的是什么，不当失败
        println("kg stream " + (top + inList).filter { !it.vip }.take(8).map { s -> runCatching { api.streamUrl(s, Quality.HIRES) }.fold({ "${it.quality}/试听=${it.trial}" }, { it.message }) })
        assertEquals(emptyList<String>(), bad)
        assertEquals(KugouApi.QrState.Waiting, api.poll(api.qrCode())); assertFalse(api.isLoggedIn)
    }
}
