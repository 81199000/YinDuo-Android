package me.rrmm.yinduo.qq

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.rrmm.yinduo.net.AppForeground
import me.rrmm.yinduo.net.Http
import me.rrmm.yinduo.net.KeyValueStore
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * QQ 音乐登录：三种扫码（QQ / 微信 / QQ 音乐 App）+ 手机号验证码。
 * 流程照 iOS YDQQLogin、QQMusicAuth、QQMusicAdditionalLogin 自写移植，只调用官方登录接口，
 * 拿到的 musickey 只存在本机，不上传任何服务器。
 */
enum class QQChannel(val title: String, val hint: String) {
    QQ("QQ", "用手机 QQ 扫码并确认"),
    WECHAT("微信", "用微信扫码并确认"),
    QQMUSIC("QQ 音乐", "用 QQ 音乐 App「扫一扫」扫码并确认"),
    PHONE("手机号", "用手机号和短信验证码登录"),
}

/** code：QQ 接口的业务码（续期 / 核对登录时区分「登录过期」和网络问题）。 */
class QQLoginException(message: String, val code: Int = -1) : Exception(message)

class QQLogin(private val api: QQMusicApi) {
    private val transport = QQLoginTransport(api.store)
    private var phoneNumber: String? = null

    /** 还没扫完的码（同 iOS YDQQLogin.pending）：收起再展开登录块时接着等同一张，不重新出码。 */
    private sealed interface Pending {
        class Qq(val login: PtQrLogin, val png: ByteArray) : Pending
        class Music(val id: String, val png: ByteArray, val expiresAt: Long) : Pending
    }
    private var pending: Pending? = null

    fun canResume(ch: QQChannel): Boolean = when (val p = pending) {
        is Pending.Qq -> ch == QQChannel.QQ
        is Pending.Music -> ch == QQChannel.QQMUSIC && System.currentTimeMillis() < p.expiresAt
        null -> false
    }

    fun cancel() { pending = null }

    /** 出码（或接着等上一张）→ 等扫码确认 → 存凭证，返回昵称。`fresh = false` 且有同渠道没过期的码时不重新出码。 */
    suspend fun scan(ch: QQChannel, fresh: Boolean, onImage: (ByteArray) -> Unit, onStatus: (String) -> Unit): String {
        if (fresh || !canResume(ch)) pending = null
        val r = when (ch) {
            QQChannel.QQ -> {
                val p = pending as? Pending.Qq ?: PtQrLogin().let { l -> Pending.Qq(l, l.fetch()).also { pending = it } }
                onImage(p.png); onStatus("等待使用手机 QQ 扫码")
                val r = try { p.login.poll(onStatus) } catch (e: CancellationException) { throw e } catch (e: Exception) { pending = null; throw e }
                pending = null
                r
            }
            QQChannel.WECHAT -> { pending = null; wechat(onImage, onStatus) }
            QQChannel.QQMUSIC -> musicApp(onImage, onStatus)
            QQChannel.PHONE -> throw QQLoginException("手机号请用验证码登录")
        }
        api.importCredentials(r.first, r.second)
        return r.second
    }

    /** 带登录态的 musicu 调用（收藏 / 歌单写入用）。 */
    suspend fun call(module: String, method: String, param: JSONObject, id: String, key: String, loginType: Int): JSONObject =
        transport.call(module, method, param, id, key, loginType)

    /** 关注歌手一页（music.concern.RelationList，同 iOS followedArtists）。 */
    suspend fun followList(host: String, from: Int, id: String, key: String, loginType: Int): JSONObject =
        transport.call("music.concern.RelationList", "GetFollowSingerList",
            JSONObject().put("HostUin", host).put("From", from).put("Size", 100), id, key, loginType)

    /** 核对登录还在不在（同 iOS QQMusicAPI.sessionValidity）：true 有效 · false 已失效 · null 说不准（网络等）。 */
    suspend fun sessionValid(id: String, key: String, loginType: Int): Boolean? = try {
        transport.call("music.individuation.ListenReportSvr", "GetRank",
            JSONObject().put("type", 1).put("uin", "").put("version", "v2").put("token", ""), id, key, loginType)
        true
    } catch (e: CancellationException) { throw e } catch (e: QQLoginException) {
        if (e.code in EXPIRED_CODES) false else null
    } catch (e: Exception) { null }

    /** musickey 续期（同 iOS QQMusicAuth.renewCredential）：带 refresh_token / refresh_key 调 LoginServer.Login。 */
    internal suspend fun renew(saved: Map<String, String>): Map<String, String> {
        val id = saved["uin"].orEmpty(); val key = saved["musickey"].orEmpty()
        val lt = saved["music_login_type"]?.toIntOrNull() ?: 2
        val fields = JSONObject().put("openid", saved["openid"] ?: "").put("refresh_token", saved["refresh_token"] ?: "")
            .put("str_musicid", id).put("musickey", key).put("unionid", saved["unionid"] ?: "")
            .put("refresh_key", saved["refresh_key"] ?: "").put("loginMode", 2)
        val data = transport.loginCall("Login", fields, JSONObject().put("qq", id).put("authst", key).put("tmeLoginType", lt),
            cookie = "uin=$id; qqmusic_uin=$id; qm_keyst=$key; qqmusic_key=$key")
        val renewed = credentials(data, lt).first
        if (renewed["uin"] != id) throw QQLoginException("续期返回的账号不一致")
        return renewed
    }

    // ---- 手机号 ----

    suspend fun sendPhoneCode(phone: String): Int {
        val digits = mainlandPhone(phone) ?: throw QQLoginException("请输入 11 位手机号")
        try {
            transport.loginCall("SendPhoneAuthCode", JSONObject().put("tmeAppid", "qqmusic").put("areaCode", "86").put("phoneNo", digits),
                JSONObject().put("tmeLoginMethod", 3))
        } catch (e: Exception) { throw phoneError(e) }
        phoneNumber = digits
        return 60
    }

