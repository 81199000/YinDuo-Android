package me.rrmm.yinduo.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 问题反馈，照 iOS 音多的反馈中心（FCFeedback.swift）：
 * 提交到 oneduo.app/api/feedback（项目名 [PROJECT]），拿回编号 + 查询 token 存本机；
 * 「我的反馈」凭它们到 /api/feedback-status 查进度，「暂时没能复现」时到 /api/feedback-more 补充。
 * 内容只进私有桶，开发者那边由 douyin-ops 取走转成工单。
 */
object Feedback {
    const val PROJECT = "音多"
    private const val BASE = "https://oneduo.app"
    private const val KEY = "fb_mine_v1"
    private const val TAG = "YinDuo"
    const val MAX_SHOTS = 3
    const val MAX_VIDEO = 40L * 1024 * 1024
    private const val MAX_IMG = 4 * 1024 * 1024
    private val UA = "YinDuo-Android/${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    val device: String get() {
        val m = Build.MODEL.orEmpty()
        val brand = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        return if (m.startsWith(brand, ignoreCase = true)) m else "$brand $m".trim()
    }
    val system: String get() = "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）"
    val appVersion: String get() = "音多安卓 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    // ------------------------------------------------------------ 本机记录

    data class Stage(val stage: String, val at: String)

    data class Record(
        val id: String, val token: String?, val date: Long, val kind: String, val text: String,
        val device: String, val system: String, val version: String,
        val images: Int, val videoBytes: Long?, val logAttached: Boolean,
        val status: String = "received", val reply: String? = null, val fixedIn: String? = null, val updatedAt: String? = null,
        val unread: Boolean = false, val supplements: Int = 0,
        val stage: String? = null, val stageAt: String? = null, val stages: List<Stage> = emptyList(), val ticket: String? = null,
    ) {
        fun json(): JSONObject = JSONObject().apply {
            put("id", id); put("token", token); put("date", date); put("kind", kind); put("text", text)
            put("device", device); put("system", system); put("version", version)
            put("images", images); put("videoBytes", videoBytes); put("logAttached", logAttached)
            put("status", status); put("reply", reply); put("fixedIn", fixedIn); put("updatedAt", updatedAt)
            put("unread", unread); put("supplements", supplements); put("stage", stage); put("stageAt", stageAt); put("ticket", ticket)
            put("stages", JSONArray().also { a -> stages.forEach { a.put(JSONObject().put("stage", it.stage).put("at", it.at)) } })
        }

        companion object {
            fun of(o: JSONObject) = Record(
                id = o.getString("id"), token = o.str("token"), date = o.optLong("date"), kind = o.optString("kind"), text = o.optString("text"),
                device = o.optString("device"), system = o.optString("system"), version = o.optString("version"),
                images = o.optInt("images"), videoBytes = if (o.isNull("videoBytes")) null else o.optLong("videoBytes"),
                logAttached = o.optBoolean("logAttached"),
                status = o.optString("status", "received"), reply = o.str("reply"), fixedIn = o.str("fixedIn"), updatedAt = o.str("updatedAt"),
                unread = o.optBoolean("unread"), supplements = o.optInt("supplements"),
                stage = o.str("stage"), stageAt = o.str("stageAt"), stages = stagesOf(o.optJSONArray("stages")), ticket = o.str("ticket"),
            )
        }
    }

    /** 新的在前 */
    val records = mutableStateListOf<Record>()
    var refreshing by mutableStateOf(false)
        private set
    private var loaded = false
    private lateinit var app: Context
    private val sp get() = app.getSharedPreferences("yd_services", Context.MODE_PRIVATE)
    /** 各平台当前昵称，取日志时用来打码。 */
    private var nicknames: () -> List<String> = { emptyList() }
    fun init(c: Context, names: () -> List<String>) { app = c.applicationContext; nicknames = names }

    val unreadCount: Int get() { load(); return records.count { it.unread } }

    fun load() {
        if (loaded) return
        loaded = true
        try {
            val a = JSONArray(sp.getString(KEY, "[]") ?: "[]")
            for (i in 0 until a.length()) records.add(Record.of(a.getJSONObject(i)))
        } catch (e: Throwable) { Log.w(TAG, "反馈 读本机记录失败", e) }
    }

    private fun save() {
        val a = JSONArray(); records.forEach { a.put(it.json()) }
        sp.edit().putString(KEY, a.toString()).apply()
    }

    fun find(id: String): Record? { load(); return records.firstOrNull { it.id == id } }

    private fun update(id: String, f: (Record) -> Record) {
        val i = records.indexOfFirst { it.id == id }
        if (i >= 0) { records[i] = f(records[i]); save() }
    }

    fun markRead(id: String) { if (find(id)?.unread == true) update(id) { it.copy(unread = false) } }

    /** 拉一次进度（打开 App / 进「我的反馈」时调；没有进行中的反馈就不发请求） */
    suspend fun refresh() {
        load()
        val open = records.filter { it.token != null && it.status != "closed" }
        if (open.isEmpty() || refreshing) return
        refreshing = true
        try {
            val q = open.take(30).joinToString(",") { "${it.id}:${it.token}" }
            val j = withContext(Dispatchers.IO) { getJson("$BASE/api/feedback-status?q=" + URLEncoder.encode(q, "UTF-8")) }
            val items = j.optJSONArray("items") ?: JSONArray()
            for (k in 0 until items.length()) {
                val s = items.getJSONObject(k)
                val id = s.optString("id")
                val r = records.firstOrNull { it.id == id } ?: continue
                val status = s.optString("status").ifEmpty { r.status }
                val reply = s.str("reply")
                val stage = s.str("stage")
                val ticket = s.str("ticket")
                var n = r
                if (n.stage != stage || n.ticket != ticket) {
                    n = n.copy(stage = stage, stageAt = s.str("stage_at"), stages = stagesOf(s.optJSONArray("stages")), ticket = ticket,
                        unread = n.unread || stage != null)
                }
                if (n.status != status || n.reply != reply) {
                    n = n.copy(status = status, reply = reply, fixedIn = s.str("version"), updatedAt = s.str("updated_at"), unread = true)
                }
                if (n != r) update(id, { n })
            }
        } catch (e: CancellationException) { throw e } catch (e: Throwable) {
            Log.i(TAG, "反馈 拉进度失败 ${e.javaClass.simpleName}: ${e.message}")
        } finally { refreshing = false }
    }

    // ------------------------------------------------------------ 附件

    /** 选好的附件。图片已压成 JPEG（长边 ≤ 1920，≤ 4MB）；视频原样，超过 40MB 不收。 */
    class Draft {
        val shots = mutableStateListOf<Pair<Uri, ByteArray>>()
        var video by mutableStateOf<Pair<Uri, Long>?>(null)
        var notice by mutableStateOf<String?>(null)
        val empty: Boolean get() = shots.isEmpty() && video == null

        fun add(context: Context, uris: List<Uri>) {
            notice = null
            for (u in uris) {
                val type = context.contentResolver.getType(u).orEmpty()
                if (type.startsWith("video/")) {
                    if (video != null) { notice = "只能附 1 段视频，多选的没加上"; continue }
                    val size = sizeOf(context, u)
                    if (size == null) { notice = "视频读取失败，换一段试试"; continue }
                    if (size > MAX_VIDEO) { notice = "这段视频 ${bytes(size)}，超过 40MB 传不上去，剪短一点再选"; continue }
                    video = u to size
                } else {
                    if (shots.size >= MAX_SHOTS) { notice = "最多 $MAX_SHOTS 张截图，多选的没加上"; continue }
                    val jpeg = shrink(context, u)
                    if (jpeg == null) { notice = "图片读取失败，换一张试试"; continue }
                    shots.add(u to jpeg)
                }
            }
            Log.i(TAG, "ui 反馈 附件 图${shots.size} 视频${video?.second ?: 0}")
        }
    }

    private fun sizeOf(context: Context, u: Uri): Long? = try {
        context.contentResolver.openAssetFileDescriptor(u, "r")?.use { it.length.takeIf { n -> n >= 0 } }
            ?: context.contentResolver.openInputStream(u)?.use { s -> var n = 0L; val b = ByteArray(65536); while (true) { val k = s.read(b); if (k < 0) break; n += k }; n }
    } catch (_: Throwable) { null }

    private fun shrink(context: Context, u: Uri): ByteArray? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1920) sample *= 2
        val bmp = context.contentResolver.openInputStream(u)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        bmp?.let { b ->
            var q = 88
            var out: ByteArray
            do {
                out = ByteArrayOutputStream().also { s -> b.compress(Bitmap.CompressFormat.JPEG, q, s) }.toByteArray()
                q -= 12
            } while (out.size > MAX_IMG && q > 30)
            b.recycle()
            out.takeIf { it.size <= MAX_IMG }
        }
    } catch (_: Throwable) { null }

    /**
     * 操作日志：本进程的 logcat 尾部（App 只能读到自己的日志），最多 1MB。
     * 日志里没有账号密码；上传前把各平台昵称换成代号、11 位手机号打码（iOS scrubLog）。
     */
    fun logTail(): ByteArray? = try {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "4000", "--pid=${android.os.Process.myPid()}")
            .redirectErrorStream(true).start()
        val raw = p.inputStream.use { it.readBytes() }
        p.waitFor()
        var s = String(raw, Charsets.UTF_8)
        if (s.length > 1_000_000) s = s.substring(s.length - 1_000_000).substringAfter('\n')
        s = s.replace(Regex("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)"), "$1****$2")
        nicknames().filter { it.length >= 2 }.sortedByDescending { it.length }.forEachIndexed { i, n -> s = s.replace(n, "<账号${i + 1}>") }
        val head = "$appVersion · $device · $system\n"
        (head + s).toByteArray(Charsets.UTF_8).takeIf { s.isNotBlank() }
    } catch (e: Throwable) { Log.i(TAG, "反馈 取日志失败 ${e.message}"); null }

    fun logSize(): Int? = logTail()?.size

    // ------------------------------------------------------------ 接口

    class Form {
        internal val fields = mutableListOf<Pair<String, String>>()
        internal val files = mutableListOf<FilePart>()
        fun field(k: String, v: String) { fields += k to v }
        fun file(k: String, name: String, type: String, bytes: ByteArray) { files += FilePart(k, name, type, bytes = bytes) }
        fun file(k: String, name: String, type: String, uri: Uri, size: Long) { files += FilePart(k, name, type, uri = uri, size = size) }
    }

    class FilePart(val name: String, val filename: String, val type: String, val bytes: ByteArray? = null, val uri: Uri? = null, val size: Long = 0)

    class Failure(msg: String) : IOException(msg)

    /** 把草稿里的截图、视频挂到表单上 */
    fun attach(context: Context, form: Form, draft: Draft) {
        draft.shots.forEachIndexed { i, (_, b) -> form.file("images", "shot${i + 1}.jpg", "image/jpeg", b) }
        draft.video?.let { (u, n) ->
            val t = context.contentResolver.getType(u).orEmpty()
            val type = if (t == "video/mp4" || t == "video/quicktime" || t == "video/x-m4v") t else "video/mp4"
            form.file("video", if (type == "video/quicktime") "video.mov" else "video.mp4", type, u, n)
        }
    }

    /** multipart 提交，onProgress 0..1；返回服务端 JSON（ok=false 时抛 [Failure]，带服务端的中文原因） */
    suspend fun post(context: Context, path: String, form: Form, onProgress: (Float) -> Unit): JSONObject = withContext(Dispatchers.IO) {
        val boundary = "----YinDuo" + System.nanoTime()
        val tmp = File.createTempFile("feedback", ".bin", context.cacheDir)
        try {
            tmp.outputStream().buffered().use { o ->
                fun w(s: String) = o.write(s.toByteArray(Charsets.UTF_8))
                for ((k, v) in form.fields) w("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
                for (f in form.files) {
                    w("--$boundary\r\nContent-Disposition: form-data; name=\"${f.name}\"; filename=\"${f.filename}\"\r\nContent-Type: ${f.type}\r\n\r\n")
                    if (f.bytes != null) o.write(f.bytes)
                    else context.contentResolver.openInputStream(f.uri!!)?.use { it.copyTo(o) } ?: throw Failure("视频读取失败，换一段试试")
                    w("\r\n")
                }
                w("--$boundary--\r\n")
            }
            val total = tmp.length()
            val h = URL(BASE + path).openConnection() as HttpURLConnection
            try {
                h.requestMethod = "POST"
                h.doOutput = true
                h.connectTimeout = 10_000
                h.readTimeout = 60_000
                h.setFixedLengthStreamingMode(total)
                h.setRequestProperty("User-Agent", UA)
                h.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                h.outputStream.use { out ->
                    tmp.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024); var sent = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); sent += n
                            onProgress(sent.toFloat() / total)
                        }
                    }
                }
                val code = h.responseCode
                val body = (if (code in 200..299) h.inputStream else h.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
                val j = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }
                if (!j.optBoolean("ok")) throw Failure(j.optString("error").ifEmpty { "提交失败（$code），稍后再试" })
                j
            } finally { h.disconnect() }
        } finally { tmp.delete() }
    }

    fun add(r: Record) { load(); records.add(0, r); save() }

    fun supplemented(id: String) = update(id) { it.copy(status = "working", supplements = it.supplements + 1) }

    private fun getJson(url: String): JSONObject {
        val h = URL(url).openConnection() as HttpURLConnection
        try {
            h.connectTimeout = 6_000; h.readTimeout = 10_000
            h.setRequestProperty("User-Agent", UA)
            h.setRequestProperty("Cache-Control", "no-cache")
            if (h.responseCode != 200) throw IOException("HTTP ${h.responseCode}")
            return JSONObject(h.inputStream.use { String(it.readBytes(), Charsets.UTF_8) })
        } finally { h.disconnect() }
    }

    // ------------------------------------------------------------ 文案

    fun statusLabel(s: String) = when (s) {
        "received" -> "已收到"; "working" -> "处理中"; "cannot_reproduce" -> "暂时没能复现"
        "fixed" -> "已修复"; "closed" -> "已关闭"; else -> s
    }

    val mainStages = listOf("review", "investigating", "merge_pending", "merged", "released")

    fun stageLabel(s: String) = when (s) {
        "review" -> "待审查"; "investigating" -> "调查中"; "merge_pending" -> "待合并"; "merged" -> "已合并"
        "released" -> "已发布"; "no_fix" -> "暂未定位"; "closed" -> "已关闭"; else -> s
    }

    fun stageHint(s: String) = when (s) {
        "review" -> "开发者还没开始看，排队中"
        "investigating" -> "开发者正在查原因、改代码"
        "merge_pending" -> "已经改好，等开发者审核代码"
        "merged" -> "修复已进主线，会带在下一个版本里"
        "released" -> "带着修复的新版本已发布，更新后就好"
        "no_fix" -> "暂时没找到原因，补充录屏能帮大忙"
        "closed" -> "这条反馈已经关闭"
        else -> ""
    }

    fun bytes(n: Long): String = me.rrmm.yinduo.data.ByteText.file(n)

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }

    private fun stagesOf(a: JSONArray?): List<Stage> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Stage(it.optString("stage"), it.optString("at")) } }
    }
}
