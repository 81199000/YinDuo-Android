package me.rrmm.yinduo.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.lyric.LyricLine
import me.rrmm.yinduo.lyric.LyricWord
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/** 秒开缓存的一首（iOS WarmEntry）。platform = 实际出声的平台。 */
data class WarmEntry(
    val song: Song, val platform: Platform, val quality: String, val lyrics: List<LyricLine>,
    val file: String, val bytes: Long, val lastPlayed: Long,
)

/** 纯规则（iOS WarmRules），WarmRulesTest 直接测。 */
object WarmRules {
    const val MAX_COUNT = 30
    const val MAX_BYTES = 800L * 1024 * 1024
    const val MIN_PLAYED_MS = 10_000L

    /** 只留字母数字 _ -，再接 FNV-1a 防撞（qishui:1 与 qishui_1 不同名）。 */
    fun safeName(id: String): String {
        val clean = id.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-') it else '_' }.take(80).joinToString("")
        var h = 0xcbf29ce484222325uL
        for (b in id.toByteArray()) { h = h xor (b.toInt() and 0xff).toULong(); h *= 0x100000001b3uL }
        return clean + "-" + h.toString(16)
    }

    fun sorted(e: List<WarmEntry>) = e.sortedWith(compareByDescending<WarmEntry> { it.lastPlayed }.thenBy { it.song.key })

    /** 超出 30 首 / 800MB 从最旧的删起；返回 (留下, 删掉)。 */
    fun evict(e: List<WarmEntry>, maxCount: Int = MAX_COUNT, maxBytes: Long = MAX_BYTES): Pair<List<WarmEntry>, List<WarmEntry>> {
        val keep = ArrayList<WarmEntry>(); val drop = ArrayList<WarmEntry>(); var total = 0L
        for (x in sorted(e)) if (keep.size < maxCount && total + x.bytes <= maxBytes) { keep.add(x); total += x.bytes } else drop.add(x)
        return keep to drop
    }

    /** 出声平台和歌曲本家都还亮着才能用。 */
    fun usable(e: List<WarmEntry>, lit: Set<Platform>) = e.filter { it.platform in lit && it.song.platform in lit }

    /** 冷启动起播：随机挑，避开最近放的那首（只有一首时只能它）。 */
    fun startPick(e: List<WarmEntry>, rng: Random): WarmEntry? {
        val s = sorted(e)
        return if (s.size <= 1) s.firstOrNull() else s.drop(1).random(rng)
    }

    /** 推荐流没拉到时接在后面的，随机、不含已起的这首。 */
    fun startBackup(e: List<WarmEntry>, excluding: String, rng: Random) = e.filter { it.song.key != excluding }.shuffled(rng)
}

/**
 * 秒开缓存（iOS WarmCache）：放过 ≥10 秒的歌，把整首音频原样存到 cacheDir/WarmCache，
 * 下次进 App 先从这里起播，不等联网。
 * 与 iOS 的差别：出声平台是汽水的不进来（那份音频汽水自己的缓存目录已有，这里不再多存一份）；封面交给 Coil 的磁盘缓存。
 * 只在主线程改 entries；读写文件在 IO 线程。
 */
@UnstableApi
object WarmCache {
    private lateinit var dir: File
    private var entries: List<WarmEntry> = emptyList()
    private val saving = HashSet<String>()

