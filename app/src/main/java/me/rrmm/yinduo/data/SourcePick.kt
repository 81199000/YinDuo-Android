package me.rrmm.yinduo.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rrmm.yinduo.model.Platform

/** 本家放不了时去别家挑音源（iOS YDAggSource.bestSource）：同时问，音质高的优先，同档按平台顺序。 */
object SourcePick {
    /** 自动选源最多等多久（iOS preferenceTimeout）。 */
    const val WAIT_MS = 2_500L
    /** 到点还一家都没有时，再等到这个上限（iOS offlineTimeout）。 */
    const val HARD_MS = 8_000L

    suspend fun <T : Any> best(
        order: List<Platform>, maxTier: Int, tier: (T) -> Int,
        waitMs: Long = WAIT_MS, hardMs: Long = HARD_MS, probe: suspend (Platform) -> T?,
    ): Pair<Platform, T>? {
        if (order.isEmpty()) return null
        // 单独的作用域：选定就走，不等还没回来的那几家
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val answers = Channel<Pair<Platform, T?>>(Channel.UNLIMITED)
        val got = LinkedHashMap<Platform, T?>()
        fun top(): Pair<Platform, T>? = got.mapNotNull { (p, v) -> v?.let { p to it } }
            .sortedWith(compareBy({ -tier(it.second) }, { order.indexOf(it.first) })).firstOrNull()
        /** 还没回来的都不可能排到第一名前面，就不用再等。 */
        fun decided(): Boolean {
            val t = top() ?: return false
            val k = tier(t.second)
            return order.filter { it !in got }.all { maxTier < k || maxTier == k && order.indexOf(it) > order.indexOf(t.first) }
        }
        suspend fun collect(ms: Long, done: () -> Boolean) {
            withTimeoutOrNull(ms) { while (got.size < order.size && !done()) { val (p, v) = answers.receive(); got[p] = v } }
        }
        try {
            order.forEach { p -> scope.launch { answers.send(p to runCatching { probe(p) }.getOrNull()) } }
            collect(waitMs) { decided() }
            if (top() == null) collect(hardMs - waitMs) { top() != null }
            return top()
        } finally { scope.cancel() }
    }
}
