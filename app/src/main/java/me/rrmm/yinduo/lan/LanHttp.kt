package me.rrmm.yinduo.lan

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * 局域网「浏览器登录」用的最小 HTTP/1.1 解析与应答（照 iOS YDLanHTTP.swift，只依赖 org.json，单测可直接跑）。
 * 协议常量与 JSON 形状写死在这里，手机服务（LanLogin）和浏览器页（LanWebPage）共用。
 */
object LanProtocol {
    const val SERVICE_TYPE = "_yinduo-login._tcp"
    const val VERSION = "1"
    const val DEFAULT_PORT = 8899
    /** 服务最长开放时间：10 分钟后自动关闭。 */
    const val LIFETIME_MS = 10 * 60 * 1000L
    /** 安卓版固定顺序与对外显示名（同 iOS 五家）。 */
    val platforms = listOf("qishui" to "汽水", "netease" to "网易云", "qq" to "QQ", "kugou" to "酷狗", "bodian" to "波点")
    val qqChannels = listOf("qq", "wechat", "qqmusic")
    val states = listOf("waiting", "scanned", "expired", "loggedIn", "error")
    fun instanceName(device: String) = "音多-$device"
}

class LanRequest(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: ByteArray) {
    /** body 当 JSON 对象读；不是对象时返回空对象。 */
    val json: JSONObject get() = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrElse { JSONObject() }

    sealed interface Parse {
        data object NeedMore : Parse
        data object Bad : Parse
        class Done(val request: LanRequest, val consumed: Int) : Parse
    }

    companion object {
        /** 头部上限 16KB、正文上限 64KB：这个服务只收很小的 JSON。 */
        const val MAX_HEADER = 16 * 1024
        const val MAX_BODY = 64 * 1024

        fun parse(buf: ByteArray, len: Int = buf.size): Parse {
            var end = -1
            for (i in 0..len - 4) if (buf[i] == '\r'.code.toByte() && buf[i + 1] == '\n'.code.toByte() && buf[i + 2] == '\r'.code.toByte() && buf[i + 3] == '\n'.code.toByte()) { end = i; break }
            if (end < 0) return if (len > MAX_HEADER) Parse.Bad else Parse.NeedMore
            if (end > MAX_HEADER) return Parse.Bad
            val head = String(buf, 0, end, Charsets.UTF_8)
            val lines = head.split("\r\n")
            val start = lines[0].split(' ').filter { it.isNotEmpty() }
            if (start.size != 3 || !start[2].startsWith("HTTP/1.")) return Parse.Bad
            val headers = HashMap<String, String>()
            for (line in lines.drop(1)) {
                if (line.isEmpty()) continue
                val c = line.indexOf(':'); if (c < 0) return Parse.Bad
                headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
            }
            val length = headers["content-length"]?.let { raw -> raw.toIntOrNull()?.takeIf { it in 0..MAX_BODY } ?: return Parse.Bad }
                ?: run { if (headers["transfer-encoding"] != null) return Parse.Bad; 0 }   // 不支持分块
            val bodyStart = end + 4
            if (len - bodyStart < length) return Parse.NeedMore
            val target = start[1].let { if (it.startsWith("/")) it else "/$it" }
            val q = target.indexOf('?')
            val path = if (q < 0) target else target.substring(0, q)
            val query = HashMap<String, String>()
            if (q >= 0) for (kv in target.substring(q + 1).split('&')) {
                if (kv.isEmpty()) continue
                val e = kv.indexOf('=')
                val k = dec(if (e < 0) kv else kv.substring(0, e)); val v = if (e < 0) "" else dec(kv.substring(e + 1))
                query[k] = v
            }
            return Parse.Done(LanRequest(start[0].uppercase(), dec(path), query, headers, buf.copyOfRange(bodyStart, bodyStart + length)), bodyStart + length)
        }

        private fun dec(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
    }
}

object LanResponse {
    private val reasons = mapOf(200 to "OK", 204 to "No Content", 400 to "Bad Request", 404 to "Not Found", 405 to "Method Not Allowed",
        409 to "Conflict", 500 to "Internal Server Error", 503 to "Service Unavailable")

    /** JSON 应答（斜杠不转义）。不做跨域限制：一律带 Access-Control-Allow-*。 */
    fun json(status: Int, obj: JSONObject): ByteArray = raw(status, obj.toString().replace("\\/", "/").toByteArray(), "application/json; charset=utf-8")

    fun raw(status: Int, body: ByteArray, contentType: String?): ByteArray {
        val sb = StringBuilder("HTTP/1.1 $status ${reasons[status] ?: "OK"}\r\n")
        if (contentType != null) sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: Content-Type\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n\r\n")
        return sb.toString().toByteArray() + body
    }

    /** CORS 预检。 */
    val preflight: ByteArray get() = raw(204, ByteArray(0), null)

    // ---- 各接口的 JSON 形状 ----
    class PlatformInfo(val id: String, val name: String, val loggedIn: Boolean, val nickname: String?)

    fun info(build: String, device: String, platforms: List<PlatformInfo>, app: String = "音多"): JSONObject =
        JSONObject().put("app", app).put("build", build).put("device", device).put("platforms", JSONArray().apply {
            for (p in platforms) put(JSONObject().put("id", p.id).put("name", p.name).put("loggedIn", p.loggedIn).put("nickname", p.nickname ?: JSONObject.NULL))
        })

    /** payload 与 image（PNG base64）二选一，另一个为 null。 */
    fun qr(token: String, payload: String?, imageBase64: String?, expiresAtSec: Long): JSONObject =
        JSONObject().put("token", token).put("payload", payload ?: JSONObject.NULL).put("image", imageBase64 ?: JSONObject.NULL).put("expiresAt", expiresAtSec)

    fun poll(state: String, nickname: String? = null, message: String? = null): JSONObject =
        JSONObject().put("state", state).put("nickname", nickname ?: JSONObject.NULL).put("message", message ?: JSONObject.NULL)

    fun failure(message: String, code: Int? = null): JSONObject =
        JSONObject().put("ok", false).put("message", message).put("code", code ?: JSONObject.NULL)
}
