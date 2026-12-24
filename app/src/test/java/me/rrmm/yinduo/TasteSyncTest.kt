package me.rrmm.yinduo

import me.rrmm.yinduo.data.TasteSync
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.TimeZone

/** 导出给池音的 JSON：文件名、来源标签、结构（照 iOS TasteSync / AggTasteExporter.sourceLabel）。 */
class TasteSyncTest {
    private val cst = TimeZone.getTimeZone("Asia/Shanghai")
    private val at = Date(1_797_000_000_000L)   // 2026-12-11 … UTC

    @Test fun fileNameStripsBadCharsAndStamps() {
        assertEquals("音多歌单-汽水-20261211-2240.json", TasteSync.fileName("汽水", at, cst))
        assertEquals("音多歌单-AB-20261211-2240.json", TasteSync.fileName(" A/B:* ", at, cst))
        assertEquals("音多歌单-20261211-2240.json", TasteSync.fileName("", at, cst))
    }

    @Test fun sourceLabelRules() {
        assertEquals("", TasteSync.sourceLabel(emptyList()))
        assertEquals("网易云", TasteSync.sourceLabel(listOf("网易云", "网易云")))
        assertEquals("融合+QQ音乐", TasteSync.sourceLabel(listOf("融合", "QQ音乐", "融合")))
        assertEquals("网易云等3家", TasteSync.sourceLabel(listOf("网易云", "QQ音乐", "汽水")))
    }

    @Test fun encodeMatchesSnapshotShape() {
        val lists = listOf(
            TasteSync.TasteList("liked:1", "网易云 · 我喜欢的音乐", listOf(TasteSync.TasteSong("爱的代价", "李宗盛", "我们就是这样/\"Q\""),
                TasteSync.TasteSong("晴天", "周杰伦", "叶惠美", "TW-ABC")), "我的喜欢", "netease"),
            TasteSync.TasteList("fusion:hot", "热歌合榜（各家热歌榜去重）", listOf(TasteSync.TasteSong("a\nb", "x")), "融合推荐", ""),
        )
        val txt = TasteSync.encode(lists, "音多", at)
        assertTrue(txt.contains("我们就是这样/\\\"Q\\\""))          // 斜杠不转义、引号转义
        assertTrue(txt.contains("\"writer\" : \"音多\""))
        assertFalse(txt.contains("MUSIC_U") || txt.contains("cookie"))
        val o = JSONObject(txt)                                    // 合法 JSON
        assertEquals("2026-12-11T14:40:00Z", o.getString("updatedAt"))
        val l = o.getJSONArray("lists")
        assertEquals(2, l.length())
        val first = l.getJSONObject(0)
        assertEquals(listOf("id", "name", "songs", "group", "platform"), first.keys().asSequence().toList().sortedBy { txt.indexOf("\"$it\"") })
        assertEquals("TW-ABC", first.getJSONArray("songs").getJSONObject(1).getString("isrc"))
        assertFalse(first.getJSONArray("songs").getJSONObject(0).has("isrc"))
        assertEquals("a\nb", l.getJSONObject(1).getJSONArray("songs").getJSONObject(0).getString("title"))
        assertEquals("", l.getJSONObject(1).getString("platform"))
    }

    @Test fun groupOrder() {
        assertEquals(listOf("我的喜欢", "我的歌单", "排行榜", "其他"), listOf("其他", "排行榜", "我的喜欢", "我的歌单").sortedBy { TasteSync.groupRank(it) })
    }
}
