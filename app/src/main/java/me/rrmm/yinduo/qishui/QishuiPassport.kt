package me.rrmm.yinduo.qishui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.rrmm.yinduo.net.Http
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 汽水 passport 签名通道（照 iOS QishuiPassportSession）：
 * 一个藏起来的 WebView 打开 https://api.qishui.com/，加载汽水官方的 bdms 安全 SDK，
 * passport 请求（出码 / 查码 / 短信）都从这个页面里用 XHR 发，由官方 SDK 自己签名（a_bogus / msToken）。
 * 不模拟指纹、不改 UA、不放宽 TLS；Cookie 在 WebView 自己的罐子里。
 * 新号扫码时平台可能要求二次验证（滑块 / 短信），官方验证组件也跑在这个 WebView 里，界面上把它显示出来给用户操作。
 */
class QishuiPassport(private val context: Context) {

    class PassportException(message: String) : Exception(message)

    data class Response(val body: JSONObject, val cookieHeader: String)

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var ready: CompletableDeferred<Unit>? = null
    private var pageLoaded: CompletableDeferred<Unit>? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
    @Volatile private var closed = false
    @Volatile var bridgeActive = false

    /** 正在跑二次验证时给界面显示的 WebView；null = 不需要显示。 */
    var onVerification: ((WebView?) -> Unit)? = null

