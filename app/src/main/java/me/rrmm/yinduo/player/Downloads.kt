package me.rrmm.yinduo.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Artist
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.net.Http
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * 下载（iOS YDDownload + AggDownload）：单曲「下载」、歌单多选批量下载、「我的 › 已下载」。
 * 只下官方接口给的普通文件（flac / mp3 / m4a），文件头不是这三种 = 加密格式，不碰、换别家；
 * 汽水只给加密文件，直接跳过改用别家（iOS officialResource 同规则）。
 * 已下载的歌播放时最先用本地文件（iOS PlatformSources.local），断网也能放。
 * 独立目录 files/YinDuoOffline，和边听边存的播放缓存（MediaCache）互不影响：清缓存不会删下载。
 */
object Downloads {
    /** 下载音质上限可选项（同 iOS qualities / qualityKey，默认无损）。 */
    val qualities = listOf("standard", "exhigh", "lossless", "hires")
    const val QUALITY_KEY = "ydDownloadQuality"

    /** 已下载的一首（iOS YDDownloadedSong + 分组用的歌单）。 */
    data class Item(val song: Song, val file: String, val bytes: Long, val quality: String, val format: String,
                    val note: String, val platform: String, val collection: String?, val collectionName: String?, val savedAt: Long)

    /** 进行中的一条（iOS YDDownloadTask）。 */
    data class Task(val song: Song, val collection: String?, val collectionName: String?, val quality: String,
                    val status: String = "排队中", val paused: Boolean = false, val failed: Boolean = false,
                    val error: String? = null, val received: Long = 0, val expected: Long = 0) {
        val key: String get() = song.key
        val canResume: Boolean get() = paused || failed
    }

    /** 已下载按歌单分组（iOS YDDownloadGroup）。 */
    data class Group(val id: String, val name: String, val items: List<Item>) { val bytes: Long get() = items.sumOf { it.bytes } }

    private lateinit var appContext: Context
    private lateinit var repo: MusicRepository
    private lateinit var root: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(2)
    private val jobs = HashMap<String, Job>()

    /** key → 已下载（Compose 直接读）。 */
    private val done = androidx.compose.runtime.mutableStateMapOf<String, Item>()
    val tasks = mutableStateListOf<Task>()
    var version by mutableStateOf(0); private set

    fun init(context: Context, repository: MusicRepository) {
        if (::root.isInitialized) return
        appContext = context.applicationContext; repo = repository
        root = File(context.filesDir, "YinDuoOffline").apply { mkdirs() }
        load()
    }

    val quality: String
        get() = appContext.getSharedPreferences("yinduo_settings", Context.MODE_PRIVATE).getString(QUALITY_KEY, "lossless") ?: "lossless"

    fun setQuality(q: String) {
        appContext.getSharedPreferences("yinduo_settings", Context.MODE_PRIVATE).edit().putString(QUALITY_KEY, q).apply()
        version++
    }

    // ---------------- 状态 ----------------

    fun isDownloaded(s: Song) = done.containsKey(s.key)
    fun isPending(s: Song) = tasks.any { it.key == s.key && !it.failed && !it.paused }
    fun item(s: Song): Item? = done[s.key]
    val downloadedCount: Int get() = done.size
    val totalBytes: Long get() = done.values.sumOf { it.bytes }

    /** 本地文件（播放最先用）：文件还在、大小对得上才算。 */
    fun localFile(s: Song): File? {
        val it = done[s.key] ?: return null
        val f = File(root, it.file)
        return if (f.isFile && f.length() == it.bytes) f else null
    }

    /** 已下载按歌单分组：最新存的歌单在前；同一首只出现在最早那个分组；单曲下载归「单曲」（iOS groups）。 */
    val groups: List<Group> get() = groupItems(done.values.toList())

    // ---------------- 入队 / 管理 ----------------