    suspend fun phoneLogin(phone: String, code: String): String {
        val digits = mainlandPhone(phone) ?: throw QQLoginException("请输入 11 位手机号")
        val c = code.filter { it in '0'..'9' }.takeIf { it.length in 4..8 } ?: throw QQLoginException("请输入短信验证码")
        if (phoneNumber != digits) throw QQLoginException("请先获取验证码")
        val data = try {
            transport.loginCall("Login", JSONObject().put("phoneNo", digits).put("code", c).put("loginMode", 1),
                JSONObject().put("tmeLoginMethod", 3).put("tmeLoginType", 0))
        } catch (e: Exception) { throw phoneError(e) }
        val r = credentials(data, 2)
        phoneNumber = null
        api.importCredentials(r.first, r.second)
        return r.second
    }

    private fun phoneError(e: Exception): Exception {
        if (e is CancellationException) return e
        val code = e.message?.let { m ->
            val o = m.lastIndexOf('（'); val c = m.lastIndexOf('）')
            if (o in 0 until c) m.substring(o + 1, c).toIntOrNull() else null
        } ?: return e
        return QQLoginException(when (code) {
            20276 -> "QQ 音乐要求先过人机验证（20276），App 里还接不了，请改用扫码登录"
            100001 -> "验证码发送太频繁（100001），请稍后再试"
            104604 -> "操作太频繁（104604），请稍后再试"
            20271 -> "验证码错误（20271）"
            20261 -> "登录参数错误（20261）"
            20279 -> "这个账号登录的设备数已到上限（20279）"
            20277, 20278, 20450 -> "账号受限（$code），请到 QQ 音乐 App 里处理"
            1000, 104400, 104401 -> "QQ 音乐拒绝了这次请求（$code），请核对手机号和验证码"
            else -> "QQ 音乐手机号登录失败（$code）"
        })
    }

    // ---- 微信 ----

