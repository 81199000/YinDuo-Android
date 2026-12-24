package me.rrmm.yinduo.netease

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.net.ApiException
import me.rrmm.yinduo.net.Http
import me.rrmm.yinduo.net.KeyValueStore
import me.rrmm.yinduo.net.NeedLoginException
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.util.UUID
import kotlin.random.Random

/**
 * 网易云传输层：自己管 Cookie（存 KeyValueStore），发 weapi / eapi / 普通 api 请求。
 * 请求头、加密头字段和 iOS 版保持一致，避免被判成风险环境（-460）。
 */
class NeteaseClient(
    private val store: KeyValueStore,
    private val http: OkHttpClient = Http.client,
) {
    private val lock = Any()
    private val cookies: MutableMap<String, String> = loadCookies()
    val deviceId: String = loadDeviceId()

    val isLoggedIn: Boolean get() = cookie("MUSIC_U") != null

    fun cookie(name: String): String? = synchronized(lock) { cookies[name] }

    fun setCookies(new: Map<String, String>) {
        synchronized(lock) {
            for ((k, v) in new) if (v.isNotEmpty() && v != "\"\"") cookies[k] = v
            persist()
        }
    }

    fun clearAuth() {
        synchronized(lock) {
            cookies.remove("MUSIC_U"); cookies.remove("__csrf")
            persist()
        }
    }

    // ---- 请求 ----

    suspend fun eapi(path: String, payload: Map<String, Any?> = emptyMap(),
                     overrides: Map<String, String> = emptyMap()): JSONObject {
        val now = System.currentTimeMillis()
        val header = linkedMapOf(
            "os" to "pc", "appver" to "3.1.17.204416",
            "osver" to "Microsoft-Windows-10-Professional-build-19045-64bit",
            "deviceId" to deviceId, "versioncode" to "140", "mobilename" to "",
            "buildver" to (now / 1000).toString(), "resolution" to "1920x1080", "channel" to "netease",
            "requestId" to "${now}_${Random.nextInt(0, 10000).toString().padStart(4, '0')}",
            "__csrf" to (cookie("__csrf") ?: ""),
        )
        cookie("MUSIC_U")?.let { header["MUSIC_U"] = it }
        cookie("NMTID")?.let { header["NMTID"] = it }
        header.putAll(overrides)
        val body = JSONObject()
        for ((k, v) in payload) body.put(k, v)
        body.put("header", JSONObject(header as Map<*, *>))
        body.put("e_r", false)
        val form = NeteaseCrypto.eapi("/api$path", body.toString())
        val req = Request.Builder()
            .url("https://interface.music.163.com/eapi$path")
            .header("User-Agent", eapiUserAgent(header["os"] ?: "pc", header["appver"] ?: "", header["osver"] ?: ""))
            .header("Referer", "https://music.163.com")
            .header("Cookie", cookieHeader(overrides = header))
            .post(form(form))
            .build()
        return perform(req)
    }

    /** 网页 /api 通道（iOS NeteaseClient.api）：关注歌手走这里，EAPI 会被拒 -460。 */
    suspend fun api(path: String, fields: Map<String, String>, overrides: Map<String, String> = emptyMap()): JSONObject {
        val req = Request.Builder()
            .url("https://music.163.com/api$path")
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15")
            .header("Referer", "https://music.163.com/")
            .header("Cookie", cookieHeader(overrides = overrides))
            .post(form(fields))
            .build()
        return perform(req)
    }

    suspend fun weapi(path: String, payload: Map<String, Any?> = emptyMap()): JSONObject {
        val csrf = cookie("__csrf") ?: ""
        val body = JSONObject()
        for ((k, v) in payload) body.put(k, v)
        body.put("csrf_token", csrf)
        val sep = if (path.contains("?")) "&" else "?"
        val full = if (csrf.isNotEmpty()) "$path${sep}csrf_token=$csrf" else path
        val req = Request.Builder()
            .url("https://music.163.com/weapi$full")
            .header("User-Agent", WEB_UA)
            .header("Referer", "https://music.163.com")
            .header("Cookie", cookieHeader(extra = mapOf("os" to "pc", "appver" to "3.1.17")))
            .post(form(NeteaseCrypto.weapi(body.toString())))
            .build()
        return perform(req)
    }

    /** 歌词走 iOS 客户端身份（与上游 MeloX 一致），不影响账号/播放请求。 */
    suspend fun lyricsEapi(path: String, payload: Map<String, Any?>): JSONObject {
        val now = System.currentTimeMillis()
        val header = linkedMapOf(
            "os" to "ios", "appver" to "9.0.90", "osver" to "18.0",
            "buildver" to (now / 1000).toString(), "channel" to "distribution",
            "requestId" to "${now}_0000", "__csrf" to (cookie("__csrf") ?: ""),
        )
        cookie("MUSIC_U")?.let { header["MUSIC_U"] = it }
        val body = JSONObject()
        for ((k, v) in payload.toSortedMap()) body.put(k, v)
        body.put("header", JSONObject(header as Map<*, *>))
        body.put("e_r", false)
        val req = Request.Builder()
            .url("https://interface.music.163.com/eapi$path")
            .header("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148")
            .header("Referer", "https://music.163.com")
            .header("Accept", "*/*")
            .header("Cookie", cookieHeader())
            .post(form(NeteaseCrypto.eapi("/api$path", body.toString())))
            .build()
        return perform(req)
    }

    private suspend fun perform(req: Request): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(req).execute().use { resp ->
            absorb(resp)
            if (!resp.isSuccessful) throw ApiException("网络错误 (${resp.code})", resp.code)
            val text = resp.body?.string().orEmpty()
            val json = try { JSONObject(text) } catch (e: Exception) {
                throw ApiException("数据解析失败")
            }
            val code = json.optInt("code", 200)
            if (code == 301) throw NeedLoginException("网易云")
            json
        }
    }

    /** 业务码检查：大多数接口 200 才算成功；扫码轮询等接口自己看 code。 */
    fun requireOk(json: JSONObject): JSONObject {
        val code = json.optInt("code", 200)
        if (code != 200) {
            val msg = json.optString("message").ifEmpty { json.optString("msg") }.ifEmpty { "接口错误 ($code)" }
            throw ApiException(msg, code)
        }
        return json
    }

    private fun absorb(resp: Response) {
        val got = HashMap<String, String>()
        for (raw in resp.headers("Set-Cookie")) {
            val pair = raw.substringBefore(';')
            val name = pair.substringBefore('=').trim()
            val value = pair.substringAfter('=', "").trim()
            if (name.isNotEmpty() && value.isNotEmpty() && value != "\"\"") got[name] = value
        }
        if (got.isNotEmpty()) setCookies(got)
    }

    private fun cookieHeader(extra: Map<String, String> = emptyMap(),
                             overrides: Map<String, String> = emptyMap()): String {
        val all = synchronized(lock) { HashMap(cookies) }
        for ((k, v) in extra) all.putIfAbsent(k, v)
        all.putAll(overrides)
        return all.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun form(fields: Map<String, String>): FormBody =
        FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()

    private fun loadCookies(): MutableMap<String, String> {
        val raw = store.get(KEY_COOKIES) ?: return HashMap()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.getString(it) }.toMutableMap()
        } catch (_: Exception) { HashMap() }
    }

    private fun persist() { store.put(KEY_COOKIES, JSONObject(cookies as Map<*, *>).toString()) }

    private fun loadDeviceId(): String {
        store.get(KEY_DEVICE)?.takeIf { it.length == 52 }?.let { return it }
        val id = (UUID.randomUUID().toString() + UUID.randomUUID().toString())
            .replace("-", "").uppercase().take(52)
        store.put(KEY_DEVICE, id)
        return id
    }

    companion object {
        private const val KEY_COOKIES = "netease.cookies"
        private const val KEY_DEVICE = "netease.deviceId"
        private const val WEB_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"

        fun eapiUserAgent(os: String, appver: String, osver: String): String = when (os) {
            "ios", "iPhone OS" -> "NeteaseMusic ${appver.ifEmpty { "9.0.90" }}/5038 (iPhone; iOS ${osver.ifEmpty { "16.2" }}; zh_CN)"
            "osx" -> "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) NeteaseMusicDesktop/${appver.ifEmpty { "3.1.3" }}"
            else -> "Mozilla/5.0 (Windows NT 10.0; WIN64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.164 NeteaseMusicDesktop/${appver.ifEmpty { "3.1.17.204416" }}"
        }
    }
}
