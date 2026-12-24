package me.rrmm.yinduo

import me.rrmm.yinduo.ui2.ExploreState
import org.junit.Assert.assertEquals
import org.junit.Test

/** 发现页纯函数，对照 iOS YDAggExploreRules 的单测口径。 */
class ExploreRulesTest {
    @Test fun hotChartIndexPicksOverallHot() {
        assertEquals(1, ExploreState.hotChartIndex(listOf("飙升榜", "热歌榜", "新歌榜")))
        assertEquals(2, ExploreState.hotChartIndex(listOf("抖音热歌榜", "欧美热歌榜", "热歌榜")))
        assertEquals(null, ExploreState.hotChartIndex(listOf("飙升榜", "新歌榜")))
        assertEquals(1, ExploreState.hotChartIndex(listOf("新歌榜", "巅峰榜·流行指数")))
    }

    @Test fun mergeHotScoresByPlatformsAndRank() {
        val m = ExploreState.mergeHot(listOf("a" to listOf("x", "y", "z"), "b" to listOf("y", "w")), depth = 3) { it }
        // y：a 第 2(2 分) + b 第 1(3 分) = 5；x：3；w：2；z：1
        assertEquals(listOf("y", "x", "w", "z"), m.map { it.first })
        assertEquals(listOf("a", "b"), m[0].second); assertEquals(listOf(2, 1), m[0].third)
    }

    @Test fun mergeHotTieBreaksByBestRankThenOrder() {
        val m = ExploreState.mergeHot(listOf("a" to listOf("p", "q"), "b" to listOf("r", "s")), depth = 2) { it }
        assertEquals(listOf("p", "r", "q", "s"), m.map { it.first })
    }

    @Test fun orderChipsPinsThenCount() {
        assertEquals(listOf("推荐歌单", "热门歌单", "华语", "流行", "官方"),
            ExploreState.orderChips(listOf("推荐歌单" to 3, "官方" to 1, "华语" to 2, "热门歌单" to 1, "流行" to 2, "华语" to 9)))
    }

    @Test fun playCount() {
        assertEquals("999", ExploreState.playCountText(999))
        assertEquals("1万", ExploreState.playCountText(10_000))
        assertEquals("1.2万", ExploreState.playCountText(12_345))
        assertEquals("3亿", ExploreState.playCountText(300_000_000))
    }
}