    private suspend fun wechat(onImage: (ByteArray) -> Unit, onStatus: (String) -> Unit): Pair<Map<String, String>, String> {
        val appId = "wx48db31d50e334801"
        val entry = "https://open.weixin.qq.com/connect/qrconnect"
        val client = Http.client.newBuilder().readTimeout(30, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
        val url = entry.toHttpUrl().newBuilder()
            .addQueryParameter("appid", appId)
            .addQueryParameter("redirect_uri", "https://y.qq.com/portal/wx_redirect.html?login_type=2&surl=https://y.qq.com/")
            .addQueryParameter("response_type", "code").addQueryParameter("scope", "snsapi_login")
            .addQueryParameter("state", "STATE")
            .addQueryParameter("href", "https://y.qq.com/mediastyle/music_v17/src/css/popup_wechat.css#wechat_redirect").build()
        val page = io { client.text(Request.Builder().url(url).build()) }
        val uuid = Regex("uuid=([A-Za-z0-9_-]+)\"").find(page)?.groupValues?.get(1)
            ?: throw QQLoginException("微信二维码获取失败")
        val img = io { client.bytes(Request.Builder().url("https://open.weixin.qq.com/connect/qrcode/$uuid").header("Referer", entry).build()) }
        onImage(img); onStatus("等待使用微信扫码")
        val deadline = System.currentTimeMillis() + 180_000
        var scanned = false
        while (System.currentTimeMillis() < deadline) {
            val poll = "https://lp.open.weixin.qq.com/connect/l/qrconnect".toHttpUrl().newBuilder()
                .addQueryParameter("uuid", uuid).addQueryParameter("_", System.currentTimeMillis().toString())
                .apply { if (scanned) addQueryParameter("last", "404") }.build()
            AppForeground.waitActive()
            val text = try {
                AppForeground.request { io { client.text(Request.Builder().url(poll).header("Referer", "https://open.weixin.qq.com/").build()) } }
            } catch (e: AppForeground.Away) { continue } catch (e: java.io.InterruptedIOException) { continue }
            val m = Regex("window\\.wx_errcode\\s*=\\s*(\\d+);\\s*window\\.wx_code\\s*=\\s*'([^']*)'").find(text)
                ?: throw QQLoginException("微信扫码状态解析失败")
            when (m.groupValues[1]) {
                "408" -> continue
                "404" -> { scanned = true; onStatus("已扫码，请在微信里点确认") }
                "405" -> {
                    val code = m.groupValues[2].ifEmpty { throw QQLoginException("微信没返回授权码") }
                    val data = transport.loginCall("Login", JSONObject().put("code", code).put("strAppid", appId),
                        JSONObject().put("tmeLoginType", 1))
                    return credentials(data, 1)
                }
                "402" -> throw expired()
                "403" -> throw QQLoginException("微信已取消登录")
                else -> throw QQLoginException("微信扫码失败（${m.groupValues[1]}）")
            }
        }
        throw expired()
    }

    // ---- QQ 音乐 App（MQTT over WebSocket） ----

    private suspend fun musicApp(onImage: (ByteArray) -> Unit, onStatus: (String) -> Unit): Pair<Map<String, String>, String> {
        val qr = pending as? Pending.Music ?: run {
            val data = transport.loginCall("CreateQRCode", JSONObject().put("tmeAppID", "qqmusic").put("ct", 11).put("cv", 14090008),
                JSONObject().put("ct", 23).put("cv", 0))
            val id = data.optString("qrcodeID").ifEmpty { throw QQLoginException("QQ 音乐 App 二维码获取失败") }
            val png = Base64.decode(data.optString("qrcode").substringAfterLast(','), Base64.DEFAULT)
            val ttl = data.optInt("expiresIn", 180).coerceIn(10, 180)
            Pending.Music(id, png, System.currentTimeMillis() + ttl * 1000L).also { pending = it }
        }
        val id = qr.id; val png = qr.png; val expiresAt = qr.expiresAt
        try { return musicAppWait(id, png, expiresAt, onImage, onStatus).also { pending = null } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { pending = null; throw e }
    }

    private suspend fun musicAppWait(id: String, png: ByteArray, expiresAt: Long, onImage: (ByteArray) -> Unit,
                                     onStatus: (String) -> Unit): Pair<Map<String, String>, String> {
        var failures = 0
        var scanned = false
        while (true) {
            AppForeground.waitActive()
            val left = expiresAt - System.currentTimeMillis()
            if (left <= 0) throw expired()
            try {
                return withTimeout(left) {
                    Mqtt.waitLogin(id, onSubscribed = {
                        failures = 0
                        onImage(png)
                        onStatus(if (scanned) "已扫码，请在 QQ 音乐 App 里点确认" else "等待使用 QQ 音乐 App 扫码")
                    }, onScanned = { scanned = true; onStatus("已扫码，请在 QQ 音乐 App 里点确认") }) { musicId, token, fallback ->
                        val r = transport.loginCall("Login", JSONObject().put("musicid", musicId).put("qrCodeID", id).put("token", token),
                            JSONObject().put("tmeLoginType", 6))
                        credentials(r, fallback)
                    }
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw expired()
            } catch (e: CancellationException) {
                throw e
            } catch (e: QQLoginException) {
                throw e
            } catch (e: Exception) {
                if (++failures >= 15) throw e
                delay(2000)
            }
        }
    }

    companion object {
        fun expired() = QQLoginException("二维码已过期，请刷新")

        /** QQ 判定登录过期的业务码（musicu 1000/104400/104401，fcgi 4000）。 */
        val EXPIRED_CODES = setOf(1000, 4000, 104400, 104401)

        /** 续期 musickey 要用的字段（扫码登录时一并存下）。 */
        val RENEW_KEYS = listOf("openid", "unionid", "refresh_token", "refresh_key", "musickeyCreateTime", "keyExpiresIn")

        fun mainlandPhone(p: String): String? = p.filter { it in '0'..'9' }.takeIf { it.length == 11 && it[0] == '1' }

        /** LoginServer 返回的 data → 凭证 + 昵称（同 iOS QQMusicAdditionalLogin.credentials）。 */
        fun credentials(data: JSONObject, defaultLoginType: Int): Pair<Map<String, String>, String> {
            val id = listOf(data.optString("str_musicid"), data.optString("musicid")).firstOrNull { it.isNotEmpty() && it != "0" }
            val key = data.optString("musickey")
            if (id == null || key.isEmpty()) throw QQLoginException("QQ 音乐凭证解析失败")
            val lt = if (data.has("loginType")) data.optInt("loginType", defaultLoginType) else defaultLoginType
            val m = mutableMapOf("uin" to id, "musickey" to key, "music_login_type" to lt.toString())
            for (k in RENEW_KEYS + listOf("encryptUin", "nick", "logo")) data.opt(k)?.toString()?.takeIf { it.isNotEmpty() && it != "null" }?.let { m[k] = it }
            return m to (m["nick"] ?: "QQ 音乐用户")
        }

        /** JS 语义的 hash33 / hash5381（累加用 double，取模 2^32），ptqrtoken 与 oauth g_tk 用。 */
        fun hash33(t: String) = jsHash(0.0, t)
        fun hash5381(t: String) = jsHash(5381.0, t)
        private fun jsHash(seed: Double, t: String): Int {
            var e = seed
            for (ch in t) e = e + toInt32(e).toLong().shl(5).toInt().toDouble() + ch.code
            return toInt32(e) and 0x7fffffff
        }
        private fun toInt32(d: Double): Int {
            var r = d % 4294967296.0; if (r < 0) r += 4294967296.0
            return r.toLong().toInt()
        }
    }
}

// ---------------------------------------------------------------------------
// QQ 扫码：ptlogin 二维码 → graph.qq.com OAuth → QQConnectLogin 换 musickey
// ---------------------------------------------------------------------------

internal class PtQrLogin {
    private val http = Http.client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val jar = mutableListOf<Cookie>()
    private var qrsig = ""

    suspend fun poll(onStatus: (String) -> Unit): Pair<Map<String, String>, String> {
        var failures = 0
        while (true) {
            AppForeground.pause(2500)
            val parsed = try { AppForeground.request { io { pollOnce() } }.also { failures = 0 } }
                catch (e: AppForeground.Away) { continue } catch (e: CancellationException) { throw e } catch (e: QQLoginException) { throw e }
                catch (e: Exception) { if (++failures >= 15) throw e; continue }
            when (parsed.first) {
                "0" -> {
                    val url = parsed.second ?: throw QQLoginException("登录成功但凭证获取失败")
                    val creds = io { completeOAuth(url) }
                    val nick = parsed.third.trim().takeIf { it.isNotEmpty() } ?: "QQ 音乐用户"
                    return creds to nick
                }
                "65", "68" -> throw QQLogin.expired()
                "67" -> onStatus("已扫码，请在 QQ 里点确认")
                else -> onStatus("等待使用手机 QQ 扫码")
            }
        }
    }

    private fun send(b: Request.Builder, url: HttpUrl, extra: String? = null): Response {
        val pairs = cookiesFor(url).map { "${it.name}=${it.value}" }.toMutableList()
        if (extra != null) pairs += extra
        b.header("User-Agent", UA)
        if (pairs.isNotEmpty()) b.header("Cookie", pairs.joinToString("; "))
        val r = http.newCall(b.url(url).build()).execute()
        for (c in Cookie.parseAll(url, r.headers)) {
            jar.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
            if (c.expiresAt > System.currentTimeMillis()) jar += c
        }
        return r
    }

    private fun cookiesFor(url: HttpUrl) = jar.filter { it.matches(url) && it.expiresAt > System.currentTimeMillis() }.sortedByDescending { it.path.length }
    private fun value(name: String) = jar.lastOrNull { it.name == name }?.value

    suspend fun fetch(): ByteArray = io {
        jar.clear(); qrsig = ""
        runCatching { send(Request.Builder(), XLOGIN.toHttpUrl()).close() }
        val url = "https://ssl.ptlogin2.qq.com/ptqrshow".toHttpUrl().newBuilder()
            .addQueryParameter("appid", "716027609").addQueryParameter("e", "2").addQueryParameter("l", "M")
            .addQueryParameter("s", "3").addQueryParameter("d", "72").addQueryParameter("v", "4")
            .addQueryParameter("t", String.format(Locale.US, "%.6f", Random.nextDouble()))
            .addQueryParameter("daid", "383").addQueryParameter("pt_3rd_aid", "100497308").build()
        val bytes = send(Request.Builder().header("Referer", "https://xui.ptlogin2.qq.com/"), url).use { it.body?.bytes() ?: ByteArray(0) }
        qrsig = value("qrsig")?.takeIf { it.isNotEmpty() } ?: throw QQLoginException("获取 QQ 二维码失败，请检查网络后重试")
        bytes
    }

    private fun pollOnce(): Triple<String, String?, String> {
        if (qrsig.isEmpty()) return Triple("65", null, "")
        val url = "https://ssl.ptlogin2.qq.com/ptqrlogin".toHttpUrl().newBuilder()
            .addQueryParameter("u1", "https://graph.qq.com/oauth2.0/login_jump")
            .addQueryParameter("ptqrtoken", QQLogin.hash33(qrsig).toString())
            .addQueryParameter("ptredirect", "0").addQueryParameter("h", "1").addQueryParameter("t", "1")
            .addQueryParameter("g", "1").addQueryParameter("from_ui", "1").addQueryParameter("ptlang", "2052")
            .addQueryParameter("action", "0-0-${System.currentTimeMillis()}").addQueryParameter("js_ver", "22080914")
            .addQueryParameter("js_type", "1").addQueryParameter("login_sig", value("pt_login_sig") ?: "")
            .addQueryParameter("pt_uistyle", "40").addQueryParameter("aid", "716027609").addQueryParameter("daid", "383")
            .addQueryParameter("pt_3rd_aid", "100497308").addQueryParameter("o1vId", "49283d5cbb01a744d46314da4608d929").build()
        val text = send(Request.Builder().header("Referer", "https://xui.ptlogin2.qq.com/"), url).use { it.body?.string().orEmpty() }
        return parsePtui(text) ?: throw QQLoginException("QQ 登录接口异常，请重试")
    }

    /** ptuiCB('0','0','url','0','登录成功！','昵称') —— 引号内允许逗号。 */
    private fun parsePtui(text: String): Triple<String, String?, String>? {
        val open = text.indexOf('('); val close = text.lastIndexOf(')')
        if (open < 0 || close <= open) return null
        val inner = text.substring(open + 1, close)
        val parts = Regex("'((?:\\\\.|[^'\\\\])*)'|\"((?:\\\\.|[^\"\\\\])*)\"").findAll(inner).map { m ->
            (m.groups[1]?.value ?: m.groups[2]?.value ?: "").replace("\\'", "'").replace("\\\"", "\"").replace("\\\\", "\\")
        }.toList()
        if (parts.size < 5) return null
        val url = parts.drop(1).firstOrNull { it.startsWith("https://") || it.startsWith("http://") }
        return Triple(parts[0], url, parts.last())
    }

    private fun isQQ(u: HttpUrl) = u.isHttps && (u.host == "qq.com" || u.host.endsWith(".qq.com"))

    private fun completeOAuth(redirect: String): Map<String, String> {
        var current = redirect.toHttpUrl()
        repeat(6) {
            if (!isQQ(current)) throw QQLoginException("QQ 登录跳转地址无效，请重新扫码")
            val extra = if (current.encodedPath == "/check_sig") "qrsig=$qrsig" else null
            val r = send(Request.Builder().header("Referer", "https://xui.ptlogin2.qq.com/"), current, extra)
            r.close()
            if (r.code >= 400) throw QQLoginException("QQ 扫码已确认，但登录会话建立失败，请重新扫码")
            val loc = r.header("Location")
            if (r.code !in 300..399 || loc == null) return@repeat
            current = current.resolve(loc) ?: return@repeat
        }
        val auth = "https://graph.qq.com/oauth2.0/authorize".toHttpUrl()
        val graph = cookiesFor(auth)
        val gkey = graph.firstOrNull { it.name == "p_skey" }?.value ?: graph.firstOrNull { it.name == "skey" }?.value ?: ""
        if (gkey.isEmpty()) throw QQLoginException("QQ 扫码已确认，但未取得授权会话，请重新扫码")
        val form = FormBody.Builder()
            .add("response_type", "code").add("client_id", "100497308")
            .add("redirect_uri", "https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/")
            .add("scope", "all").add("state", "state").add("switch", "").add("from_ptlogin", "1")
            .add("src", "1").add("update_auth", "1").add("openapi", "80901010_1030")
            .add("g_tk", QQLogin.hash5381(gkey).toString()).add("auth_time", System.currentTimeMillis().toString())
            .add("ui", "DFEC5395-9E69-4D3E-96A6-300BB770874D").build()
        val ar = send(Request.Builder().post(form).header("Referer", "https://graph.qq.com/"), auth)
        ar.close()
        val cb = ar.header("Location")?.let { auth.resolve(it) }
        val code = cb?.takeIf { ar.code in 300..399 && isQQ(it) }?.queryParameter("code")
            ?: throw QQLoginException("QQ 授权未返回凭证（HTTP ${ar.code}），请重新扫码")
        val body = JSONObject()
            .put("comm", JSONObject().put("g_tk", 5381).put("platform", "yqq").put("ct", 24).put("cv", 0))
            .put("req", JSONObject().put("module", "QQConnectLogin.LoginServer").put("method", "QQLogin").put("param", JSONObject().put("code", code)))
        val login = "https://u.y.qq.com/cgi-bin/musicu.fcg".toHttpUrl()
        val text = send(Request.Builder().post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("Referer", "https://y.qq.com/"), login).use { r ->
            if (!r.isSuccessful) throw QQLoginException("QQ 授权已完成，但 QQ 音乐登录失败，请重试")
            r.body?.string().orEmpty()
        }
        val json = runCatching { JSONObject(text) }.getOrNull() ?: throw QQLoginException("QQ 音乐登录返回异常，请重试")
        json.optInt("code", 0).let { if (it != 0) throw QQLoginException("QQ 音乐拒绝登录（$it），请重新扫码") }
        val req = json.optJSONObject("req")
        req?.optInt("code", 0)?.let { if (it != 0) throw QQLoginException("QQ 音乐凭证换取失败（$it），请重新扫码") }
        val data = req?.optJSONObject("data") ?: JSONObject()
        val key = data.optString("musickey").ifEmpty { value("qqmusic_key") ?: value("qm_keyst") ?: "" }
        val id = listOf(data.optString("str_musicid"), data.optString("musicid"), value("uin")?.trimStart('o')?.trimStart('0') ?: "")
            .firstOrNull { it.isNotEmpty() && it.any { c -> c != '0' } && it.all { c -> c.isDigit() } }
        if (id == null || key.isEmpty()) throw QQLoginException("QQ 已授权，但未取得 QQ 音乐登录凭证，请重新扫码")
        val lt = data.optInt("loginType", 2).takeIf { it in 1..2 } ?: 2
        val m = mutableMapOf("uin" to id, "musickey" to key, "music_login_type" to lt.toString())
        for (k in QQLogin.RENEW_KEYS + "encryptUin") data.opt(k)?.toString()?.takeIf { it.isNotEmpty() && it != "null" }?.let { m[k] = it }
        return m
    }

    companion object {
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        const val XLOGIN = "https://xui.ptlogin2.qq.com/cgi-bin/xlogin?appid=716027609&daid=383&style=33&login_text=%E7%99%BB%E5%BD%95&hide_title_bar=1&hide_border=1&target=self&s_url=https%3A%2F%2Fgraph.qq.com%2Foauth2.0%2Flogin_jump&pt_3rd_aid=100497308&theme=2&verify_theme="
    }
}

// ---------------------------------------------------------------------------
// music.login.LoginServer（Android 客户端通道）：设备 QIMEI → GetSession → 调方法
// ---------------------------------------------------------------------------

internal class QQLoginTransport(private val store: KeyValueStore) {
    private val http = Http.client.newBuilder().readTimeout(25, TimeUnit.SECONDS).build()

    private class Device(val o: JSONObject) {
        val comm: JSONObject get() = JSONObject()
            .put("ct", 11).put("cv", 14090008).put("v", 14090008).put("chid", "10003505").put("tmeAppID", "qqmusic")
            .put("QIMEI", o.optString("qimei")).put("QIMEI36", o.optString("qimei36"))
            .put("OpenUDID", o.getString("openID")).put("udid", o.getString("openID")).put("OpenUDID2", o.getString("openID"))
            .put("aid", o.getString("androidID")).put("os_ver", "10").put("phonetype", "MI 6")
            .put("devicelevel", "29").put("newdevicelevel", "29").put("rom", o.getString("fingerprint"))
            .apply { o.optString("uid").takeIf { it.isNotEmpty() }?.let { put("uid", it) }; o.optString("sid").takeIf { it.isNotEmpty() }?.let { put("sid", it) } }

        companion object {
            fun create(): Device {
                val digits = List(14) { Random.nextInt(10) }
                val sum = digits.withIndex().sumOf { (i, d) -> val v = if (i % 2 == 0) d else d * 2; if (v > 9) v - 9 else v }
                return Device(JSONObject()
                    .put("openID", hex(32)).put("androidID", hex(16))
                    .put("fingerprint", "xiaomi/iarim/sagit:10/eomam.200122.001/${Random.nextInt(1_000_000, 10_000_000)}:user/release-keys")
                    .put("imei", (digits + (10 - sum % 10) % 10).joinToString(""))
                    .put("kernel", "Linux 5.4.0-54-generic-${hex(8)} (android-build@google.com)"))
            }
        }
    }

    private fun load(): Device = store.get(KEY)?.let { runCatching { Device(JSONObject(it)) }.getOrNull() } ?: Device.create().also { save(it) }
    private fun save(d: Device) = store.put(KEY, d.o.toString())

    private suspend fun ready(): Device = io {
        val d = load()
        if (d.o.optLong("qimeiExpiry") > System.currentTimeMillis() && d.o.optString("sid").isNotEmpty()) return@io d
        if (d.o.optLong("qimeiExpiry") <= System.currentTimeMillis()) {
            try { fetchQimei(d, System.currentTimeMillis()) } catch (e: ClockError) { fetchQimei(d, e.serverTime) }
        }
        val data = rpc(d, "music.getSession.session", "GetSession",
            JSONObject().put("uid", d.o.optString("uid")).put("vkey", 0).put("caller", 0), JSONObject())
        val s = data.optJSONObject("session")
        val uid = s?.opt("uid")?.toString()?.takeIf { it.isNotEmpty() }
        val sid = s?.opt("sid")?.toString()?.takeIf { it.isNotEmpty() }
        if (uid == null || sid == null) throw QQLoginException("QQ 音乐会话初始化失败")
        d.o.put("uid", uid).put("sid", sid); save(d); d
    }

    suspend fun loginCall(method: String, params: JSONObject, comm: JSONObject, cookie: String? = null): JSONObject {
        val d = ready()
        return io { rpc(d, "music.login.LoginServer", method, params, comm, cookie) }
    }

    /** 带登录态的 musicu 调用（同 iOS QQMusicCollectionTransport.call）。 */
    suspend fun call(module: String, method: String, param: JSONObject, id: String, key: String, loginType: Int): JSONObject {
        val d = ready()
        return io { rpc(d, module, method, param, JSONObject().put("qq", id).put("authst", key).put("tmeLoginType", loginType),
            "uin=$id; qqmusic_uin=$id; qm_keyst=$key; qqmusic_key=$key") }
    }

    private fun rpc(d: Device, module: String, method: String, param: JSONObject, overrides: JSONObject, cookie: String? = null): JSONObject {
        val comm = d.comm
        overrides.keys().forEach { comm.put(it, overrides.get(it)) }
        val body = JSONObject().put("comm", comm).put("req_0", JSONObject().put("module", module).put("method", method).put("param", param))
        val text = http.text(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .header("User-Agent", "QQMusic 14090008(android 10)")
            .apply { if (cookie != null) header("Cookie", cookie) }
            .post(body.toString().toRequestBody("application/json".toMediaType())).build())
        val json = runCatching { JSONObject(text) }.getOrNull() ?: throw QQLoginException("QQ 音乐 $method 返回异常")
        fun check(v: Any?) { val c = (v as? Number)?.toInt() ?: throw QQLoginException("QQ 音乐 $method 返回异常"); if (c != 0) throw QQLoginException("QQ 音乐 $method 失败（$c）", c) }
        check(json.opt("code"))
        val blk = json.optJSONObject("req_0") ?: throw QQLoginException("QQ 音乐 $method 返回异常")
        check(blk.opt("code"))
        if (blk.has("subcode")) check(blk.opt("subcode"))
        return blk.optJSONObject("data") ?: throw QQLoginException("QQ 音乐 $method 返回异常")
    }

    private class ClockError(val serverTime: Long) : Exception()

    private fun fetchQimei(d: Device, now: Long) {
        val ts = now / 1000
        val appKey = "0AND0HD6FE4HY80F"
        val key = hex(16); val nonce = hex(16)
        val extra = "{\"appKey\":\"$appKey\"}"
        val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val month = utc.format(Date(now)).take(7)
        val beaconDate = "$month-01${Random.nextInt(100_000, 1_000_000)}.${Random.nextInt(100_000_000, 1_000_000_000)}"
        val dated = setOf(1, 2, 13, 14, 17, 18, 21, 22, 25, 26, 29, 30, 33, 34, 37, 38)
        val beacon = (1..40).joinToString("") { i ->
            val v = when { i == 3 -> "0000000000000000"; i == 4 -> hex(16).replace('0', '1'); i in dated -> beaconDate; else -> Random.nextInt(10_000).toString() }
            "k$i:$v;"
        }
        val uptime = utc.format(Date(now - Random.nextLong(0, 14_400_000))).replace('T', ' ').take(19)
        val reserved = JSONObject().put("harmony", "0").put("clone", "0").put("containe", "")
            .put("oz", "UhYmelwouA+V2nPWbOvLTgN2/m8jwGB+yUB5v9tysQg=").put("oo", "Xecjt+9S1+f8Pz2VLSxgpw==")
            .put("kelong", "0").put("uptimes", uptime).put("multiUser", "0").put("bod", "Xiaomi").put("dv", "sagit")
            .put("firstLevel", "").put("manufact", "Xiaomi").put("name", "MI 6").put("host", "se.infra").put("kernel", d.o.getString("kernel"))
        val payload = JSONObject().put("androidId", d.o.getString("androidID")).put("platformId", 1).put("appKey", appKey)
            .put("appVersion", "14.9.0.8").put("beaconIdSrc", beacon).put("brand", "Xiaomi").put("channelId", "10003505")
            .put("cid", "").put("imei", d.o.getString("imei")).put("imsi", "").put("mac", "").put("model", "MI 6")
            .put("networkType", "unknown").put("oaid", "").put("osVersion", "Android 10,level 29").put("qimei", "").put("qimei36", "")
            .put("sdkVersion", "1.2.13.6").put("targetSdkVersion", "33").put("audit", "").put("userId", "{}")
            .put("packageId", "com.tencent.qqmusic").put("deviceType", "Phone").put("sdkName", "").put("reserved", reserved.toString())
        val wrapped = Base64.encodeToString(rsa(key.toByteArray()), Base64.NO_WRAP)
        val params = Base64.encodeToString(aes(payload.toString().toByteArray(), key.toByteArray()), Base64.NO_WRAP)
        val body = JSONObject().put("app", 0).put("os", 1).put("qimeiParams", JSONObject()
            .put("key", wrapped).put("params", params).put("time", ts.toString()).put("nonce", nonce)
            .put("sign", md5(wrapped + params + (ts * 1000) + nonce + "ZdJqM15EeO2zWc08" + extra)).put("extra", extra))
        val r = http.newCall(Request.Builder().url("https://api.tencentmusic.com/tme/trpc/proxy")
            .header("method", "GetQimei").header("service", "trpc.tme_datasvr.qimeiproxy.QimeiProxy")
            .header("appid", "qimei_qq_android").header("sign", md5("qimei_qq_androidpzAuCmaFAaFaHrdakPjLIEqKrGnSOOvH$ts"))
            .header("User-Agent", "QQMusic").header("timestamp", ts.toString())
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute()
        val (status, text, dateHeader) = r.use { Triple(it.code, it.body?.string().orEmpty(), it.header("Date")) }
        val outer = runCatching { JSONObject(text) }.getOrNull()
        val innerAny = outer?.opt("data")
        val inner = (innerAny as? JSONObject) ?: (innerAny as? String)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val data = inner?.optJSONObject("data")
        val q16 = data?.optString("q16").orEmpty(); val q36 = data?.optString("q36").orEmpty()
        if (status != 200 || q16.isEmpty() || q36.isEmpty()) {
            val server = dateHeader?.let { runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).parse(it)?.time }.getOrNull() }
            if (server != null && kotlin.math.abs(server - now) > 300_000) throw ClockError(server)
            throw QQLoginException("QQ 音乐设备验证失败（${inner?.opt("code") ?: outer?.opt("code") ?: status}）")
        }
        d.o.put("qimei", q16).put("qimei36", q36).put("qimeiExpiry", System.currentTimeMillis() + 86_400_000L)
        save(d)
    }

    companion object {
        private const val KEY = "qq.login.device"
        private const val PUB = "MIGJAoGBAMQjGDCi61/CgnFwZB552A/sUb2poi5LSrN9HyBaSuRNkozaJYefZqNCkFFmMxKhJ/r4oka9qvY5GEF+kNfJW1kIqmotD4UuSmdwKUpUisHC/o8fJS+4JvSshquaAOfOR9ACpW58S1HriJrMYMpq28n3LoH00xsd10ZIBSZFMKsdAgMBAAE="

        /** PKCS#1 RSAPublicKey DER：SEQUENCE { INTEGER n, INTEGER e }。 */
        private fun rsa(data: ByteArray): ByteArray {
            val der = Base64.decode(PUB, Base64.DEFAULT)
            var i = 0
            fun len(): Int { val b = der[i++].toInt() and 0xff; if (b < 0x80) return b; var n = 0; repeat(b and 0x7f) { n = (n shl 8) or (der[i++].toInt() and 0xff) }; return n }
            fun int(): BigInteger { check(der[i++].toInt() == 0x02); val l = len(); return BigInteger(1, der.copyOfRange(i, i + l)).also { i += l } }
            check(der[i++].toInt() == 0x30); len()
            val n = int(); val e = int()
            val pk = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
            return Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, pk) }.doFinal(data)
        }

        private fun aes(data: ByteArray, key: ByteArray): ByteArray =
            Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(key)) }.doFinal(data)

        private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

