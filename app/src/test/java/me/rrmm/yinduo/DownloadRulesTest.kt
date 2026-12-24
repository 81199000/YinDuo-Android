package me.rrmm.yinduo

import me.rrmm.yinduo.model.Artist
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 下载纯函数（照 iOS YDDownload「纯函数」段 / scripts/test-download.sh）。 */
class DownloadRulesTest {
    private fun song(id: String, name: String = id) = Song(Platform.NETEASE, id, name, listOf(Artist("1", "a")), "", null, null, 200_000)
    private fun item(id: String, col: String?, at: Long, name: String = id) =
        Downloads.Item(song(id, name), "$id.flac", 10, "lossless", "flac", "", "netease", col, col?.let { "歌单$it" }, at)

    @Test fun formatByHeader() {
        assertEquals("flac", Downloads.format("fLaC\u0000\u0000".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("mp3", Downloads.format("ID3\u0004".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("mp3", Downloads.format(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte())))
        assertEquals("m4a", Downloads.format("\u0000\u0000\u0000\u0020ftypM4A ".toByteArray(Charsets.ISO_8859_1)))
        // 加密格式（mflac/mgg/汽水 等）头不是这几种 → 不碰
        assertNull(Downloads.format(byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x9A.toByte())))
        assertNull(Downloads.format(ByteArray(0)))
    }

    @Test fun noteText() {
        assertEquals("", Downloads.noteText("qq", "qq", false))
        assertEquals("无可用源", Downloads.noteText("qishui", "", true))
        assertEquals("该平台加密，已改用QQ", Downloads.noteText("qishui", "qq", true))
        assertEquals("网易云无可下载文件，已改用QQ", Downloads.noteText("netease", "qq", false))
    }

    @Test fun durationAndSize() {
        assertTrue(Downloads.durationMatches(201.5, 200.0))
        assertTrue(!Downloads.durationMatches(30.0, 200.0))   // 试听片段
        assertEquals(22_500_000L, Downloads.estimatedBytes(200_000, "lossless"))
        assertEquals("21.5 MB", Downloads.sizeText(22_500_000))
        assertEquals("1.5 GB", Downloads.sizeText(1_610_612_736))
        assertEquals("Hi-Res", Downloads.qualityName("hires"))
    }

    @Test fun groupsNewestListFirstSingleLast() {
        val g = Downloads.groupItems(listOf(item("1", "A", 1), item("2", "B", 5), item("3", null, 2, "b"), item("4", null, 3, "a"), item("5", "A", 2)))
        assertEquals(listOf("B", "A", "single"), g.map { it.id })
        assertEquals(listOf("1", "5"), g[1].items.map { it.song.id })
        assertEquals(listOf("a", "b"), g[2].items.map { it.song.name })   // 单曲按歌名
        assertEquals("单曲", g[2].name)
    }
}
