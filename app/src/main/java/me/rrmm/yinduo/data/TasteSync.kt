package me.rrmm.yinduo.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 音多 → 池音 的歌单中转（照 iOS Shared/TasteSync.swift）：一份「歌名 + 歌手 + 专辑」的 JSON 文件。
 * 只放歌曲信息，不放任何平台的登录凭据；池音用系统文件选择器读入。
 * 格式跟 iOS 完全一致：TasteSnapshot{lists, updatedAt(ISO8601), writer}，缩进排版、斜杠不转义。
 */
object TasteSync {
    data class TasteSong(val title: String, val artist: String, val album: String = "", val isrc: String? = null)
    data class TasteList(val id: String, val name: String, val songs: List<TasteSong>, val group: String = "歌单", val platform: String = "")

    /** 分组的固定顺序（导出页、导入页一致） */
    val GROUP_ORDER = listOf("我的喜欢", "我的歌单", "收藏专辑", "融合推荐", "各平台推荐", "排行榜")
    fun groupRank(g: String) = GROUP_ORDER.indexOf(g).let { if (it < 0) GROUP_ORDER.size else it }

    /** 文件名带来源和导出时间（如「音多歌单-汽水-20261215-1130.json」），每次导出各是各的，不互相覆盖。 */
    fun fileName(source: String, date: Date, tz: TimeZone = TimeZone.getDefault()): String {
        val f = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).apply { timeZone = tz }
        val src = source.filterNot { it in "/\\:?*\"<>|" }.trim()
        return (if (src.isEmpty()) "音多歌单-" else "音多歌单-$src-") + f.format(date) + ".json"
    }

    /** 文件名里的来源：一家用这家名字，融合类叫「融合」，两家用「+」连，更多写「某某等N家」（iOS sourceLabel）。 */
    fun sourceLabel(names: List<String>): String {
        val u = names.distinct()
        return when (u.size) { 0 -> ""; 1, 2 -> u.joinToString("+"); else -> "${u[0]}等${u.size}家" }
    }

    fun iso8601(date: Date): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date)

    /** 编码成 JSON（Swift JSONEncoder .prettyPrinted + .withoutEscapingSlashes 的样子：两格缩进、`"键" : 值`、按声明顺序）。 */
    fun encode(lists: List<TasteList>, writer: String, date: Date): String {
        val sb = StringBuilder()
        fun ind(n: Int) { repeat(n) { sb.append("  ") } }
        fun str(s: String) {
            sb.append('"')
            for (c in s) when (c) {
                '"' -> sb.append("\\\""); '\\' -> sb.append("\\\\"); '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t"); '\b' -> sb.append("\\b"); '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append(String.format(Locale.US, "\\u%04x", c.code)) else sb.append(c)
            }
            sb.append('"')
        }
        fun key(n: Int, k: String) { ind(n); str(k); sb.append(" : ") }
        sb.append("{\n")
        key(1, "lists"); sb.append("[\n")
        lists.forEachIndexed { li, l ->
            ind(2); sb.append("{\n")
            key(3, "id"); str(l.id); sb.append(",\n")
            key(3, "name"); str(l.name); sb.append(",\n")
            key(3, "songs"); sb.append("[\n")
            l.songs.forEachIndexed { si, s ->
                ind(4); sb.append("{\n")
                key(5, "title"); str(s.title); sb.append(",\n")
                key(5, "artist"); str(s.artist); sb.append(",\n")
                key(5, "album"); str(s.album)
                if (s.isrc != null) { sb.append(",\n"); key(5, "isrc"); str(s.isrc) }
                sb.append("\n")
                ind(4); sb.append(if (si < l.songs.size - 1) "},\n" else "}\n")
            }
            ind(3); sb.append("],\n")
            key(3, "group"); str(l.group); sb.append(",\n")
            key(3, "platform"); str(l.platform); sb.append("\n")
            ind(2); sb.append(if (li < lists.size - 1) "},\n" else "}\n")
        }
        ind(1); sb.append("],\n")
        key(1, "updatedAt"); str(iso8601(date)); sb.append(",\n")
        key(1, "writer"); str(writer); sb.append("\n}")
        return sb.toString()
    }
}