    /** 批量入队。quality = 音质上限。返回这次真正新加入的首数（已下载 / 已在队里的不重复加）。 */
    fun enqueue(songs: List<Song>, collection: String?, name: String?, quality: String): Int {
        var n = 0
        for (s in songs) {
            if (done.containsKey(s.key)) continue
            val i = tasks.indexOfFirst { it.key == s.key }
            if (i >= 0) { if (tasks[i].canResume) { resume(s.key) }; continue }
            tasks.add(Task(s, collection, name, quality)); n++
            start(s.key)
        }
        return n
    }

    /** 正在放的那份音频：file = 秒开缓存里的整首；没有就按 cacheKey 去边听边存里找。 */
    class Playing(val platform: Platform, val quality: String, val file: File?, val cacheKey: String)
    private val adopting = HashSet<String>()

    /**
     * 正在放的这首已经整首在本地 → 抄一份进下载，不再联网（iOS adoptPlaying）。
     * 没缓存完、不是普通 flac / mp3 / m4a、时长对不上，任何一步不成立都返回 false，照常联网下载。
     * 汽水出声的不走这里（同联网下载：汽水只给加密文件，不碰）。主线程调用。
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun adoptPlaying(song: Song, src: Playing): Boolean {
        if (src.platform == Platform.QISHUI || song.durationMs <= 0 || !adopting.add(song.key)) return false
        try {
            val item = withContext(Dispatchers.IO) {
                val tmp = File(root, "adopt-${safe(song.key)}.part")
                try {
                    if (src.file != null) src.file.copyTo(tmp, overwrite = true)
                    else {
                        val cache = MediaCache.get(appContext)
                        val len = androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(src.cacheKey))
                        if (len <= 0 || !cache.isCached(src.cacheKey, 0, len)) return@withContext null
                        // 不给上游：只读缓存，缺一块就报错，不会偷偷联网
                        val ds = androidx.media3.datasource.cache.CacheDataSource.Factory().setCache(cache).createDataSource()
                        val spec = androidx.media3.datasource.DataSpec.Builder().setUri(android.net.Uri.parse("cache://adopt")).setKey(src.cacheKey).setLength(len).build()
                        androidx.media3.datasource.DataSourceInputStream(ds, spec).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                        if (tmp.length() != len) return@withContext null
                    }
                    val head = tmp.inputStream().use { s -> ByteArray(64).let { b -> val n = s.read(b); b.copyOf(maxOf(n, 0)) } }
                    val fmt = format(head) ?: return@withContext null
                    val ms = decodedMs(tmp)
                    if (ms <= 0 || !durationMatches(ms / 1000.0, song.durationMs / 1000.0)) return@withContext null
                    val name = "${song.platform.tag}_${safe(song.id)}.$fmt"
                    val dst = File(root, name); dst.delete()
                    if (!tmp.renameTo(dst)) return@withContext null
                    Item(song, name, dst.length(), src.quality, fmt, noteText(song.platform.tag, src.platform.tag, false), src.platform.tag, null, null, System.currentTimeMillis())
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    android.util.Log.i("YinDuo", "下载 用正在放的这份没成 ${song.key}：${e.javaClass.simpleName}"); null
                } finally { tmp.delete() }
            } ?: return false
            done[song.key] = item
            tasks.removeAll { it.key == song.key }
            save()
            android.util.Log.i("YinDuo", "下载完成 ${song.key} 用正在放的这份 来源=${item.platform} 档=${item.quality} 格式=${item.format} 大小=${item.bytes}")
            return true
        } finally { adopting.remove(song.key) }
    }

    private fun decodedMs(f: File): Long = runCatching {
        android.media.MediaMetadataRetriever().run {
            setDataSource(f.absolutePath)
            val d = extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            release(); d
        }
    }.getOrDefault(0L)

    fun pause(key: String) {
        jobs.remove(key)?.cancel()
        update(key) { it.copy(paused = true, status = "已暂停") }
    }

    fun resume(key: String) {
        update(key) { it.copy(paused = false, failed = false, error = null, status = "排队中") }
        start(key)
    }

    fun cancel(key: String) {
        jobs.remove(key)?.cancel()
        tasks.removeAll { it.key == key }
        partFile(key).delete()
    }

    fun pauseAll() = tasks.filter { !it.paused && !it.failed }.forEach { pause(it.key) }
    fun resumeAll() = tasks.filter { it.canResume }.forEach { resume(it.key) }

    fun delete(keys: Set<String>) {
        for (k in keys) done.remove(k)?.let { File(root, it.file).delete() }
        save()
    }

    /** 全部清掉：进行中的取消、下载文件和记录都删（iOS deleteAll）。 */
    fun deleteAll() {
        jobs.values.forEach { it.cancel() }; jobs.clear(); tasks.clear()
        root.listFiles()?.forEach { if (it.name != INDEX) it.delete() }
        done.clear(); save()
    }

