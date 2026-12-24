package me.rrmm.yinduo.qishui

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.qishui.QishuiApi.Companion.cookieDictionary
import me.rrmm.yinduo.qishui.QishuiApi.Companion.cookieHeader
import me.rrmm.yinduo.qishui.QishuiApi.Companion.number
import me.rrmm.yinduo.qishui.QishuiApi.Companion.string
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * 汽水扫码登录流程（照 iOS QishuiMusicAPI.qrCode / pollQRCode + YDQishui.startQRLogin / pollQRLogin）。
 * passport 请求全部经 [QishuiPassport]（WebView + 官方 bdms 签名）；确认后用 sessionid 拉 /luna/pc/me 核实再存。
 */
class QishuiLogin(private val context: Context, private val api: QishuiApi, private val prefs: android.content.SharedPreferences) {

    data class QR(val token: String, val scanURL: String, val expiresAt: Long)
    sealed interface State {
        data object Waiting : State
        data object Scanned : State
        data object Processing : State
        data object Expired : State
        data class LoggedIn(val nickname: String) : State
    }

    private class Flow(var cookies: MutableMap<String, String>, var expiresAt: Long) {
        var scanned = false; var transientFailures = 0; var nextPollAt = 0L
    }

    private var flows = HashMap<String, Flow>()
    private var generation = UUID.randomUUID()
    private var passport: QishuiPassport? = null
    var onVerification: ((android.webkit.WebView?) -> Unit)? = null

    private val deviceID: String
    private val installID: String
    private val portraitID: String

    init {
        // 客户端 / 设备标识（不是账号凭证），跨重启复用（iOS restorePassportIdentity）。
        fun digits(key: String, count: Int, make: () -> String): String {
            val s = prefs.getString(key, "").orEmpty()
            if (s.length == count && s.all(Char::isDigit)) return s
            return make().also { prefs.edit().putString(key, it).apply() }
        }
        val r = java.security.SecureRandom()
        deviceID = digits("qishui.passport.deviceID", 16) { (1_000_000_000_000_000L + (r.nextDouble() * 8_999_999_999_999_999L).toLong()).toString() }
        installID = digits("qishui.passport.installID", 15) { (100_000_000_000_000L + (r.nextDouble() * 899_999_999_999_999L).toLong()).toString() }
        portraitID = prefs.getString("qishui.passport.portraitID", null)?.takeIf { it.endsWith(".login") && it.length == 42 }
            ?: (UUID.randomUUID().toString().lowercase() + ".login").also { prefs.edit().putString("qishui.passport.portraitID", it).apply() }
    }

    private fun transport(): QishuiPassport = passport ?: QishuiPassport(context).also { p -> p.onVerification = { onVerification?.invoke(it) }; passport = p }

    fun cancel() {
        generation = UUID.randomUUID()
        flows = HashMap(); sms = null
        passport?.close(); passport = null
    }

    fun cancelVerification() { passport?.cancelVerification() }