// ---------------------------------------------------------------------------
// QQ 音乐 App 扫码：wss://mu.y.qq.com MQTT 5 订阅 management.qrcode_login/<id>
// ---------------------------------------------------------------------------

private object Mqtt {
    suspend fun <T> waitLogin(id: String, onSubscribed: () -> Unit, onScanned: () -> Unit,
                              onCookies: suspend (Long, String, Int) -> T): T {
        var path = "/ws/handshake"
        for (redirect in 0..3) {
            val inbox = Channel<ByteArray>(Channel.UNLIMITED)
            val ws = Http.client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build().newWebSocket(
                Request.Builder().url("wss://mu.y.qq.com$path").header("Sec-WebSocket-Protocol", "mqtt").build(),
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) { inbox.trySend(bytes.toByteArray()) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { inbox.close(t) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { inbox.close(java.io.IOException("closed $code")) }
                })
            try {
                val reader = Reader(inbox)
                ws.send(connect(id).toByteString())
                val hs = reader.next()
                if (hs.first shr 4 != 2 || hs.second.size < 3) throw QQLoginException("QQ 音乐 App 扫码握手失败")
                val reason = hs.second[1].toInt() and 0xff
                if (reason != 0) {
                    val ref = properties(hs.second, 2).first["serverReference"]
                    if (reason !in listOf(0x9c, 0x9d) || redirect >= 3 || ref == null || !Regex("^[A-Za-z0-9._:-]+$").matches(ref))
                        throw QQLoginException("QQ 音乐 App 扫码连接被拒绝（$reason）")
                    path = "/ws/handshake/$ref"
                    continue
                }
                ws.send(subscribe(id).toByteString())
                return coroutineScope {
                    val ping = launch { while (true) { delay(30_000); ws.send(byteArrayOf(0xc0.toByte(), 0).toByteString()) } }
                    try {
                        while (true) {
                            val p = reader.next()
                            when (p.first shr 4) {
                                9 -> {
                                    val code = p.second.lastOrNull()?.toInt()?.and(0xff) ?: 0xff
                                    if (code >= 0x80) throw QQLoginException("QQ 音乐 App 扫码订阅失败")
                                    onSubscribed()
                                }
                                3 -> {
                                    val (type, payload) = event(p)
                                    when (type) {
                                        "scanned" -> onScanned()
                                        "cookies" -> {
                                            val jar = payload.optJSONObject("cookies")
                                            val mid = jar?.optJSONObject("qqmusic_uin")?.opt("value")?.toString()?.toLongOrNull()
                                            val token = jar?.optJSONObject("qqmusic_key")?.opt("value")?.toString()?.takeIf { it.isNotEmpty() }
                                            if (mid == null || token == null) throw QQLoginException("QQ 音乐 App 凭证解析失败")
                                            val fb = if (jar.optJSONObject("tmeLoginType")?.opt("value")?.toString() == "1") 1 else 6
                                            return@coroutineScope onCookies(mid, token, fb)
                                        }
                                        "timeout" -> throw QQLogin.expired()
                                        "canceled" -> throw QQLoginException("已在 QQ 音乐 App 取消登录")
                                        "loginFailed" -> throw QQLoginException("QQ 音乐 App 登录失败，请刷新二维码")
                                    }
                                }
                            }
                        }
                        @Suppress("UNREACHABLE_CODE") throw IllegalStateException()
                    } finally { ping.cancel() }
                }
            } finally { ws.cancel() }
        }
        throw java.io.IOException("QQ 音乐 App 扫码连接失败")
    }

