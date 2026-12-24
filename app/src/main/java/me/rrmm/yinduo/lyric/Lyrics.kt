package me.rrmm.yinduo.lyric

/** 一个字（逐字歌词用）。时间都是毫秒。 */
data class LyricWord(val text: String, val startMs: Long, val durMs: Long)

data class LyricLine(
    val startMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val translation: String? = null,
) {
    val endMs: Long get() = words.lastOrNull()?.let { it.startMs + it.durMs } ?: startMs
}

/**
 * 歌词解析：
 * - LRC：[mm:ss.xx] 文本，一行可挂多个时间戳
 * - 网易云 YRC：[行起点,行时长](字起点,字时长,0)字……；以 { 开头的是制作信息，跳过
 */
object LyricParser {
    private val lrcTag = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val yrcLine = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val yrcWord = Regex("""\((\d+),(\d+),\d+\)([^(]*)""")

    fun parse(lrc: String, yrc: String = "", translation: String = ""): List<LyricLine> {
        val plain = parseLrc(lrc)
        val base = parseYrc(yrc).ifEmpty { plain }
        if (translation.isBlank() || base.isEmpty()) return base
        val tr = parseLrc(translation).filter { it.text != "//" }   // QQ 用 // 表示这句没有翻译
        fun at(ms: Long) = tr.minByOrNull { kotlin.math.abs(it.startMs - ms) }?.takeIf { kotlin.math.abs(it.startMs - ms) < 300 }?.text
        // 翻译跟的是逐行歌词的时间；逐字歌词是另一套时间（能差 1–2 秒），要先按文字找到对应的那一行
        val byText = plain.groupBy { key(it.text) }
        return base.map { line ->
            val same = byText[key(line.text)]?.minByOrNull { kotlin.math.abs(it.startMs - line.startMs) }
                ?.takeIf { kotlin.math.abs(it.startMs - line.startMs) < 5000 }
            val t = at((same ?: line).startMs)
            if (t.isNullOrBlank()) line else line.copy(translation = t)
        }
    }

    private fun key(t: String) = t.lowercase().filter { it.isLetterOrDigit() }

    fun parseLrc(text: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in text.lineSequence()) {
            val tags = lrcTag.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val body = raw.substring(tags.last().range.last + 1).trim()
            for (m in tags) {
                val (mm, ss, frac) = m.destructured
                val ms = when (frac.length) { 0 -> 0L; 1 -> frac.toLong() * 100; 2 -> frac.toLong() * 10; else -> frac.take(3).toLong() }
                out += LyricLine(mm.toLong() * 60_000 + ss.toLong() * 1000 + ms, body)
            }
        }
        return out.filter { it.text.isNotEmpty() }.sortedBy { it.startMs }
    }

    fun parseYrc(text: String): List<LyricLine> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<LyricLine>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("{")) continue
            val m = yrcLine.find(line) ?: continue
            val start = m.groupValues[1].toLong()
            val words = yrcWord.findAll(m.groupValues[3]).map {
                LyricWord(it.groupValues[3], it.groupValues[1].toLong(), it.groupValues[2].toLong())
            }.filter { it.text.isNotEmpty() }.toList()
            val textLine = words.joinToString("") { it.text }.trim()
            if (textLine.isNotEmpty()) out += LyricLine(start, textLine, words)
        }
        return out.sortedBy { it.startMs }
    }

    /** 当前播放到第几行（二分）。还没到第一行返回 -1。 */
    fun indexAt(lines: List<LyricLine>, posMs: Long): Int {
        var lo = 0; var hi = lines.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lines[mid].startMs <= posMs) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }
}
