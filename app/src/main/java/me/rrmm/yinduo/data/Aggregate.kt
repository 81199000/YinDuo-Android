package me.rrmm.yinduo.data

import java.text.Normalizer
import kotlin.math.abs
import me.rrmm.yinduo.model.Song

/**
 * 聚合搜索的合并规则（按 iOS 版行为实现）：
 * - 同一首 = 规范化歌名相同 + 版本标记相同（Live / 伴奏 / Remix…）+ 专辑相同 + 互相署名主唱 + 时长差 ≤3s（Live ≤1s）
 * - 没专辑的歌不和别家合并（宁可重复，不错并）
 * - 排序：倒数排名融合 Σ 1/(10+rank)，几家都靠前的往上
 * - 显示哪家版本：按用户平台顺序挑第一家
 */
object AggMerge {
    data class Hit(val song: Song, val rank: Int, val order: Int)
    data class Group(val shown: Song, val platforms: List<String>, val score: Double, val best: Song? = null)

    private val versionWords = listOf("live", "伴奏", "instrumental", "remix", "acoustic", "demo", "钢琴版", "纯音乐", "inst", "karaoke", "dj", "cover", "翻唱", "现场")

    /** 字母数字以外全去掉，小写，全角转半角 */
    fun normalized(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().filter { it.isLetterOrDigit() }

    /** 括号里的注释拆出来：base = 括号外，tags = 识别出的版本词 */
    fun parseTitle(title: String): Pair<String, Set<String>> {
        val outside = StringBuilder(); val inside = StringBuilder(); var depth = 0
        for (c in title) {
            when {
                c in "(（[【" -> { depth++; inside.append(' ') }
                c in ")）]】" -> depth = maxOf(0, depth - 1)
                depth > 0 -> inside.append(c)
                else -> outside.append(c)
            }
        }
        // 「歌名 - Live」这种破折号注释也算
        val dash = outside.split(" - ", " – ", " — ")
        val base = normalized(dash.first()).ifEmpty { normalized(title) }
        val notes = (inside.toString() + " " + dash.drop(1).joinToString(" ")).lowercase()
        val tags = versionWords.filter { notes.contains(it) }.map { if (it == "现场") "live" else it }.toSet()
        return base to tags
    }

    fun artistKeys(name: String): Set<String> {
        val out = HashSet<String>()
        val (outside, _) = parseTitle(name)
        out += normalized(name); out += outside
        Regex("[(（\\[【]([^)）\\]】]+)[)）\\]】]").findAll(name).forEach { out += normalized(it.groupValues[1]) }
        return out - ""
    }

    class Identity(val base: String, val tags: Set<String>, val album: String, val artists: List<Set<String>>, val dur: Long) {
        fun matches(o: Identity): Boolean {
            if (base != o.base || tags != o.tags || album != o.album) return false
            val shares = o.artists.any { it.intersect(artists[0]).isNotEmpty() } && artists.any { it.intersect(o.artists[0]).isNotEmpty() }
            if (!shares || dur <= 0 || o.dur <= 0) return false
            return abs(dur - o.dur) <= if ("live" in tags) 1_000 else 3_000
        }
    }

    fun identity(s: Song): Identity? {
        val album = parseTitle(s.album).first
        if (album.isEmpty()) return null
        val (base, tags) = parseTitle(s.name)
        val arts = s.artists.map { artistKeys(it.name) }.filter { it.isNotEmpty() }
        if (base.isEmpty() || arts.isEmpty()) return null
        return Identity(base, tags, album, arts, s.durationMs)
    }

    fun merge(hits: List<Hit>): List<Group> {
        class G(val first: Identity?, val members: MutableList<Hit>)
        val groups = ArrayList<G>()
        for (h in hits.sortedWith(compareBy({ it.rank }, { it.order }))) {
            val id = identity(h.song)
            val g = if (id == null) null else groups.firstOrNull { it.first != null && it.first.matches(id) }
            if (g != null) g.members += h else groups += G(id, mutableListOf(h))
        }
        return groups.mapIndexed { i, g ->
            val best = HashMap<String, Int>()
            for (m in g.members) best[m.song.platform.tag] = minOf(best[m.song.platform.tag] ?: Int.MAX_VALUE, m.rank)
            val score = best.values.sumOf { 1.0 / (10 + it) }
            val shown = g.members.minWith(compareBy({ it.order }, { it.rank })).song
            val plats = g.members.sortedBy { it.order }.map { it.song.platform.tag }.distinct()
            val top = g.members.map { it.song }.filter { it.maxTier > 0 }.maxByOrNull { it.maxTier }
            Triple(i, score, Group(shown, plats, score, top))
        }.sortedWith(compareByDescending<Triple<Int, Double, Group>> { it.second }.thenBy { it.first }).map { it.third }
    }

    // ---- 收藏专辑 / 关注歌手跨平台合并（iOS CollectedItem.merge + SearchIdentity.album / artist） ----

    data class Collected<T>(val shown: T, val members: List<Pair<String, T>>) { val platforms get() = members.map { it.first } }

    private val decorated = Regex("[\\p{So}]|[\\p{IsHan}][.。·,，'~_\\-]+\\s*$")

    /** 署名拆人：「A / B」「A & B」「A、B」「A feat. B」；多人时整串也算一个写法。 */
    fun credits(text: String): List<String> {
        val parts = text.split(Regex("\\s*(/|&|、|,|，|;|；| x | X |\\s+feat\\.?\\s+|\\s+ft\\.?\\s+)\\s*", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.size > 1) parts + text else parts
    }

    class CollectionIdentity(val base: String, val tags: Set<String>, val artists: List<Set<String>>, val size: Int, val isArtist: Boolean) {
        val buckets: Set<String> get() = if (isArtist) artists[0] else setOf(base)
        fun matches(o: CollectionIdentity): Boolean {
            if (isArtist != o.isArtist) return false
            if (isArtist) return artists[0].intersect(o.artists[0]).isNotEmpty()
            if (base != o.base || tags != o.tags) return false
            val shares = o.artists.any { it.intersect(artists[0]).isNotEmpty() } && artists.any { it.intersect(o.artists[0]).isNotEmpty() }
            if (!shares) return false
            // 平台会缺一两首，但单曲不是专辑
            if (size <= 0 || o.size <= 0) return true
            val small = minOf(size, o.size); val large = maxOf(size, o.size)
            return if (large - small <= 2) small > 1 || large == 1 else small >= large * 0.7
        }
    }

    fun albumIdentity(name: String, artist: String, size: Int): CollectionIdentity? {
        val (base, tags) = parseTitle(name)
        val arts = credits(artist).map { artistKeys(it) }.filter { it.isNotEmpty() }
        if (base.isEmpty() || arts.isEmpty()) return null
        return CollectionIdentity(base, tags, arts, size, false)
    }

    fun artistIdentity(name: String): CollectionIdentity? {
        if (decorated.containsMatchIn(name)) return null   // 「周杰伦.」「周杰伦♚」不是同一个人
        val keys = artistKeys(name)
        return if (keys.isEmpty()) null else CollectionIdentity("", emptySet(), listOf(keys), 0, true)
    }

    /** 各家都是最新收藏在前，按名次并排取；同一家的第二个同名是另一版，不并。领头 = 有封面的那个。 */
    fun <T> mergeCollected(sources: List<Pair<String, List<T>>>, identity: (T) -> CollectionIdentity?, idOf: (T) -> String,
                           hasCover: (T) -> Boolean): List<Collected<T>> {
        class G(val first: CollectionIdentity?, val members: MutableList<Pair<String, T>>)
        val groups = ArrayList<G>(); val buckets = HashMap<String, MutableList<Int>>()
        val seen = HashMap<String, MutableSet<String>>()
        val longest = sources.maxOfOrNull { it.second.size } ?: 0
        for (rank in 0 until longest) for ((p, items) in sources) {
            val item = items.getOrNull(rank) ?: continue
            if (!seen.getOrPut(p) { HashSet() }.add(idOf(item))) continue
            val own = identity(item)
            val keys = own?.buckets ?: emptySet()
            val match = own?.let { o -> keys.flatMap { buckets[it] ?: emptyList() }.toSortedSet().firstOrNull { groups[it].first?.matches(o) == true } }
            if (match != null && groups[match].members.none { it.first == p }) groups[match].members += p to item
            else { keys.forEach { buckets.getOrPut(it) { ArrayList() } += groups.size }; groups += G(own, mutableListOf(p to item)) }
        }
        val order = sources.map { it.first }
        return groups.map { g ->
            val lead = g.members.firstOrNull { hasCover(it.second) } ?: g.members[0]
            val rest = (g.members - lead).sortedBy { order.indexOf(it.first) }
            Collected(lead.second, listOf(lead) + rest)
        }
    }

    /** iOS YDAggSearch.interleave：各家按名次交错，同词合并、色点累加 */
    data class Word(val text: String, val platforms: List<String>)
    fun interleave(lists: List<Pair<String, List<String>>>): List<Word> {
        val out = ArrayList<Pair<String, MutableList<String>>>(); val index = HashMap<String, Int>()
        val longest = lists.maxOfOrNull { it.second.size } ?: 0
        for (i in 0 until longest) for ((p, words) in lists) {
            if (i >= words.size) continue
            val w = words[i].trim(); if (w.isEmpty()) continue
            val at = index[w]
            if (at != null) { if (p !in out[at].second) out[at].second += p }
            else { index[w] = out.size; out += w to mutableListOf(p) }
        }
        return out.map { Word(it.first, it.second) }
    }

    /** iOS YDAggSearch.ranked：热歌 > 飙升 > 新歌 > 其余（保持原顺序） */
    fun <T> ranked(items: List<T>, name: (T) -> String): List<T> {
        fun w(n: String) = when { n.contains("热歌") || n.contains("热门") -> 0; n.contains("飙升") -> 1; n.contains("新歌") -> 2; else -> 3 }
        return items.withIndex().sortedWith(compareBy({ w(name(it.value)) }, { it.index })).map { it.value }
    }
}
