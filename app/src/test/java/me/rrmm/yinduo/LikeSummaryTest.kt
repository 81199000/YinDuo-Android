package me.rrmm.yinduo

import me.rrmm.yinduo.data.likeSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class LikeSummaryTest {
    private val n = mapOf("qq" to "QQ", "netease" to "网易云", "kugou" to "酷狗", "bodian" to "波点")
    private fun s(liked: Boolean, ok: List<String> = emptyList(), missing: List<String> = emptyList(), failed: Map<String, String> = emptyMap()) =
        likeSummary(liked, ok, missing, failed) { n[it] ?: it }

    @Test fun reportsEveryPlatform() = assertEquals("已收藏：QQ、网易云 · 酷狗没有这首 · 波点失败：超时",
        s(true, listOf("qq", "netease"), listOf("kugou"), mapOf("bodian" to "超时")))
    @Test fun cancel() = assertEquals("已取消：QQ", s(false, listOf("qq")))
    @Test fun nobody() = assertEquals("没有已登录的平台", s(true))
}