    /** passport 请求（iOS send 的 passport 分支）：补齐公共参数 / 请求头，交给 WebView 签名发送。 */
    private suspend fun passportSend(path: String, query: Map<String, String>, form: Map<String, String>?, cookie: String): Pair<JSONObject, String> {
        val trace = UUID.randomUUID().toString().replace("-", "").lowercase()
        val params = linkedMapOf(
            "aid" to "386088", "passport_jssdk_version" to "2.4.13", "passport_jssdk_type" to "normal", "is_from_ttaccountsdk" to "1",
            "language" to "zh", "account_sdk_source" to "web", "p_js_v" to "2.4.13", "p_js_t" to "pro", "p_zt" to "3.3.5", "p_ver" to "1.0.29", "p_bd" to "1.0.0.41",
            "is_from_iesaccountsaas" to "1", "request_host" to "app%3A%2F%2Fresources", "is_new_login" to "1", "device_platform" to "PC", "version_code" to "3.5.2",
            "device_id" to deviceID, "did" to deviceID, "install_id" to installID, "iid" to installID, "biz_trace_id" to trace.take(8))
        params.putAll(query)
        val url = QishuiApi.buildUrl(QishuiApi.Host.PC.base + path, params).toString()
        val headers = linkedMapOf("Accept" to "application/json, text/javascript", "X-Tt-Passport-Verify-Portrait" to portraitID,
            "X-Tt-Passport-Trace-Id" to params["biz_trace_id"]!!, "X-Tt-Trace-Id" to "00-$trace-${trace.take(16)}-01")
        cookieDictionary(cookie).let { c -> (c["passport_csrf_token"] ?: c["passport_csrf_token_default"])?.let { headers["X-Tt-Passport-Csrf-Token"] = it } }
        var body: String? = null
        if (form != null) {
            body = form.entries.sortedBy { it.key }.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            headers["X-Ss-Stub"] = QishuiApi.md5(body.toByteArray()).uppercase()
        }
        val r = transport().send(url, if (form != null) "POST" else "GET", headers, body)
        return r.body to r.cookieHeader
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("*", "%2A").replace("%7E", "~")

    suspend fun qrCode(): QR {
        cancel()
        val gen = generation
        val (body, cookie) = passportSend("/passport/web/get_qrcode/", mapOf("aid" to "386088", "passport_jssdk_version" to "2.4.13",
            "passport_jssdk_type" to "normal", "is_from_ttaccountsdk" to "1", "next" to "https://api.qishui.com", "need_logo" to "false",
            "need_short_url" to "false", "is_new_login" to "1"), null, "")
        QishuiApi.validate(body)
        if (gen != generation) throw CancellationException()
        val data = body.optJSONObject("data") ?: body
        val token = string(data.opt("token"))
        if (token.isEmpty()) throw QishuiApi.QishuiException(QishuiApi.INVALID)
        val scan = scanLoginURL(string(data.opt("qrcode_index_url")))
        val exp = number(data.opt("expire_time"))
        val now = System.currentTimeMillis()
        val expiresAt = if (exp > 1_000_000_000) (exp * 1000).toLong() else now + ((if (exp > 0) minOf(exp, 600.0) else 180.0) * 1000).toLong()
        flows = hashMapOf(token to Flow(cookieDictionary(cookie).toMutableMap(), expiresAt))
        return QR(token, scan, expiresAt)
    }

    private fun require(token: String, gen: UUID) { if (gen != generation || flows[token] == null) throw CancellationException() }

    /** 平台回 2046：跑官方验证组件，过了返回重发请求要带的业务参数。扫码和短信登录共用。 */
    private suspend fun secondVerify(body: JSONObject, cookies: Map<String, String>, check: () -> Unit): Map<String, String> {
        val decision = JSONObject(body.toString())
        body.optJSONObject("data")?.let { d -> d.keys().forEach { decision.put(it, d.opt(it)) } }
        decision.remove("data")
        if (!decision.has("verify_portrait_id")) decision.put("verify_portrait_id", portraitID)
        val general = mapOf("device_id" to deviceID, "install_id" to installID, "did" to deviceID, "iid" to installID, "device_platform" to "PC", "version_code" to "3.5.2")
        if (string(decision.opt("verify_from")) == "verify_center") {
            val payload = JSONObject(decision.toString()).put("aid", "386088"); payload.remove("is_login")
            general.forEach { (k, v) -> payload.put(k, v) }
            val expanded = passportSend("/passport/safe/pack_verify_ways_data/", mapOf("aid" to "386088"), verificationParameters(payload, false), cookieHeader(cookies)).first
            QishuiApi.validate(expanded)
            (expanded.optJSONObject("data") ?: expanded).let { e -> e.keys().forEach { decision.put(it, e.opt(it)) } }
        }
        check()
        val business = verificationParameters(decision.opt("biz_params"))
        transport().verify(decision, general)
        check()
        return business
    }

    // ---- 手机号 + 短信验证码（iOS YDQishui.sendSmsCode / smsLogin） ----
    private class SmsFlow(val mobile: String) { val cookies = HashMap<String, String>() }
    private var sms: SmsFlow? = null

    /** 发验证码，返回多少秒后能重发。发码和登录共用同一个签名通道、设备号和 cookie。 */
    suspend fun sendSmsCode(phone: String): Int {
        val mobile = QishuiSms.mobile(phone) ?: throw QishuiApi.QishuiException("请输入 11 位大陆手机号")
        val flow = sms?.takeIf { it.mobile == mobile } ?: run { cancel(); SmsFlow(mobile).also { sms = it } }
        val body = smsRequest(flow, "/passport/web/send_code/", QishuiSms.sendForm(mobile), listOf(mobile))
        val retry = number((body.optJSONObject("data") ?: body).opt("retry_time") ?: body.opt("retry_time")).toInt()
        return if (retry > 0) retry else 60
    }

    /** 用短信验证码登录，存凭证的步骤和扫码一样，返回昵称。 */
    suspend fun smsLogin(phone: String, code: String): String {
        val mobile = QishuiSms.mobile(phone) ?: throw QishuiApi.QishuiException("请输入 11 位大陆手机号")
        val digits = QishuiSms.code(code) ?: throw QishuiApi.QishuiException("请输入短信里的验证码")
        val flow = sms?.takeIf { it.mobile == mobile } ?: throw QishuiApi.QishuiException("请先获取验证码")
        smsRequest(flow, "/passport/web/sms_login/", QishuiSms.loginForm(mobile, digits), listOf(mobile, digits))
        val sid = flow.cookies["sessionid"] ?: flow.cookies["sessionid_ss"]
        if (sid == null || !QishuiApi.validSessionID(sid)) throw QishuiApi.QishuiException("平台没有下发登录凭证，请重新获取验证码")
        val cookie = cookieHeader(QishuiApi.accountCookies(flow.cookies))
        val creds = QishuiApi.loginCredentials(sid, api.profile(sid, cookie), cookie)
        val check = api.profile(creds)
        if (string(check.opt("id")) != creds["userid"]) throw QishuiApi.QishuiException(QishuiApi.EXPIRED)
        if (sms !== flow) throw CancellationException()
        withContext(Dispatchers.IO) { api.restore(creds) }
        cancel()
        return api.nickname
    }

    private suspend fun smsRequest(flow: SmsFlow, path: String, form: Map<String, String>, secrets: List<String>): JSONObject {
        fun check() { if (sms !== flow) throw CancellationException() }
        fun codeOf(b: JSONObject) = number(b.optJSONObject("data")?.opt("error_code") ?: b.opt("error_code") ?: b.opt("status_code")).toInt()
        var (body, received) = passportSend(path, emptyMap(), form, cookieHeader(flow.cookies))
        check(); flow.cookies.putAll(cookieDictionary(received))
        if (codeOf(body) == 2046) {
            val business = secondVerify(body, flow.cookies) { check() }
            val r = passportSend(path, mapOf("isResend" to "true"), business + form, cookieHeader(flow.cookies))
            body = r.first; received = r.second
            check(); flow.cookies.putAll(cookieDictionary(received))
        }
        val error = codeOf(body)
        if (error != 0) throw QishuiApi.QishuiException(loginError(error, body.optJSONObject("data") ?: body, secrets + secrets.map(QishuiSms::xor5) + flow.cookies.values), error)
        return body
    }

    suspend fun poll(token: String): State {
        val flow = flows[token] ?: return State.Expired
        val now = System.currentTimeMillis()
        if (now >= flow.expiresAt) { flows.remove(token); return State.Expired }
        val gen = generation
        if (now < flow.nextPollAt) return State.Processing
        val query = mapOf("aid" to "386088", "passport_jssdk_version" to "2.4.13", "passport_jssdk_type" to "normal", "is_from_ttaccountsdk" to "1")
        val form = mapOf("token" to token, "need_logo" to "false", "need_short_url" to "false", "is_frontier" to "true", "is_new_login" to "1", "next" to "https://api.qishui.com")
        var (body, received) = passportSend("/passport/web/check_qrconnect/", query, form, cookieHeader(flow.cookies))
        require(token, gen)
        if (number(body.optJSONObject("data")?.opt("error_code") ?: body.opt("error_code")).toInt() == 2046) {
            flow.cookies.putAll(cookieDictionary(received))
            flow.expiresAt = System.currentTimeMillis() + 600_000
            val business = secondVerify(body, flow.cookies) { require(token, gen) }
            val retryForm = business.toMutableMap().apply { putAll(form) }
            val r = passportSend("/passport/web/check_qrconnect/", query + ("isResend" to "true"), retryForm, cookieHeader(flow.cookies))
            body = r.first; received = r.second
            require(token, gen)
        }
        val data = body.optJSONObject("data") ?: body
        val error = number(data.opt("error_code") ?: body.opt("error_code") ?: body.opt("status_code")).toInt()
        val status = string(data.opt("status") ?: data.opt("qr_status") ?: body.opt("status")).lowercase()
        if (status in setOf("expired", "cancelled", "canceled", "timeout", "-1") || error in setOf(2, 10001)) { flows.remove(token); return State.Expired }
        flow.cookies.putAll(cookieDictionary(received))
        flow.cookies.putAll(cookieDictionary(string(data.opt("session_cookie"))))
        flow.scanned = flow.scanned || status in setOf("1", "scanned", "scaned", "confirmed", "3", "success", "confirm")
        if (error != 0) {
            if (error == 7 || (error == 1049 && flow.scanned)) {
                flow.transientFailures += 1
                if (flow.transientFailures <= 3) { flow.nextPollAt = System.currentTimeMillis() + 5000; return State.Processing }
            }
            flows.remove(token)
            throw QishuiApi.QishuiException(loginError(error, data, listOf(token) + flow.cookies.values), error)
        }
        flow.transientFailures = 0; flow.nextPollAt = 0
        return when (status) {
            "new", "unscanned" -> State.Waiting
            "1", "scanned", "scaned" -> State.Scanned
            "confirmed", "3", "success", "confirm" -> {
                // 确认可能先于 sessionid 下发：继续轮询同一个码，不保存未核实的账号。
                val sid = flow.cookies["sessionid"] ?: flow.cookies["sessionid_ss"]
                if (sid == null || !QishuiApi.validSessionID(sid)) return State.Processing
                val cookie = cookieHeader(QishuiApi.accountCookies(flow.cookies))
                val profile = api.profile(sid, cookie)
                require(token, gen)
                flows.remove(token)
                passport?.close(); passport = null
                val creds = QishuiApi.loginCredentials(sid, profile, cookie)
                // iOS activate：再核一遍 → 存凭证。
                val check = api.profile(creds)
                if (string(check.opt("id")) != creds["userid"]) throw QishuiApi.QishuiException(QishuiApi.EXPIRED)
                withContext(Dispatchers.IO) { api.restore(creds) }
                State.LoggedIn(api.nickname)
            }
            else -> throw QishuiApi.QishuiException(QishuiApi.INVALID)
        }
    }

    companion object {
        /** 位图里编的是失效的 sdk-next 页；汽水 App 扫码识别的是 PC 登录路由（iOS scanLoginURL）。 */
        fun scanLoginURL(indexURL: String): String {
            val u = runCatching { android.net.Uri.parse(indexURL) }.getOrNull()
            val token = u?.getQueryParameter("token")
            if (u?.scheme != "https" || u.host != "bff-pc.qishui.com" || token.isNullOrEmpty()) throw QishuiApi.QishuiException(QishuiApi.INVALID)
            val q = "token=" + java.net.URLEncoder.encode(token, "UTF-8").replace("+", "%20") + "&os=Windows&computer_name=" + "Coda%20Dev"
            return "https://bff-pc.qishui.com/light/invoke/scan_login?$q"
        }

        fun verificationParameters(input: Any?, protectingIdentity: Boolean = true): Map<String, String> {
            if (input == null || input == JSONObject.NULL) return emptyMap()
            val obj: Map<String, Any?> = when (input) {
                is JSONObject -> input.keys().asSequence().associateWith { input.opt(it) }
                is String -> {
                    val t = input.trim()
                    if (t.isEmpty()) return emptyMap()
                    runCatching { JSONObject(t) }.getOrNull()?.let { j -> j.keys().asSequence().associateWith { j.opt(it) } } ?: run {
                        if (!t.contains('=') || t.startsWith("{")) throw QishuiApi.QishuiException(QishuiApi.INVALID)
                        t.split('&').mapNotNull { p -> val kv = p.split('=', limit = 2); if (kv[0].isEmpty()) null else
                            java.net.URLDecoder.decode(kv[0], "UTF-8") to java.net.URLDecoder.decode(kv.getOrElse(1) { "" }, "UTF-8") }.toMap()
                    }
                }
                else -> throw QishuiApi.QishuiException(QishuiApi.INVALID)
            }
            val protected = setOf("token", "aid", "cookie", "sessionid", "sessionid_ss", "next", "device_id", "did", "install_id", "iid", "mstoken", "account_sdk_source_info")
            return obj.filterKeys { !protectingIdentity || it.lowercase() !in protected }.mapValues { (_, v) ->
                when (v) { is JSONObject, is org.json.JSONArray -> v.toString(); else -> string(v) }
            }
        }

        fun loginError(code: Int, body: JSONObject, secrets: List<String>): String {
            var d = string(body.opt("description") ?: body.opt("status_msg")).trim()
            for (s in secrets.filter { it.length >= 4 }.sortedByDescending { it.length }) d = d.replace(s, "[已隐藏]")
            d = d.replace(Regex("https?://\\S+"), "[链接已隐藏]")
                .replace(Regex("(?i)(sessionid(?:_ss)?|token|cookie|authorization)\\s*[=:]\\s*[^\\s;,]+"), "$1=[已隐藏]")
            if (d.isEmpty()) d = when (code) {
                1049 -> "平台未接受本次登录请求，请刷新二维码；若仍失败，需要继续核对客户端校验"
                7 -> "平台持续限制登录请求，请稍后刷新二维码"
                2046 -> "平台要求额外安全验证，当前扫码流程尚未完成该验证"
                else -> "平台拒绝本次登录，请刷新二维码后重试"
            }
            return "汽水音乐登录未完成（$code）：${d.take(180)}"
        }
    }
}
