package me.rrmm.yinduo

import me.rrmm.yinduo.data.LikedMerge
import org.junit.Assert.assertEquals
import org.junit.Test

class LikedMergeTest {
    private data class S(val from: String, val title: String, val artist: String)
    private fun merge(vararg p: List<S>) = LikedMerge.merge(p.toList()) { LikedMerge.key(it.title, it.artist) }

    @Test fun keepsFirstPlatformAndOrder() {
        val a = S("qq", "Get Ready", "G Funk"); val b = S("qq", "晴天", "周杰伦")
        val dup = S("netease", "get ready", "GFunk"); val c = S("netease", "选择", "林子祥")
        assertEquals(listOf(a, b, c), merge(listOf(a, b), listOf(dup, c)))
    }
    @Test fun sameTitleOtherArtistStays() = assertEquals(2, merge(listOf(S("qq", "选择", "甲")), listOf(S("qq", "选择", "乙"))).size)
    @Test fun failedPlatformIsJustEmpty() = assertEquals(1, merge(emptyList(), listOf(S("qq", "选择", "甲"))).size)
}
