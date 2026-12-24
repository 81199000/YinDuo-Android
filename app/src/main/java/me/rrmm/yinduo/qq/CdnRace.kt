package me.rrmm.yinduo.qq

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * QQ 播放地址的节点探测（iOS raceProbes + QQSlowHostMemory）：谁先确认可播用谁；
 * 所有文件都已被明确拒绝后，没答复的节点最多再等 graceMs，并记成慢节点，coolMs 内不再问。
 */
internal class CdnRace(
    private val scope: CoroutineScope,
    private val graceMs: Long = 1_000,
    private val coolMs: Long = 10 * 60_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    class Result(val winner: String?, val refused: Set<String>, val files: Int, val stalled: Set<String>)

    private val slowUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 去掉还在冷却的节点；全都在冷却就原样返回，宁可慢也不能没有候选。 */
    fun excluding(bases: List<String>): List<String> {
        val t = now()
        slowUntil.entries.removeIf { it.value <= t }
        return bases.filter { !slowUntil.containsKey(host(it)) }.ifEmpty { bases }
    }

    /** probe：0 = 确认可播，1 = 明确拒绝，2 = 说不准。 */
    suspend fun race(all: List<String>, probe: (String) -> Int): Result {
        val candidates = all.distinct()
        val hosts = candidates.groupingBy(::file).eachCount()
        val results = Channel<Pair<String, Int>>(Channel.UNLIMITED)
        // 探测放在外面的作用域：有结果就返回，不等剩下的慢节点
        val jobs = candidates.map { c -> scope.launch { results.send(c to probe(c)) } }
        val answered = HashSet<String>()
        val refusals = HashMap<String, Int>()
        // 两个以上节点明确拒绝（或只有一个节点且拒绝）才算文件不存在
        fun refused() = refusals.filter { it.value >= minOf(2, hosts[it.key] ?: 1) }.keys.toSet()
        var winner: String? = null
        var stalled = emptySet<String>()
        var deadline: Long? = null
        try {
            while (answered.size < candidates.size) {
                val end = deadline
                val r = if (end == null) results.receive() else withTimeoutOrNull(end - now()) { results.receive() }
                if (r == null) {
                    stalled = candidates.filter { it !in answered }.map(::host).toSet()
                    stalled.forEach { slowUntil[it] = now() + coolMs }
                    break
                }
                answered += r.first
                if (r.second == 0) { winner = r.first; break }
                if (r.second == 1) refusals.merge(file(r.first), 1, Int::plus)
                if (deadline == null && refused() == hosts.keys) deadline = now() + graceMs
            }
        } finally { jobs.forEach { it.cancel() } }
        return Result(winner, refused(), hosts.size, stalled)
    }

    companion object {
        fun file(u: String) = u.substringBefore("?").substringAfterLast("/")
        fun host(u: String) = u.substringAfter("://").substringBefore("/")
    }
}
