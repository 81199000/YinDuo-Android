package me.rrmm.yinduo.player

/**
 * 待播清单：队列编辑纯规则（照 iOS App/PlayQueue.swift 的 PlayQueueEdit）。
 * 不变量：items 无重复 id；index 永远指着正在放的那首（它被挪动时 index 跟着走，不打断播放）。
 */
object PlayQueueEdit {
    data class State<T>(val items: List<T>, val index: Int)

    /** 插到当前这首后面；队列里已有就先挪走（不出重复）。空队列 = 只有它、index 0。 */
    fun <T> playNext(item: T, s: State<T>, id: (T) -> String): State<T> {
        if (s.index !in s.items.indices) return State(listOf(item), 0)
        val current = id(s.items[s.index])
        if (current == id(item)) return s
        val items = s.items.filter { id(it) != id(item) }.toMutableList()
        val at = items.indexOfFirst { id(it) == current }.coerceAtLeast(0)
        items.add(at + 1, item)
        return State(items, at)
    }

    /** 删一首；正在放的那首不删（返回 null）。 */
    fun <T> remove(i: Int, s: State<T>): State<T>? {
        if (i !in s.items.indices || i == s.index) return null
        return State(s.items.filterIndexed { k, _ -> k != i }, if (i < s.index) s.index - 1 else s.index)
    }

    /** 同 SwiftUI onMove(fromOffsets:toOffset:)；正在放的那首跟着挪。 */
    fun <T> move(source: List<Int>, destination: Int, s: State<T>, id: (T) -> String): State<T> {
        val picked = source.filter { it in s.items.indices }.sorted()
        if (picked.isEmpty() || destination !in 0..s.items.size) return s
        val currentID = s.items.getOrNull(s.index)?.let(id)
        val moving = picked.map { s.items[it] }
        val rest = s.items.filterIndexed { k, _ -> k !in picked }.toMutableList()
        val at = destination - picked.count { it < destination }
        rest.addAll(at.coerceIn(0, rest.size), moving)
        val index = currentID?.let { c -> rest.indexOfFirst { id(it) == c }.takeIf { it >= 0 } } ?: s.index
        return State(rest, index)
    }

    /** 清空当前这首后面的。 */
    fun <T> clearAfter(s: State<T>): State<T> =
        if (s.index !in s.items.indices) s else State(s.items.take(s.index + 1), s.index)

    /** 「接下来播放」：正在放的那首之后最多 limit 首的下标（iOS SongMenuUpNext.indices）。 */
    fun upNext(index: Int, count: Int, limit: Int = 20): IntRange {
        val from = maxOf(0, index + 1)
        return if (from >= count) IntRange.EMPTY else from until minOf(count, from + limit)
    }
}