    val view: WebView? get() = web

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun create(): WebView {
        clearCookies()
        val w = WebView(context.applicationContext)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.databaseEnabled = true
        w.settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.addJavascriptInterface(NativeBridge(), "YDNative")
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { pageLoaded?.complete(Unit) }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                if (request?.isForMainFrame == true) pageLoaded?.completeExceptionally(PassportException("汽水登录安全组件未能加载，请稍后重试"))
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val u = request.url
                if (!request.isForMainFrame) return !(u.toString() == "about:blank" || isOfficial(u.host))
                return !(u.scheme == "https" && u.host == "api.qishui.com")
            }
        }
        // 和 iOS 一样给页面一个桌面窗口尺寸（不挂到窗口上时 innerWidth 是 0）。
        w.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        w.layout(0, 0, 900, 600)
        return w
    }

    /** 每个扫码流程从干净的汽水 Cookie 开始（iOS 用 nonPersistent 数据仓）。只清汽水 / 字节相关域，别的 WebView 登录不动。 */
    private fun clearCookies() {
        val cm = CookieManager.getInstance()
        for (url in listOf("https://api.qishui.com/", "https://bff-pc.qishui.com/", "https://qishui.com/", "https://auth.zijieapi.com/")) {
            val raw = cm.getCookie(url) ?: continue
            for (part in raw.split(';')) {
                val name = part.substringBefore('=').trim()
                if (name.isEmpty()) continue
                val host = android.net.Uri.parse(url).host ?: continue
                cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.$host")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.qishui.com")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=.zijieapi.com")
            }
        }
        cm.flush()
    }

    private inner class NativeBridge {
        @JavascriptInterface fun done(id: String, json: String) { pending.remove(id)?.complete(json) }
        @JavascriptInterface fun fail(id: String, message: String) { pending.remove(id)?.completeExceptionally(PassportException(message)) }

        /** 官方验证组件跨域调 auth.zijieapi.com / bff-pc.qishui.com：本机代发，带同一罐 Cookie（iOS QishuiVerificationBridge）。 */
        @JavascriptInterface fun bridge(id: String, json: String) {
            Thread {
                val reply = runCatching { if (!bridgeActive) null else perform(JSONObject(json)) }.getOrNull()
                main.post {
                    val payload = reply?.toString() ?: "null"
                    web?.evaluateJavascript("window.__ydBridgeReply && window.__ydBridgeReply(${JSONObject.quote(id)}, $payload)", null)
                }
            }.start()
        }
    }

    private fun perform(req: JSONObject): JSONObject? {
        val url = req.optString("url")
        val uri = android.net.Uri.parse(url)
        if (uri.scheme != "https" || uri.host !in setOf("auth.zijieapi.com", "bff-pc.qishui.com") || !uri.userInfo.isNullOrEmpty()) return null
        val method = req.optString("method", "GET").uppercase()
        if (method !in setOf("GET", "POST")) return null
        val b = Request.Builder().url(url)
        val blocked = setOf("cookie", "cookie2", "host", "origin", "referer", "content-length", "connection", "user-agent")
        req.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> if (k.lowercase() !in blocked && !k.lowercase().startsWith("sec-")) b.header(k, h.optString(k)) } }
        req.optString("userAgent").takeIf { it.isNotEmpty() }?.let { b.header("User-Agent", it) }
        b.header("Origin", "https://api.qishui.com").header("Referer", "https://api.qishui.com/")
        val cm = CookieManager.getInstance()
        cm.getCookie(url)?.takeIf { it.isNotEmpty() }?.let { b.header("Cookie", it) }
        if (method == "POST") {
            val type = req.optJSONObject("headers")?.let { h -> h.keys().asSequence().firstOrNull { it.equals("content-type", true) }?.let(h::optString) }
            b.post((if (req.isNull("body")) "" else req.optString("body")).toRequestBody(type?.toMediaTypeOrNull()))
        }
        // 不跟随跳转：Cookie 不能带去别的域。
        Http.client.newBuilder().followRedirects(false).followSslRedirects(false).build().newCall(b.build()).execute().use { r ->
            for (c in r.headers("Set-Cookie")) cm.setCookie(url, c)
            cm.flush()
            val headers = r.headers.names().filter { !it.equals("set-cookie", true) }.joinToString("\r\n") { "$it: ${r.header(it)}" }
            return JSONObject().put("status", r.code).put("body", r.body?.string().orEmpty()).put("headers", headers).put("url", url)
        }
    }

    /** 在页面里跑一段 async 脚本，参数按名字注入成常量，结果 JSON 回传（Android 版 callAsyncJavaScript）。 */
    private suspend fun call(script: String, args: Map<String, Any?>, timeoutMs: Long = 30_000): String {
        val id = UUID.randomUUID().toString()
        val wait = CompletableDeferred<String>()
        pending[id] = wait
        val decl = args.entries.joinToString("") { (k, v) -> "const $k = ${jsonValue(v)};\n" }
        val js = "(async () => {\n$decl$script\n})().then(r => YDNative.done(${JSONObject.quote(id)}, JSON.stringify(r === undefined ? null : r)), " +
            "e => YDNative.fail(${JSONObject.quote(id)}, String((e && e.message) || e)));"
        withContext(Dispatchers.Main) { web?.evaluateJavascript(js, null) ?: throw PassportException("closed") }
        return try { withTimeout(timeoutMs) { wait.await() } } finally { pending.remove(id) }
    }

    private fun jsonValue(v: Any?): String = when (v) {
        null -> "null"
        is String -> JSONObject.quote(v)
        is Number, is Boolean -> v.toString()
        is JSONObject -> v.toString()
        is Map<*, *> -> JSONObject(v.mapKeys { it.key.toString() }).toString()
        else -> JSONObject.quote(v.toString())
    }

    private suspend fun prepare() {
        if (closed) throw kotlinx.coroutines.CancellationException()
        ready?.let { it.await(); return }
        val gate = CompletableDeferred<Unit>()
        ready = gate
        try {
            val loaded = CompletableDeferred<Unit>()
            pageLoaded = loaded
            withContext(Dispatchers.Main) {
                val w = web ?: create().also { web = it }
                w.loadUrl("https://api.qishui.com/")
            }
            withTimeout(20_000) { loaded.await() }
            val ok = call(BOOTSTRAP, mapOf("securitySeed" to securitySeed()), 40_000)
            if (ok != "true") throw PassportException("汽水登录安全组件未能加载，请稍后重试")
            gate.complete(Unit)
        } catch (e: Exception) {
            ready = null
            gate.completeExceptionally(e)
            throw if (e is PassportException || e is kotlinx.coroutines.CancellationException) e else PassportException("汽水登录安全组件未能加载，请稍后重试")
        }
    }

    /** 发一个 passport 请求。url 必须是 api.qishui.com 的 /passport/web/ 或 pack_verify_ways_data。 */
    suspend fun send(url: String, method: String, headers: Map<String, String>, body: String?): Response {
        val u = android.net.Uri.parse(url)
        if (u.scheme != "https" || u.host != "api.qishui.com" || !supportsPath(u.path.orEmpty())) throw PassportException("汽水登录返回了无法识别的数据")
        prepare()
        val h = headers.filterKeys { it.lowercase() !in setOf("cookie", "user-agent", "referer", "origin", "host", "content-length") }.toMutableMap()
        val jar = cookies("https://api.qishui.com/")
        (jar["passport_csrf_token"] ?: jar["passport_csrf_token_default"])?.let { h["X-Tt-Passport-Csrf-Token"] = it }
        val text = try {
            call(SEND, mapOf("address" to url, "method" to method, "headers" to JSONObject(h as Map<*, *>), "body" to body))
        } catch (e: PassportException) { throw PassportException("汽水登录连接失败，请检查网络后重试") }
        val r = JSONObject(text)
        val sig = r.optInt("signatureLength"); val ms = r.optInt("msTokenLength")
        if (sig != 44 || ms != 120 || r.optInt("browserInfoLength") <= 0 || !r.optBoolean("sessionTokenMatches"))
            throw PassportException("汽水登录安全校验未就绪，已停止请求，请稍后重试")
        if (r.optInt("status") !in 200..299) throw PassportException("汽水登录连接失败，请检查网络后重试")
        val obj = runCatching { JSONObject(r.optString("text")) }.getOrElse { throw PassportException("汽水登录返回了无法识别的数据") }
        val header = withContext(Dispatchers.Main) { CookieManager.getInstance().getCookie("https://api.qishui.com/passport/").orEmpty() }
        return Response(obj, header.split(';').map { it.trim() }.filter { it.contains('=') }.sorted().joinToString("; "))
    }

    private suspend fun cookies(url: String): Map<String, String> = withContext(Dispatchers.Main) {
        CookieManager.getInstance().getCookie(url).orEmpty().split(';').mapNotNull {
            val kv = it.trim().split('=', limit = 2); if (kv.size == 2) kv[0] to kv[1] else null
        }.toMap()
    }

    /** 二次验证：在这个 WebView 里跑官方验证组件，界面显示它，用户做完滑块 / 短信后返回。 */
    suspend fun verify(decision: JSONObject, general: Map<String, String>) {
        val url = verificationURL(decision.opt("url")) ?: throw PassportException("汽水安全验证组件暂时不可用，请稍后重试")
        decision.put("url", url)
        prepare()
        withContext(Dispatchers.Main) {
            val w = web ?: throw PassportException("closed")
            w.evaluateJavascript(UTF8_SCRIPT_PATCH, null)
            val reactReady = CompletableDeferred<String>()
            w.evaluateJavascript("typeof window.React === 'object' && typeof window.ReactDOM === 'object'") { reactReady.complete(it) }
            if (reactReady.await() != "true") {
                for (name in listOf("react.production.min", "react-dom.production.min")) {
                    val src = context.assets.open("qishui/$name.js").bufferedReader().use { it.readText() }
                    val done = CompletableDeferred<Unit>()
                    w.evaluateJavascript("$src\n;true") { done.complete(Unit) }
                    done.await()
                }
            }
            onVerification?.invoke(w)
        }
        bridgeActive = true
        try {
            val result = call(VERIFY, mapOf("decision" to decision, "general" to JSONObject(general as Map<*, *>)), 610_000)
            if (!JSONObject(result).optBoolean("status")) throw PassportException("安全验证未完成，请重试")
        } finally {
            bridgeActive = false
            withContext(Dispatchers.Main) { onVerification?.invoke(null) }
        }
    }

    fun cancelVerification() {
        main.post { web?.evaluateJavascript("window.codaVerificationCancelled=true; window.codaCancelVerification && window.codaCancelVerification()", null) }
    }

    fun close() {
        closed = true
        bridgeActive = false
        pending.values.forEach { it.cancel() }
        pending.clear()
        main.post {
            onVerification?.invoke(null)
            web?.apply { stopLoading(); removeJavascriptInterface("YDNative"); destroy() }
            web = null
        }
    }

    companion object {
        fun supportsPath(path: String) = path.startsWith("/passport/web/") || path.trim('/') == "passport/safe/pack_verify_ways_data"

        private val OFFICIAL = listOf("qishui.com", "zijieapi.com", "yhgfb-cn-static.com", "bytetos.com", "bytegoofy.com", "bytegecko.com")
        fun isOfficial(host: String?): Boolean { val h = host?.lowercase() ?: return false; return OFFICIAL.any { h == it || h.endsWith(".$it") } }

        /** 2046 决策里的 url：字符串，或 {host, path}。只认官方 https 域。 */
        fun verificationURL(value: Any?): String? {
            val address = when (value) {
                is String -> value.trim()
                is JSONObject -> {
                    var host = value.optString("host").trim()
                    if (host.lowercase().startsWith("https://")) host = host.drop(8)
                    if (host.isEmpty() || host.any { it in "/@?#" }) return null
                    var path = value.optString("path").trim()
                    if (!path.startsWith("/")) path = "/$path"
                    "https://$host$path"
                }
                else -> return null
            }
            if (address.isEmpty()) return null
            val abs = runCatching { java.net.URI("https://api.qishui.com/").resolve(address).toString() }.getOrNull() ?: return null
            val u = android.net.Uri.parse(abs)
            return if (u.scheme == "https" && u.userInfo.isNullOrEmpty() && isOfficial(u.host)) abs else null
        }

        /** 每个流程一份客户端安全种子（不是账号凭证）：88 随机字节 base64url → 120 字符。 */
        fun securitySeed(): String {
            val b = ByteArray(88).also { SecureRandom().nextBytes(it) }
            return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP).replace('+', '-').replace('/', '_')
        }

        // 以下三段脚本逐行照 iOS QishuiPassportSession；只把 WKWebView 的 messageHandlers 换成安卓 JS 接口。
        private val BOOTSTRAP = """
    if (location.origin !== 'https://api.qishui.com') throw new Error('origin');
    if (!/^[A-Za-z0-9_-]{118}==${'$'}/.test(securitySeed)) throw new Error('security context');
    localStorage.setItem('xmst', securitySeed);
    localStorage.setItem('xmsty', securitySeed);
    window.codaPassportToken = securitySeed;
    let estimate = {};
    try { estimate = await navigator.storage.estimate(); } catch (_) {}
    let storageSize = 0;
    for (let i = 0; i < localStorage.length; i++) storageSize += (localStorage.getItem(localStorage.key(i)) || '').length;
    let permissions = [];
    try {
        const permission = await navigator.permissions.query({name:'notifications'});
        permissions = [{name:'notifications',state:permission.state}];
    } catch (_) {}
    let graphics = {};
    try {
        const canvas = document.createElement('canvas');
        const gl = canvas.getContext('webgl');
        const extension = gl?.getExtension('WEBGL_debug_renderer_info');
        if (extension) graphics = {vendor:gl.getParameter(extension.UNMASKED_VENDOR_WEBGL),renderer:gl.getParameter(extension.UNMASKED_RENDERER_WEBGL)};
    } catch (_) {}
    const timing = performance.getEntriesByType('navigation')[0] || {};
    const context = {
        hardwareConcurrency:navigator.hardwareConcurrency, webdriver:Boolean(navigator.webdriver),
        chromedriver:typeof window.chromedriver !== 'undefined', shelldriver:typeof window.shelldriver !== 'undefined',
        plugins:navigator.plugins?.length || 0, permissions,
        innerHeight:window.innerHeight, innerWidth:window.innerWidth, outerHeight:window.outerHeight, outerWidth:window.outerWidth,
        stoargeStatus:{
            indexedDB:{idb:typeof indexedDB,open:typeof indexedDB?.open,indexedDB:typeof indexedDB,IDBKeyRange:typeof IDBKeyRange,
                openDatabase:typeof window.openDatabase,isSafari:/Safari/.test(navigator.userAgent) && !/Chrome/.test(navigator.userAgent),hasFetch:typeof fetch === 'function'},
            localStorage:{isSupportLStorage:true,size:storageSize,write:true},
            storageQuotaStatus:{usage:estimate.usage,quota:estimate.quota,isPrivate:Boolean(estimate.quota && estimate.quota < 120000000)}
        },
        webgl:graphics, notificationPermission:window.Notification?.permission || 'none',
        performance:{timeOrigin:performance.timeOrigin,usedJSHeapSize:performance.memory?.usedJSHeapSize || 'unsupport',
            navigationTiming:{decodedBodySize:timing.decodedBodySize,entryType:timing.entryType,initiatorType:timing.initiatorType,
                name:timing.name,renderBlockingStatus:timing.renderBlockingStatus,serverTiming:(timing.serverTiming||[]).map(t=>t.name).join(','),guleStart:'none',guleDuration:'none'}},
        request_host:'resources', request_pathname:'/main.asar/main.html',
        browser:{t:String(Date.now()).split('').reverse().join(''),bit_protocol:'false',bit_helper:false}
    };
    const bytes = new TextEncoder().encode(JSON.stringify(context));
    window.codaPassportSourceInfo = Array.from(bytes,b=>(b^5).toString(16)).join('');
    window.codaPassportSignatureLength = 0;
    window.codaVerifyErrors = [];
    const codaStrip = text => String(text || '').replace(/(https?:\/\/[^\s?#"'<>]+)[?#][^\s"'<>]*/g, '${'$'}1').slice(0, 240);
    const codaNote = (kind, text) => { if (window.codaVerifyErrors.length < 30) window.codaVerifyErrors.push(kind + ': ' + codaStrip(text)); };
    window.addEventListener('error', event => {
        const target = event.target;
        if (target && target !== window && (target.src || target.href)) codaNote('resource', target.src || target.href);
        else codaNote('error', (event.message || '') + ' @ ' + (event.filename || '') + ':' + (event.lineno || 0));
    }, true);
    window.addEventListener('unhandledrejection', event => codaNote('rejection', event.reason?.message || event.reason));
    const bridgeHosts = new Set(['auth.zijieapi.com','bff-pc.qishui.com']);
    const bridgeTarget = address => {
        try {
            const parsed = new URL(String(address), location.href);
            return parsed.protocol === 'https:' && !parsed.username && !parsed.password && bridgeHosts.has(parsed.hostname) ? parsed.href : null;
        } catch (_) { return null; }
    };
    window.__ydBridgeWait = {};
    window.__ydBridgeReply = (id, payload) => {
        const w = window.__ydBridgeWait[id]; if (!w) return; delete window.__ydBridgeWait[id];
        payload ? w.resolve(payload) : w.reject(new Error('network'));
    };
    const bridgeSend = request => new Promise((resolve, reject) => {
        if (!window.YDNative) { reject(new Error('bridge unavailable')); return; }
        const id = 'b' + Date.now() + Math.random().toString(16).slice(2);
        window.__ydBridgeWait[id] = {resolve, reject};
        YDNative.bridge(id, JSON.stringify({...request, userAgent:navigator.userAgent}));
    });
    const nativeOpen = XMLHttpRequest.prototype.open;
    const nativeSetHeader = XMLHttpRequest.prototype.setRequestHeader;
    const nativeSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(method, address) {
        const parsed = new URL(address, location.href);
        if (parsed.origin === location.origin && (parsed.pathname.startsWith('/passport/web/') || parsed.pathname.startsWith('/passport/safe/pack_verify_ways_data'))) {
            window.codaPassportSignatureLength = (parsed.searchParams.get('a_bogus') || '').length;
            window.codaPassportTokenLength = (parsed.searchParams.get('msToken') || '').length;
            window.codaPassportTokenMatches = parsed.searchParams.get('msToken') === window.codaPassportToken;
        }
        this.codaBridgeTarget = bridgeTarget(address);
        this.codaBridgeMethod = String(method || 'GET').toUpperCase();
        this.codaBridgeHeaders = {};
        return nativeOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
        if (this.codaBridgeTarget) this.codaBridgeHeaders[String(name)] = String(value);
        return nativeSetHeader.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function(body) {
        if (!this.codaBridgeTarget) return nativeSend.apply(this, arguments);
        const xhr = this;
        const define = (name, value) => { try { Object.defineProperty(xhr, name, {configurable:true, value}); } catch (_) {} };
        const emit = name => { try { xhr.dispatchEvent(new Event(name)); } catch (_) {} };
        bridgeSend({method:xhr.codaBridgeMethod, url:xhr.codaBridgeTarget, headers:xhr.codaBridgeHeaders, body:body == null ? null : String(body)}).then(response => {
            const text = String(response.body || '');
            let parsed = text;
            if (xhr.responseType === 'json') { try { parsed = JSON.parse(text); } catch (_) { parsed = null; } }
            const headers = String(response.headers || '');
            define('status', Number(response.status) || 0);
            define('statusText', '');
            define('responseText', text);
            define('response', parsed);
            define('responseURL', String(response.url || xhr.codaBridgeTarget));
            define('readyState', 4);
            xhr.getAllResponseHeaders = () => headers;
            xhr.getResponseHeader = name => {
                const wanted = String(name || '').toLowerCase();
                const line = headers.split(/\r?\n/).find(item => item.toLowerCase().startsWith(wanted + ':'));
                return line ? line.slice(line.indexOf(':') + 1).trim() : null;
            };
            emit('readystatechange'); emit('load'); emit('loadend');
        }).catch(() => {
            define('status', 0);
            define('readyState', 4);
            emit('readystatechange'); emit('error'); emit('loadend');
        });
    };
    const nativeFetch = window.fetch;
    window.fetch = function(input, init) {
        const address = typeof input === 'string' || input instanceof URL ? String(input) : input?.url;
        const target = bridgeTarget(address);
        if (!target) return nativeFetch.apply(this, arguments);
        const request = new Request(input, init);
        const method = request.method.toUpperCase();
        return (method === 'GET' || method === 'HEAD' ? Promise.resolve(null) : request.text()).then(body =>
            bridgeSend({method, url:target, headers:Object.fromEntries(request.headers.entries()), body})
        ).then(response => {
            const status = Number(response.status) || 0;
            if (status < 200 || status > 599) throw new TypeError('Failed to fetch');
            const headers = new Headers();
            for (const line of String(response.headers || '').split(/\r?\n/)) {
                const index = line.indexOf(':');
                if (index > 0) { try { headers.append(line.slice(0, index).trim(), line.slice(index + 1).trim()); } catch (_) {} }
            }
            const empty = [101, 204, 205, 304].includes(status) || method === 'HEAD';
            return new Response(empty ? null : String(response.body || ''), {status, headers});
        }, () => { throw new TypeError('Failed to fetch'); });
    };
    await new Promise((resolve, reject) => {
        const script = document.createElement('script');
        script.charset = 'utf-8';
        const timeout = setTimeout(() => reject(new Error('sdk timeout')), 15000);
        script.src = 'https://lf-headquarters-speed.yhgfb-cn-static.com/obj/rc-client-security/web/stable/1.0.0.41/bdms.js';
        script.onload = () => { clearTimeout(timeout); resolve(); };
        script.onerror = () => { clearTimeout(timeout); reject(new Error('sdk unavailable')); };
        document.head.appendChild(script);
    });
    if (typeof window.bdms?.init !== 'function') throw new Error('sdk unavailable');
    await window.bdms.init({aid: 386088, paths: ['/passport']});
    return true;
"""

        private val SEND = """
    const destination = new URL(address);
    if (destination.origin !== location.origin || !(destination.pathname.startsWith('/passport/web/') || destination.pathname.startsWith('/passport/safe/pack_verify_ways_data'))) throw new Error('destination');
    if (!window.codaPassportToken || !window.codaPassportSourceInfo) throw new Error('security context');
    destination.searchParams.set('msToken',window.codaPassportToken);
    destination.searchParams.set('account_sdk_source_info',window.codaPassportSourceInfo);
    window.codaPassportSignatureLength = 0;
    window.codaPassportTokenLength = 0;
    window.codaPassportTokenMatches = false;
    return await new Promise((resolve, reject) => {
        const xhr = new XMLHttpRequest();
        window.codaActivePassportRequest = xhr;
        xhr.open(method, destination.href, true);
        xhr.withCredentials = true;
        xhr.timeout = 20000;
        for (const [name, value] of Object.entries(headers)) xhr.setRequestHeader(name, String(value));
        xhr.onload = () => resolve({status:xhr.status,text:xhr.responseText,signatureLength:window.codaPassportSignatureLength,
            msTokenLength:window.codaPassportTokenLength,browserInfoLength:window.codaPassportSourceInfo.length,sessionTokenMatches:window.codaPassportTokenMatches});
        xhr.onerror = () => reject(new Error('network'));
        xhr.onabort = () => reject(new Error('cancelled'));
        xhr.ontimeout = () => reject(new Error('timeout'));
        xhr.send(body === null ? null : body);
    });
"""

        private val VERIFY = """
    window.codaVerificationCancelled=false;
    window.codaVerifyStage='origin';
    const setMeta = (selector, create) => { document.head.querySelectorAll(selector).forEach(n=>n.remove()); document.head.prepend(create()); };
    setMeta('meta[name="viewport"]', () => Object.assign(document.createElement('meta'), {name:'viewport', content:'width=device-width,initial-scale=1,viewport-fit=cover'}));
    setMeta('meta[charset]', () => { const m = document.createElement('meta'); m.setAttribute('charset','utf-8'); return m; });
    if (!document.getElementById('coda-verify-style')) {
        const style = document.createElement('style');
        style.id = 'coda-verify-style';
        style.textContent = 'html,body{margin:0;padding:0;width:100%;height:100%;}';
        document.head.appendChild(style);
    }
    const resource = new URL(decision.url);
    const allowed = ['qishui.com','zijieapi.com','yhgfb-cn-static.com','bytetos.com','bytegoofy.com','bytegecko.com'];
    if (resource.protocol !== 'https:' || !allowed.some(h=>resource.hostname===h || resource.hostname.endsWith('.'+h))) throw new Error('verification origin');
    const load = address => new Promise((resolve,reject)=>{
        const script = document.createElement('script');
        script.charset='utf-8';
        script.crossOrigin='anonymous';
        script.src=address;
        const timeout=setTimeout(()=>reject(new Error('component timeout')),15000);
        script.onload=()=>{clearTimeout(timeout);resolve();};
        script.onerror=()=>{clearTimeout(timeout);reject(new Error('component unavailable'));};
        document.head.appendChild(script);
    });
    window.codaVerifyStage='react';
    if (!window.React || !window.ReactDOM) throw new Error('react unavailable');
    window.ucSecondVerifyReact=window.React;
    window.ucSecondVerifyReactDom=window.ReactDOM;
    let event={};
    if (typeof decision.event_params==='string') {try{event=JSON.parse(decision.event_params);}catch(_){}}
    else if (decision.event_params && typeof decision.event_params==='object') event=decision.event_params;
    resource.searchParams.set('aid','386088');
    resource.searchParams.set('verify_reason',String(event.verify_reason||''));
    resource.searchParams.set('verify_scene',String(event.verify_scene||''));
    window.${'$'}${'$'}account_verify_portrait_id=String(decision.verify_portrait_id||'');
    window.codaVerifyStage='component-load';
    if (typeof window.ucWebSecondVerify!=='function') await load(resource.href);
    window.codaVerifyStage='component-export';
    if (typeof window.ucWebSecondVerify!=='function') throw new Error('verification unavailable');
    window.codaVerifyStage='component-run';
    if (window.codaVerificationCancelled) return {status:false};
    document.body.replaceChildren();
    return await new Promise(resolve=>{
        let finished=false;
        const timer=setTimeout(()=>finish({status:false}),600000);
        const finish=result=>{
            if(finished)return;
            finished=true;clearTimeout(timer);window.codaCancelVerification=null;
            resolve({status:result?.status===true});
        };
        window.codaCancelVerification=()=>finish({status:false});
        window.ucWebSecondVerify({
            ...decision,aid:386088,isNewVerifyUI:true,event_params:event,generalParams:general,
            verifyFinishCallback:finish,
            newSecondVerifyWebOptions:{host:'https://api.qishui.com',verifyAppName:'汽水音乐移动端'},
            newSecondVerificationCall:{reportAppLog:()=>{}},
            fun:decision.verify_from==='verify_center'?'verify_center':'verify',uc_account_verify_version:'1.0.29',
            monitorTime:{startTime:Date.now(),fetchEndTime:Date.now(),scriptLoadStartTime:0,scriptLoadEndTime:Date.now(),renderStartTime:Date.now()}
        });
    });
"""

        /** iOS YDQishui.utf8ScriptPatch：验证组件懒加载的分块脚本补 charset=utf-8，防中文乱码。 */
        private val UTF8_SCRIPT_PATCH = """
(() => {
  if (window.__ydUTF8Scripts) return true;
  window.__ydUTF8Scripts = true;
  const fix = el => { try { if (el && el.tagName === 'SCRIPT' && !el.charset) el.charset = 'utf-8'; } catch (_) {} return el; };
  const make = Document.prototype.createElement;
  Document.prototype.createElement = function (name, opts) { return fix(make.call(this, name, opts)); };
  const makeNS = Document.prototype.createElementNS;
  Document.prototype.createElementNS = function (ns, name, opts) { return fix(makeNS.call(this, ns, name, opts)); };
  for (const k of ['appendChild', 'insertBefore']) {
    const raw = Node.prototype[k];
    Node.prototype[k] = function (node, ...rest) { fix(node); return raw.call(this, node, ...rest); };
  }
  return true;
})();
"""
    }
}
