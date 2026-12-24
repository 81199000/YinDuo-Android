package me.rrmm.yinduo.data

/** 一首歌在当前登录状态下的样子（iOS YDAggRowState）：行置灰、进不进队列、跳不跳都看它。 */
sealed class RowState {
    /** 本家亮着：照常。 */
    data object Normal : RowState()
    /** 本家灭了，改用这家放。 */
    data class Rerouted(val name: String) : RowState()
    /** 本家灭了，还没查完别家。置灰，点了会去别家找。 */
    data class OffUnknown(val why: String) : RowState()
    /** 本家灭了，别家也没有 / 放不了。置灰，不进队列。 */
    data class Blocked(val why: String) : RowState()
    /** 已下载，来源平台退出了：本地照放。 */
    data class LocalOnly(val why: String) : RowState()

    val isGrey get() = this is OffUnknown || this is Blocked
    val note: String? get() = when (this) {
        is Normal -> null
        is Rerouted -> "改用$name"
        is OffUnknown -> why
        is Blocked -> why
        is LocalOnly -> why
    }
}

/** 本家灭了又没有别家可用。settled = 已经问过别家，可以判死。 */
class OfflineUnavailable(message: String, val settled: Boolean) : Exception(message)

/** 问过某一家的结果：listed = 找到了这首，playable = 能放完整版。 */
data class Probed(val platform: String, val playable: Boolean, val listed: Boolean)

/** iOS YDAggPlayability：平台退出 / 关掉之后，列表和队列怎么处理那家的歌。「亮着」= 已登录且没关掉。 */
object OfflineRules {
    /** 连续几首放不了就停。 */
    const val MAX_FAIL_STREAK = 3
    const val LOCAL_NOTE = "来源已退出"

    fun offReason(name: String, loggedIn: Boolean) = if (loggedIn) "${name}已关闭" else "${name}未登录"

    fun rowState(own: String, ownName: String, ownLoggedIn: Boolean, lit: List<String>, downloaded: Boolean,
                 blocked: String?, rerouted: String?, probed: List<Probed>?, name: (String) -> String): RowState {
        if (own in lit) return RowState.Normal
        if (downloaded) return RowState.LocalOnly(LOCAL_NOTE)
        if (rerouted != null && rerouted in lit) return RowState.Rerouted(name(rerouted))
        val why = offReason(ownName, ownLoggedIn)
        if (blocked != null) return RowState.Blocked(blocked)
        if (lit.isEmpty()) return RowState.Blocked(why)
        if (probed == null) return RowState.OffUnknown(why)
        val mine = probed.filter { it.platform in lit }
        lit.firstOrNull { p -> mine.any { it.platform == p && it.playable } }?.let { return RowState.Rerouted(name(it)) }
        return RowState.Blocked(if (mine.any { it.listed }) "$why，别家也放不了" else "$why，别家没有这首")
    }

    sealed class Skip {
        data class Next(val index: Int) : Skip()
        data object Stop : Skip()
        data object End : Skip()
    }

    /** 第 i 首放不了（streak 算上这首）：到上限就停；否则去下一首没被判死的。 */
    fun afterFailure(i: Int, count: Int, streak: Int, blocked: (Int) -> Boolean): Skip {
        if (streak >= MAX_FAIL_STREAK) return Skip.Stop
        return (i + 1 until count).firstOrNull { !blocked(it) }?.let { Skip.Next(it) } ?: Skip.End
    }

    /** 放一组歌：判死的不进队列。返回留下的下标和新起点；点的那首本身判死 = null。 */
    fun keepInQueue(states: List<RowState>, start: Int): Pair<List<Int>, Int>? {
        if (start !in states.indices || states[start] is RowState.Blocked) return null
        val kept = states.indices.filter { states[it] !is RowState.Blocked }
        return kept to kept.indexOf(start)
    }

    /** 退出后整理队列：正在放的不动，判死的移出。返回留下的下标和当前这首的新位置。 */
    fun pruneQueue(states: List<RowState>, current: Int): Pair<List<Int>, Int> {
        val kept = states.indices.filter { it == current || states[it] !is RowState.Blocked }
        return kept to kept.indexOf(current).coerceAtLeast(0)
    }
}