    private class Reader(val inbox: Channel<ByteArray>) {
        private var buf = ByteArray(0)
        suspend fun next(): Pair<Int, ByteArray> {
            while (true) {
                if (buf.isNotEmpty()) {
                    val l = variable(buf, 1)
                    if (l != null && buf.size >= l.second + l.first) {
                        val end = l.second + l.first
                        val pk = (buf[0].toInt() and 0xff) to buf.copyOfRange(l.second, end)
                        buf = buf.copyOfRange(end, buf.size)
                        return pk
                    }
                }
                if (buf.size >= 1_048_576) throw QQLoginException("QQ 音乐 App 扫码数据异常")
                buf += inbox.receive()
            }
        }
    }

    private fun utf8(s: String): ByteArray { val b = s.toByteArray(); return byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b }
    private fun length(n: Int): ByteArray {
        var r = n; val out = mutableListOf<Byte>()
        do { var b = r and 127; r = r shr 7; if (r > 0) b = b or 128; out += b.toByte() } while (r > 0)
        return out.toByteArray()
    }
    private fun userProps(v: List<Pair<String, String>>) = v.fold(ByteArray(0)) { acc, (k, x) -> acc + byteArrayOf(0x26) + utf8(k) + utf8(x) }
    private fun packet(h: Int, body: ByteArray) = byteArrayOf(h.toByte()) + length(body.size) + body

