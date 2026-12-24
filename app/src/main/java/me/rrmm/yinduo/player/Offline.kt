package me.rrmm.yinduo.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.data.OfflineRules
import me.rrmm.yinduo.data.RowState
import me.rrmm.yinduo.data.SourcePick
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song

/**
 * 本家退出 / 关掉的歌：改用别家还是判死（iOS YDAggOffline）。列表行、待播清单、跳歌都看它。
 * 平台亮灭一变，之前的结论全清。只在主线程用。
 */
object Offline {
    /** 列表一屏几十首，别一口气把每首都搜一遍（每次亮灭变化重置）。 */
    private const val BUDGET = 24
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var repo: MusicRepository? = null
    private var lit by mutableStateOf<List<Platform>>(emptyList())
    private var loggedIn by mutableStateOf<Set<Platform>>(emptySet())
    /** 第几轮结论；晚到的旧结果据此丢掉。 */
    var gen by mutableIntStateOf(0)
        private set
    private val blocked = mutableStateMapOf<String, String>()
    private val rerouted = mutableStateMapOf<String, Platform>()
    private val jobs = HashMap<String, Job>()
    private val waiting = ArrayDeque<Song>()
    private var budget = BUDGET
    private var running = 0

    /** 返回亮灭有没有变；第一次只是记下来，不算变。 */
    fun sync(r: MusicRepository, nextLit: List<Platform>, nextIn: Set<Platform>): Boolean {
        val first = repo == null
        repo = r
        if (!first && nextLit == lit && nextIn == loggedIn) return false
        lit = nextLit; loggedIn = nextIn
        gen++
        jobs.values.forEach { it.cancel() }; jobs.clear()
        blocked.clear(); rerouted.clear(); waiting.clear()
        budget = BUDGET; running = 0
        return !first
    }

    private fun short(p: Platform) = if (p == Platform.QQ) "QQ" else p.label

    /** 一家都没登录时还能游客搜网易云，那时网易云的歌照常放。 */
    private fun usable(p: Platform) = repo == null || p in lit || (loggedIn.isEmpty() && p == Platform.NETEASE)

    /** 灭了的原因（「汽水未登录」/「汽水已关闭」）；亮着 = null。 */
    fun offReason(p: Platform): String? = if (usable(p)) null else OfflineRules.offReason(short(p), p in loggedIn)

    fun state(s: Song): RowState {
        if (usable(s.platform)) return RowState.Normal
        @Suppress("UNUSED_VARIABLE") val v = Downloads.version
        return OfflineRules.rowState(s.platform.tag, short(s.platform), s.platform in loggedIn, lit.map { it.tag },
            Downloads.isDownloaded(s), blocked[s.key], rerouted[s.key]?.tag, null) { t -> Platform.fromTag(t)?.let(::short) ?: t }
    }

    fun markBlocked(s: Song, why: String, at: Int) { if (at == gen) { rerouted.remove(s.key); blocked[s.key] = why } }
    fun markRerouted(s: Song, p: Platform, at: Int) { if (at == gen) { blocked.remove(s.key); rerouted[s.key] = p } }

    /** 列表行出现时调：还没查过的排队去亮着的平台找（最多同时 2 首，有配额）。 */
    fun resolve(s: Song) {
        if (state(s) !is RowState.OffUnknown || budget <= 0 || s.key in jobs || waiting.any { it.key == s.key }) return
        budget--
        waiting.add(s); pump()
    }

    private fun pump() {
        while (running < 2 && waiting.isNotEmpty()) {
            val s = waiting.removeFirst(); val at = gen
            running++
            scope.launch { probe(s).join(); if (at == gen) { running--; pump() } }
        }
    }

    /** 各家一起问，问完定「改用 / 判死」。有一家没连上又没别家能放时不下结论。 */
    private fun probe(s: Song): Job = jobs.getOrPut(s.key) {
        val at = gen; val ask = lit; val r = repo!!
        scope.launch {
            val got = coroutineScope { ask.map { p -> async { r.probeBorrow(s, p) } }.awaitAll() }
            if (at != gen || s.key in rerouted) return@launch
            val st = OfflineRules.rowState(s.platform.tag, short(s.platform), s.platform in loggedIn, ask.map { it.tag },
                false, null, null, got.filterNotNull()) { it }
            android.util.Log.i("YinDuo", "本家退出 ${s.key} 问了 ${ask.joinToString(",") { it.tag }} → ${st.note}")
            if (st is RowState.Rerouted) Platform.fromTag(st.name)?.let { markRerouted(s, it, at) }
            else if (st is RowState.Blocked && got.none { it == null }) markBlocked(s, st.why, at)
        }
    }

    /** 一首放不了时先把后面几首一起查清，判死的一次跳过。 */
    suspend fun settleAll(songs: List<Song>) {
        val todo = songs.filter { state(it) is RowState.OffUnknown }
        if (todo.isEmpty()) return
        withTimeoutOrNull(SourcePick.HARD_MS) { todo.map { probe(it) }.joinAll() }
    }
}
