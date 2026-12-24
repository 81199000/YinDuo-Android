package me.rrmm.yinduo.data

import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import java.text.Normalizer
import kotlin.math.abs

/**
 * 跨平台找「同一首歌」（照 iOS AudioSourceTrackMatcher）：
 * 时长差 ≤ 5 秒、歌名（去括号版本后）相同、无 Live/Remix/伴奏 等版本冲突、主艺人命中。
 */
object SongMatcher {
    const val MAX_DURATION_DIFF_MS = 5_000L
    const val CANDIDATE_LIMIT = 5
    /** 换源顺序：iOS unblock 源是 网易云 → QQ → 酷狗；波点排最后。 */
    val SOURCES = listOf(Platform.NETEASE, Platform.QQ, Platform.KUGOU, Platform.BODIAN)

    fun score(query: Song, c: Song): Int? {
        if (query.durationMs <= 0 || c.durationMs <= 0) return null
        val diff = abs(c.durationMs - query.durationMs)
        if (diff > MAX_DURATION_DIFF_MS) return null
        val exact = normalized(c.name) == normalized(query.name)
        if (!exact && (normalized(stripped(query.name)).isEmpty() || normalized(stripped(c.name)) != normalized(stripped(query.name)))) return null
        if (hasVersionConflict(query.name, c.name)) return null
        val expected = query.artists.map { normalized(it.name) }.filter { it.isNotEmpty() }
        val primary = expected.firstOrNull() ?: return null
        val offered = c.artists.flatMap { artistNames(it.name) }
        if (primary !in offered) return null
        var s = 100 - (diff / 100).toInt()
        if (exact) s += 20
        if (query.album.isNotEmpty() && normalized(c.album) == normalized(query.album)) s += 15
        if (offered.toSet() == expected.toSet()) s += 10
        return s
    }

    fun best(query: Song, candidates: List<Song>): Song? =
        candidates.take(CANDIDATE_LIMIT).mapNotNull { c -> score(query, c)?.let { c to it } }.maxByOrNull { it.second }?.first

    /** 依次在各平台搜「歌名 主艺人」，第一家命中即返回。search 由调用方提供（只搜已登录的平台）。 */
    suspend fun findSubstitute(song: Song, search: suspend (Platform, String) -> List<Song>): Song? {
        val kw = "${song.name} ${song.artists.firstOrNull()?.name.orEmpty()}".trim()
        for (p in SOURCES) {
            if (p == song.platform) continue
            best(song, search(p, kw))?.let { return it }
        }
        return null
    }

    private val MARKERS = listOf("live", "remix", "伴奏", "dj", "cover", "翻唱", "instrumental", "karaoke", "现场", "纯音乐")

    private fun hasVersionConflict(a: String, b: String) =
        MARKERS.filter { normalized(a).contains(it) }.toSet() != MARKERS.filter { normalized(b).contains(it) }.toSet()

    fun stripped(title: String): String {
        var r = title
        for ((o, c) in listOf('(' to ')', '（' to '）', '[' to ']', '【' to '】', '《' to '》')) {
            while (true) {
                val s = r.indexOf(o); if (s < 0) break
                val e = r.indexOf(c, s); if (e < 0) break
                r = r.removeRange(s, e + 1)
            }
        }
        r.indexOf(" - ").takeIf { it >= 0 }?.let { r = r.substring(0, it) }
        return r.trim()
    }

    private fun artistNames(v: String) = v.split('/', '&', '、', ',', '，', ';', '；').map(::normalized).filter { it.isNotEmpty() }

    fun normalized(v: String): String {
        val folded = Normalizer.normalize(v, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "").lowercase()
        return folded.filter { it.isLetterOrDigit() }
    }
}