    fun connect(id: String): ByteArray {
        val props = byteArrayOf(0x15) + utf8("pass") + userProps(listOf("tmeAppID" to "qqmusic", "business" to "management",
            "hashTag" to id, "clientTag" to "management.user", "userID" to id))
        val clientId = "${System.currentTimeMillis()}${Random.nextInt(1000, 10000)}"
        return packet(0x10, utf8("MQTT") + byteArrayOf(5, 2, 0, 45) + length(props.size) + props + utf8(clientId))
    }

    fun subscribe(id: String): ByteArray {
        val props = userProps(listOf("authorization" to "tmelogin", "pubsub" to "unicast"))
        return packet(0x82, byteArrayOf(0, 1) + length(props.size) + props + utf8("management.qrcode_login/$id") + byteArrayOf(0))
    }

    fun event(p: Pair<Int, ByteArray>): Pair<String, JSONObject> {
        val topic = readString(p.second, 0)
        val offset = topic.second + (if (p.first and 6 == 0) 0 else 2)
        val (fields, next) = properties(p.second, offset)
        val payload = runCatching { JSONObject(String(p.second.copyOfRange(next, p.second.size))) }.getOrElse { JSONObject() }
        return (fields["type"] ?: "") to payload
    }

    fun properties(b: ByteArray, offset: Int): Pair<Map<String, String>, Int> {
        val size = variable(b, offset) ?: throw QQLoginException("QQ 音乐 App 扫码数据异常")
        val end = size.second + size.first
        if (end > b.size) throw QQLoginException("QQ 音乐 App 扫码数据异常")
        var c = size.second
        val out = mutableMapOf<String, String>()
        while (c < end) {
            val id = b[c++].toInt() and 0xff
            when (id) {
                0x26 -> { val k = readString(b, c); val v = readString(b, k.second); out[k.first] = v.first; c = v.second }
                0x03, 0x08, 0x12, 0x15, 0x1a, 0x1c, 0x1f, 0x09, 0x16 -> { val v = readString(b, c); if (id == 0x1c) out["serverReference"] = v.first; c = v.second }
                0x13, 0x21, 0x22, 0x23 -> c += 2
                0x02, 0x11, 0x18, 0x27 -> c += 4
                0x01, 0x17, 0x19, 0x24, 0x25, 0x28, 0x29, 0x2a -> c += 1
                0x0b -> c = (variable(b, c) ?: throw QQLoginException("QQ 音乐 App 扫码数据异常")).second
                else -> throw QQLoginException("QQ 音乐 App 扫码数据异常")
            }
            if (c > end) throw QQLoginException("QQ 音乐 App 扫码数据异常")
        }
        return out to end
    }