    // ---------------- 下载一首 ----------------

    private fun start(key: String) {
        if (jobs[key]?.isActive == true) return
        jobs[key] = scope.launch {
            gate.withPermit {
                val t = tasks.firstOrNull { it.key == key } ?: return@withPermit
                if (t.paused) return@withPermit
                try { run(t) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    android.util.Log.i("YinDuo", "下载失败 ${t.key}：${e.message}")
                    update(key) { it.copy(failed = true, status = "下载失败", error = e.message ?: "下载失败") }
                }
            }
            jobs.remove(key)
        }
    }

    private class Miss(msg: String) : Exception(msg)

    private suspend fun run(t: Task) {
        val song = t.song
        val cap = Quality.entries.firstOrNull { it.value == t.quality } ?: Quality.LOSSLESS
        var encrypted = false
        val order = listOf(song.platform) + listOf(Platform.NETEASE, Platform.QQ, Platform.KUGOU, Platform.BODIAN).filter { it != song.platform }
        for (p in order) {
            if (p == Platform.QISHUI) { if (p == song.platform) encrypted = true; continue }   // 汽水只给加密文件
            if (!repo.isLoggedIn(p) && p != song.platform) continue
            update(t.key) { it.copy(status = "找${p.label}的版本…") }
            val target = runCatching { repo.matchOn(song, p) }.getOrNull() ?: continue
            val stream = runCatching {
                when (p) {
                    Platform.NETEASE -> repo.netease.streamUrl(target.id, cap)
                    Platform.QQ -> repo.qq.streamUrl(target, cap)
                    Platform.KUGOU -> repo.kugou.streamUrl(target, cap)
                    Platform.BODIAN -> repo.bodian.streamUrl(target, cap)
                    else -> null
                }
            }.getOrNull() ?: continue
            if (stream.trial || stream.url.isBlank()) continue
            when (val r = fetch(t, stream.url, target.durationMs.takeIf { it > 0 } ?: song.durationMs)) {
                is Fetched.Encrypted -> { if (p == song.platform) encrypted = true; continue }
                is Fetched.Bad -> continue
                is Fetched.Ok -> {
                    val note = noteText(song.platform.tag, p.tag, encrypted)
                    val name = "${song.platform.tag}_${safe(song.id)}.${r.format}"
                    val dst = File(root, name)
                    dst.delete()
                    if (!r.file.renameTo(dst)) throw Miss("存文件失败")
                    val item = Item(song, name, dst.length(), stream.quality, r.format, note, p.tag, t.collection, t.collectionName, System.currentTimeMillis())
                    withContext(Dispatchers.Main) {
                        done[song.key] = item
                        tasks.removeAll { it.key == song.key }
                        save()
                    }
                    android.util.Log.i("YinDuo", "下载完成 ${song.key} 来源=${p.tag} 档=${stream.quality} 格式=${r.format} 大小=${dst.length()}${if (note.isEmpty()) "" else " 说明=$note"}")
                    return
                }
            }
        }
        throw Miss(noteText(song.platform.tag, "", encrypted))
    }

    private sealed class Fetched {
        class Ok(val file: File, val format: String) : Fetched()
        object Encrypted : Fetched()
        object Bad : Fetched()
    }