    fun init(c: Context) {
        dir = File(c.cacheDir, "WarmCache").apply { mkdirs() }
        entries = WarmRules.sorted(dir.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f ->
            runCatching { decode(JSONObject(f.readText())) }.getOrNull()?.takeIf { File(dir, it.file).isFile } ?: run { f.delete(); null }
        })
        val known = entries.flatMap { listOf(it.file, WarmRules.safeName(it.song.key) + ".json") }.toSet()
        dir.listFiles().orEmpty().filter { it.name !in known }.forEach { it.delete() }
        Log.i("YinDuo", "秒开缓存 ${entries.size} 首")
    }

    /** 命中就返回（并刷新最近播放）；文件没了 / 平台灭了 = null。 */
    fun find(song: Song, lit: Set<Platform>): Pair<WarmEntry, File>? {
        val e = WarmRules.usable(entries.filter { it.song.key == song.key }, lit).firstOrNull() ?: return null
        val f = File(dir, e.file)
        if (!f.isFile) { remove(listOf(e)); return null }
        touch(e.song.key)
        return e to f
    }

    fun has(song: Song, lit: Set<Platform>) = alive(lit).any { it.song.key == song.key }
    private fun alive(lit: Set<Platform>) = WarmRules.usable(entries, lit).filter { File(dir, it.file).isFile }
    fun startPick(lit: Set<Platform>): Song? = WarmRules.startPick(alive(lit), Random.Default)?.song
    fun startBackup(lit: Set<Platform>, excluding: String): List<Song> = WarmRules.startBackup(alive(lit), excluding, Random.Default).map { it.song }

    /** 把整首抄一份：已缓冲的部分读本地，剩下的走网络（播放器只往前缓冲约一分钟，等它缓冲完就太晚了）。 */
    suspend fun remember(c: Context, song: Song, platform: Platform, quality: String, lyrics: List<LyricLine>, url: String, cacheKey: String) {
        if (entries.any { it.song.key == song.key }) { touch(song.key); return }
        if (platform == Platform.QISHUI || !saving.add(song.key)) return
        try {
            val name = WarmRules.safeName(song.key)
            val e = withContext(Dispatchers.IO) {
                val out = File(dir, "$name.audio"); val tmp = File(dir, "$name.part")
                val ok = runCatching {
                    val spec = DataSpec.Builder().setUri(Uri.parse(url)).setKey(cacheKey).build()
                    DataSourceInputStream(MediaCache.source(c).createDataSource(), spec).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    tmp.length() > 0 && tmp.renameTo(out)
                }.onFailure { Log.i("YinDuo", "秒开缓存 存不下 ${song.key}：${it.javaClass.simpleName}") }.getOrDefault(false)
                if (!ok) { tmp.delete(); null }
                else WarmEntry(song, platform, quality, lyrics, out.name, out.length(), System.currentTimeMillis()).also { write(it) }
            } ?: return
            val (keep, drop) = WarmRules.evict(entries.filter { it.song.key != song.key } + e)
            entries = keep; deleteFiles(drop)
            Log.i("YinDuo", "秒开缓存 存入 ${song.key} ${e.bytes / 1024}KB，共 ${keep.size} 首")
        } finally { saving.remove(song.key) }
    }

    /** 某家退出登录：出声平台或本家是它的都删。 */
    fun purge(p: Platform) = remove(entries.filter { it.platform == p || it.song.platform == p })
    fun clearAll() = remove(entries)

    private fun remove(drop: List<WarmEntry>) {
        val ids = drop.map { it.song.key }.toSet()
        entries = entries.filter { it.song.key !in ids }; deleteFiles(drop)
    }

    private fun deleteFiles(drop: List<WarmEntry>) = drop.forEach { File(dir, it.file).delete(); File(dir, WarmRules.safeName(it.song.key) + ".json").delete() }

    private fun touch(key: String) {
        val e = entries.firstOrNull { it.song.key == key }?.copy(lastPlayed = System.currentTimeMillis()) ?: return
        entries = WarmRules.sorted(entries.filter { it.song.key != key } + e)
        runCatching { write(e) }
    }

    private fun write(e: WarmEntry) = File(dir, WarmRules.safeName(e.song.key) + ".json").writeText(encode(e).toString())

    private fun encode(e: WarmEntry) = JSONObject().put("song", Downloads.songJson(e.song)).put("platform", e.platform.tag)
        .put("quality", e.quality).put("file", e.file).put("bytes", e.bytes).put("lastPlayed", e.lastPlayed)
        .put("lyrics", JSONArray(e.lyrics.map { l ->
            JSONObject().put("s", l.startMs).put("t", l.text).put("tr", l.translation ?: "")
                .put("w", JSONArray(l.words.map { w -> JSONArray(listOf(w.text, w.startMs, w.durMs)) }))
        }))

    private fun decode(o: JSONObject): WarmEntry? {
        val song = Downloads.songFrom(o.getJSONObject("song")) ?: return null
        val p = Platform.fromTag(o.getString("platform")) ?: return null
        val ls = o.getJSONArray("lyrics")
        val lines = (0 until ls.length()).map { i ->
            val l = ls.getJSONObject(i); val ws = l.getJSONArray("w")
            LyricLine(l.getLong("s"), l.getString("t"),
                (0 until ws.length()).map { j -> ws.getJSONArray(j).let { w -> LyricWord(w.getString(0), w.getLong(1), w.getLong(2)) } },
                l.optString("tr").ifEmpty { null })
        }
        return WarmEntry(song, p, o.getString("quality"), lines, o.getString("file"), o.getLong("bytes"), o.getLong("lastPlayed"))
    }
}
