package me.rrmm.yinduo.data

import me.rrmm.yinduo.model.Song

/** iOS AggLikedMerge：各家「我喜欢」按传入顺序拼接，歌名 + 歌手（忽略大小写和空白）重复的只留第一次出现的。 */
object LikedMerge {
    fun key(title: String, artist: String) = "$title|$artist".lowercase().filterNot { it.isWhitespace() }

    fun <T> merge(parts: List<List<T>>, key: (T) -> String): List<T> {
        val seen = HashSet<String>()
        return parts.flatten().filter { seen.add(key(it)) }
    }

    fun songs(parts: List<List<Song>>) = merge(parts) { key(it.name, it.artistText) }
}