    /** 下到 .part（支持断点续传），先看文件头：不是 flac / mp3 / m4a = 加密格式，停下换别家。下完校验大小 + 时长。 */
    private suspend fun fetch(t: Task, url: String, durationMs: Long): Fetched = withContext(Dispatchers.IO) {
        val part = partFile(t.key)
        var have = if (part.isFile) part.length() else 0L
        val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android) YinDuo/0.1")
            .header("Referer", "https://y.qq.com/").apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        Http.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext Fetched.Bad
            if (have > 0 && resp.code != 206) { have = 0; part.delete() }
            val body = resp.body ?: return@withContext Fetched.Bad
            val total = have + body.contentLength().coerceAtLeast(0)
            val input = body.byteStream()
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have); out.seek(have)
                val buf = ByteArray(64 * 1024)
                var received = have
                var lastUi = 0L
                if (have == 0L) {
                    // 读满文件头再判格式
                    val head = ByteArray(64); var n = 0
                    while (n < head.size) { val k = input.read(head, n, head.size - n); if (k < 0) break; n += k }
                    if (format(head.copyOf(n)) == null) return@withContext Fetched.Encrypted
                    out.write(head, 0, n); received += n
                }
                update(t.key) { it.copy(status = "下载中", expected = total, received = received) }
                while (true) {
                    ensureActive()
                    val k = input.read(buf); if (k < 0) break
                    out.write(buf, 0, k); received += k
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 400) { lastUi = now; val r = received; update(t.key) { it.copy(received = r, expected = total) } }
                }
                if (total > 0 && received != total) throw Miss("文件没下完整")
            }
        }
        val head = part.inputStream().use { s -> ByteArray(64).let { b -> val n = s.read(b); b.copyOf(maxOf(n, 0)) } }
        val fmt = format(head) ?: return@withContext Fetched.Encrypted
        // 时长校验（iOS durationMatches）：解出来的时长和官方时长差 ≤ max(2 秒, 3%)
        val decoded = decodedMs(part)
        if (durationMs > 0 && decoded > 0 && !durationMatches(decoded / 1000.0, durationMs / 1000.0)) {
            part.delete(); android.util.Log.i("YinDuo", "下载校验失败 ${t.key} 解出=${decoded}ms 应为=${durationMs}ms")
            return@withContext Fetched.Bad
        }
        Fetched.Ok(part, fmt)
    }

    private fun partFile(key: String) = File(root, safe(key) + ".part")
    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    private fun update(key: String, f: (Task) -> Task) {
        val run = Runnable { val i = tasks.indexOfFirst { it.key == key }; if (i >= 0) tasks[i] = f(tasks[i]) }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) run.run()
        else android.os.Handler(android.os.Looper.getMainLooper()).post(run)
    }

    // ---------------- 存取 index.json ----------------

    private const val INDEX = "index.json"

    private fun load() {
        val f = File(root, INDEX)
        val arr = runCatching { JSONArray(f.readText()) }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val s = songFrom(o.optJSONObject("song") ?: continue) ?: continue
            val it = Item(s, o.optString("file"), o.optLong("bytes"), o.optString("quality"), o.optString("format"),
                o.optString("note"), o.optString("platform"), o.optString("collection").ifEmpty { null },
                o.optString("collectionName").ifEmpty { null }, o.optLong("savedAt"))
            if (File(root, it.file).isFile) done[s.key] = it
        }
    }

    private fun save() {
        val arr = JSONArray()
        for (it in done.values) arr.put(JSONObject().put("song", songJson(it.song)).put("file", it.file).put("bytes", it.bytes)
            .put("quality", it.quality).put("format", it.format).put("note", it.note).put("platform", it.platform)
            .put("collection", it.collection ?: "").put("collectionName", it.collectionName ?: "").put("savedAt", it.savedAt))
        runCatching { File(root, "$INDEX.tmp").apply { writeText(arr.toString()) }.renameTo(File(root, INDEX)) }
        version++
    }

    fun songJson(s: Song): JSONObject = JSONObject().put("platform", s.platform.tag).put("id", s.id).put("name", s.name)
        .put("artists", JSONArray(s.artists.map { JSONObject().put("id", it.id).put("name", it.name) }))
        .put("album", s.album).put("albumId", s.albumId ?: "").put("cover", s.cover ?: "").put("durationMs", s.durationMs)
        .put("vip", s.vip).put("mediaMid", s.mediaMid ?: "").put("maxTier", s.maxTier)

    fun songFrom(o: JSONObject): Song? {
        val p = Platform.fromTag(o.optString("platform")) ?: return null
        val ar = o.optJSONArray("artists") ?: JSONArray()
        return Song(p, o.optString("id"), o.optString("name"),
            (0 until ar.length()).mapNotNull { ar.optJSONObject(it) }.map { Artist(it.optString("id"), it.optString("name")) },
            o.optString("album"), o.optString("albumId").ifEmpty { null }, o.optString("cover").ifEmpty { null },
            o.optLong("durationMs"), o.optBoolean("vip"), o.optString("mediaMid").ifEmpty { null }, o.optInt("maxTier"))
    }

    // ---------------- 纯函数（单测，iOS YDDownload「纯函数」段） ----------------

    fun groupItems(all: List<Item>): List<Group> {
        val used = HashSet<String>(); val out = ArrayList<Group>()
        val lists = all.filter { it.collection != null }.groupBy { it.collection!! }
            .entries.sortedByDescending { e -> e.value.maxOf { it.savedAt } }
        for ((id, items) in lists) {
            val songs = items.sortedBy { it.savedAt }.filter { used.add(it.song.key) }
            if (songs.isNotEmpty()) out.add(Group(id, songs.first().collectionName ?: "歌单", songs))
        }
        val rest = all.filter { it.song.key !in used }.sortedBy { it.song.name }
        if (rest.isNotEmpty()) out.add(Group("single", "单曲", rest))
        return out
    }

    /** 文件头 → 格式；null = 不是普通 flac / mp3 / m4a（加密格式不碰）。 */
    fun format(h: ByteArray): String? {
        fun at(i: Int) = if (i < h.size) h[i].toInt() and 0xFF else -1
        if (h.size >= 4 && String(h, 0, 4, Charsets.ISO_8859_1) == "fLaC") return "flac"
        if (h.size >= 3 && String(h, 0, 3, Charsets.ISO_8859_1) == "ID3") return "mp3"
        if (at(0) == 0xFF && (at(1) and 0xE0) == 0xE0) return "mp3"
        if (h.size >= 8 && String(h, 4, 4, Charsets.ISO_8859_1) == "ftyp") return "m4a"
        return null
    }

    /** 列表里的来源说明：空 = 用的就是自己平台（iOS noteText）。 */
    fun noteText(origin: String, platform: String, encrypted: Boolean): String {
        val names = mapOf("qishui" to "汽水", "netease" to "网易云", "qq" to "QQ", "kugou" to "酷狗", "bodian" to "波点")
        if (platform.isEmpty()) return "无可用源"
        if (platform == origin) return ""
        val from = names[origin] ?: origin; val to = names[platform] ?: platform
        return if (encrypted) "该平台加密，已改用$to" else "${from}无可下载文件，已改用$to"
    }

    fun durationMatches(decoded: Double, expected: Double) = Math.abs(decoded - expected) <= maxOf(2.0, expected * 0.03)

    fun qualityName(raw: String) = when (raw) {
        "standard" -> "标准"; "higher" -> "较高"; "exhigh" -> "极高"; "lossless" -> "无损"
        "hires", "jyeffect", "sky", "jymaster" -> "Hi-Res"; else -> "—"
    }

    /** 预计大小：音质上限的典型码率 × 时长（iOS estimatedBytes）。 */
    fun estimatedBytes(durationMs: Long, quality: String): Long {
        val kbps = mapOf("standard" to 128.0, "higher" to 192.0, "exhigh" to 320.0, "lossless" to 900.0, "hires" to 2000.0)[quality] ?: 320.0
        return (maxOf(0L, durationMs) / 1000.0 * kbps * 1000 / 8).toLong()
    }

    fun sizeText(bytes: Long): String {
        val mb = bytes / 1_048_576.0
        if (mb >= 1024) return String.format(java.util.Locale.US, "%.1f GB", mb / 1024)
        return if (mb >= 100) String.format(java.util.Locale.US, "%.0f MB", mb) else String.format(java.util.Locale.US, "%.1f MB", mb)
    }
}