    private fun readString(b: ByteArray, o: Int): Pair<String, Int> {
        if (o + 2 > b.size) throw QQLoginException("QQ 音乐 App 扫码数据异常")
        val s = o + 2; val e = s + (b[o].toInt() and 0xff) * 256 + (b[o + 1].toInt() and 0xff)
        if (e > b.size) throw QQLoginException("QQ 音乐 App 扫码数据异常")
        return String(b, s, e - s) to e
    }

    /** MQTT 变长整数：返回 (值, 下一个下标)。 */
    private fun variable(b: ByteArray, o: Int): Pair<Int, Int>? {
        var r = 0
        for (i in 0 until 4) {
            if (o + i >= b.size) return null
            val x = b[o + i].toInt() and 0xff
            r = r or ((x and 127) shl (7 * i))
            if (x and 128 == 0) return r to o + i + 1
        }
        return null
    }
}

// ---- 小工具 ----

private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
private fun OkHttpClient.text(r: Request): String = newCall(r).execute().use {
    if (!it.isSuccessful) throw java.io.IOException("HTTP ${it.code}"); it.body?.string().orEmpty()
}
private fun OkHttpClient.bytes(r: Request): ByteArray = newCall(r).execute().use {
    if (!it.isSuccessful) throw java.io.IOException("HTTP ${it.code}"); it.body?.bytes() ?: ByteArray(0)
}
private fun hex(n: Int) = (1..n).map { "0123456789abcdef"[Random.nextInt(16)] }.joinToString("")
