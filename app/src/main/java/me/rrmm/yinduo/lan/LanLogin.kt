package me.rrmm.yinduo.lan

import android.content.Context
import android.graphics.Bitmap
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.qishui.QishuiLogin
import me.rrmm.yinduo.qq.QQChannel
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/**
 * 局域网「浏览器登录」服务（照 iOS YDLanLogin）：电脑浏览器打开 http://<手机IP>:8899/ 出各家二维码（页面见 LanWebPage）。
 * 一个最小 HTTP/1.1 服务 + NSD 注册 `_yinduo-login._tcp`。出码 / 轮询全部转调现成登录：
 * 网易云（隔离客户端出码，成功后写进本机客户端）、汽水 QishuiLogin（扫码）、QQ QQLogin（QQ / 微信 / QQ 音乐三渠道）。
 * 这里不另写登录逻辑，也绝不把凭证写进应答：接口只回二维码和状态（+ 昵称）。
 */
class LanLogin(private val ctx: Context, private val repo: MusicRepository, private val nickname: (Platform) -> String?,
               private val onLoggedIn: (Platform) -> Unit) {
    data class Client(val ip: String, var lastSeen: Long, var requests: Int)

    var isRunning by mutableStateOf(false); private set
    var port by mutableStateOf<Int?>(null); private set
    var addresses by mutableStateOf<List<String>>(emptyList()); private set
    val clients = mutableStateListOf<Client>()
    var serviceName by mutableStateOf<String?>(null); private set
    /** 各平台最近一次出码后的状态：waiting / scanned（登录成功后清掉，改看账号表）。 */
    val scanStates = mutableStateMapOf<String, String>()
    var stopsAt by mutableStateOf<Long?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    /** 汽水扫码遇到官方安全验证时铺出来的验证页 */
    var verifyView by mutableStateOf<android.webkit.WebView?>(null); private set

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var server: ServerSocket? = null
    private var acceptJob: Job? = null
    private var autoStop: Job? = null
    private var wantsRunning = false
    private var nsd: NsdManager.RegistrationListener? = null

    private sealed interface Session {
        val token: String; val payload: String?; val image: ByteArray?; val expiresAt: Long
        class Netease(val api: NeteaseApi, val key: String, override val expiresAt: Long) : Session {
            override val token = key; override val payload: String? get() = api.qrUrl(key); override val image: ByteArray? = null
        }
        class Qishui(override val token: String, override val payload: String, override val expiresAt: Long) : Session { override val image: ByteArray? = null }
        class Kugou(val qr: me.rrmm.yinduo.kugou.KugouApi.Qr) : Session {
            override val token = qr.key; override val payload = qr.url; override val image: ByteArray? = null; override val expiresAt = qr.expiresAt
        }
        class Bodian(val qr: me.rrmm.yinduo.bodian.BodianApi.Qr) : Session {
            override val token = qr.key; override val payload = qr.url; override val image: ByteArray? = null; override val expiresAt = qr.expiresAt
        }
        class QQ(override val expiresAt: Long) : Session {
            override val token = UUID.randomUUID().toString(); override val payload: String? = null
            @Volatile override var image: ByteArray? = null
            @Volatile var state = "waiting"; @Volatile var name: String? = null; @Volatile var message: String? = null
            var job: Job? = null
        }
    }
    private val sessions = HashMap<String, Session>()
    private val finished = HashMap<String, Pair<String, String>>()
    private val polling = HashSet<String>()
    private var qishui: QishuiLogin? = null

    // ---------------- 开 / 关 ----------------

    /** 页面出现时调用：开服务，10 分钟后自动关。 */
    fun start() {
        wantsRunning = true; notice = null
        stopsAt = System.currentTimeMillis() + LanProtocol.LIFETIME_MS
        autoStop?.cancel()
        autoStop = main.launch { delay(LanProtocol.LIFETIME_MS); if (wantsRunning) stop("已开放 10 分钟，服务自动关闭了") }
        openListener()
    }

    /** 页面关闭 / 10 分钟到：停服务，作废所有未完成的出码。 */
    fun stop(notice: String? = null) {
        wantsRunning = false
        autoStop?.cancel(); autoStop = null; stopsAt = null
        closeListener()
        sessions.values.forEach { cancel(it) }; sessions.clear(); finished.clear(); polling.clear(); scanStates.clear()
        qishui?.cancel(); qishui?.onVerification = null; qishui = null; verifyView = null
        clients.clear()
        this.notice = notice
    }

    /** App 进后台：只关监听，保留期限和出码会话。 */
    fun pause() { if (wantsRunning) closeListener() }

    /** 回到前台：期限内重新开监听。 */
    fun resume() {
        if (!wantsRunning || server != null) return
        if ((stopsAt ?: 0) <= System.currentTimeMillis()) { stop("已开放 10 分钟，服务自动关闭了"); return }
        openListener()
    }

    private fun closeListener() {
        acceptJob?.cancel(); acceptJob = null
        runCatching { server?.close() }; server = null
        nsd?.let { l -> runCatching { (ctx.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(l) } }; nsd = null
        isRunning = false; port = null; serviceName = null
    }

    private fun openListener() {
        closeListener()
        addresses = localAddresses()
        val s = try {
            ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(LanProtocol.DEFAULT_PORT)) }
        } catch (e: Exception) {
            // 8899 被占：交给系统随机分配，以页面显示 / NSD 公布的端口为准
            try { ServerSocket(0) } catch (e2: Exception) { notice = "服务没开起来：${e2.message}"; return }
        }
        server = s; port = s.localPort; isRunning = true
        android.util.Log.i("YinDuo", "浏览器登录 服务开启 端口=${s.localPort} 地址=${addresses}")
        register(s.localPort)
        acceptJob = main.launch(Dispatchers.IO) {
            while (isActive) {
                val c = try { s.accept() } catch (e: Exception) { break }
                main.launch { handle(c) }
            }
        }
    }

    private fun register(port: Int) {
        val mgr = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = LanProtocol.instanceName(deviceName); serviceType = LanProtocol.SERVICE_TYPE; setPort(port)
            setAttribute("v", LanProtocol.VERSION); setAttribute("build", build)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { main.launch { serviceName = i.serviceName } }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { main.launch { notice = "当前网络不允许局域网广播，电脑请直接在浏览器输入上方地址" } }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); nsd = l }
    }

    // ---------------- 连接：读一个请求 → 回一个应答 → 关 ----------------

    private suspend fun handle(sock: Socket) {
        val ip = (sock.inetAddress?.hostAddress ?: "?").removePrefix("::ffff:")
        try {
            val req = withContext(Dispatchers.IO) {
                sock.soTimeout = 10_000   // 10 秒还没收完一个请求就断开
                val inp = sock.getInputStream(); val buf = ByteArrayOutputStream(); val chunk = ByteArray(8192)
                withTimeoutOrNull(10_000) {
                    while (true) {
                        val n = inp.read(chunk); if (n < 0) return@withTimeoutOrNull null
                        buf.write(chunk, 0, n)
                        when (val p = LanRequest.parse(buf.toByteArray())) {
                            is LanRequest.Parse.Done -> return@withTimeoutOrNull p.request
                            LanRequest.Parse.Bad -> return@withTimeoutOrNull false
                            LanRequest.Parse.NeedMore -> if (buf.size() > LanRequest.MAX_HEADER + LanRequest.MAX_BODY) return@withTimeoutOrNull false
                        }
                    }
                    @Suppress("UNREACHABLE_CODE") null
                }
            }
            val out: ByteArray = when (req) {
                is LanRequest -> { touch(ip); respond(req) }
                false -> LanResponse.json(400, LanResponse.failure("请求格式不对"))
                else -> null
            } ?: return
            withContext(Dispatchers.IO) { sock.getOutputStream().apply { write(out); flush() } }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
        } finally { withContext(Dispatchers.IO) { runCatching { sock.close() } } }
    }

    private fun touch(ip: String) {
        val i = clients.indexOfFirst { it.ip == ip }
        if (i >= 0) clients[i] = clients[i].copy(lastSeen = System.currentTimeMillis(), requests = clients[i].requests + 1)
        else clients += Client(ip, System.currentTimeMillis(), 1)
    }

    // ---------------- 路由 ----------------

    suspend fun respond(r: LanRequest): ByteArray {
        if (r.method == "OPTIONS") return LanResponse.preflight
        return when (r.method to r.path) {
            "GET" to "/", "GET" to "/index.html", "GET" to "/login" -> LanResponse.raw(200, LanWebPage.HTML.toByteArray(), "text/html; charset=utf-8")
            "GET" to "/favicon.ico" -> LanResponse.raw(204, ByteArray(0), null)
            "GET" to "/api/qr.png" -> qrPNG(r.query["text"].orEmpty())?.let { LanResponse.raw(200, it, "image/png") }
                ?: LanResponse.json(400, LanResponse.failure("text 不能为空"))
            "GET" to "/api/info" -> LanResponse.json(200, info())
            "POST" to "/api/qr" -> createQR(r.json)
            "GET" to "/api/qr/poll" -> LanResponse.json(200, poll(r.query["platform"].orEmpty(), r.query["token"].orEmpty()))
            else -> if (r.path in listOf("/api/info", "/api/qr", "/api/qr/poll")) LanResponse.json(405, LanResponse.failure("请求方法不对"))
                else LanResponse.json(404, LanResponse.failure("没有这个接口"))
        }
    }

    fun info() = LanResponse.info(build, deviceName, LanProtocol.platforms.map { (id, name) ->
        val p = Platform.entries.first { it.tag == id }
        LanResponse.PlatformInfo(id, name, repo.isLoggedIn(p), if (repo.isLoggedIn(p)) nickname(p) else null)
    })

    // ---------------- 出码 ----------------

    private suspend fun createQR(body: org.json.JSONObject): ByteArray {
        val platform = body.optString("platform")
        if (LanProtocol.platforms.none { it.first == platform })
            return LanResponse.json(400, LanResponse.failure("platform 只能是 qishui / netease / qq / kugou / bodian"))
        val channel = body.optString("channel").ifEmpty { "qq" }
        if (platform == "qq" && channel !in LanProtocol.qqChannels) return LanResponse.json(400, LanResponse.failure("channel 只能是 qq / wechat / qqmusic"))
        sessions.remove(platform)?.let { cancel(it) }
        finished.remove(platform); polling.remove(platform)
        return try {
            val s: Session = when (platform) {
                "netease" -> {
                    val api = NeteaseApi(NeteaseClient(MemoryStore()))
                    Session.Netease(api, api.qrKey(), System.currentTimeMillis() + 300_000)
                }
                "qishui" -> {
                    val login = qishui ?: QishuiLogin(ctx.applicationContext, repo.qishui, ctx.getSharedPreferences("yinduo", Context.MODE_PRIVATE))
                        .also { l -> l.onVerification = { verifyView = it }; qishui = l }
                    val qr = login.qrCode()
                    Session.Qishui(qr.token, qr.scanURL, qr.expiresAt)
                }
                "kugou" -> Session.Kugou(repo.kugou.qrCode())
                "bodian" -> Session.Bodian(repo.bodian.qrCode())
                else -> beginQQ(when (channel) { "wechat" -> QQChannel.WECHAT; "qqmusic" -> QQChannel.QQMUSIC; else -> QQChannel.QQ })
            }
            if (!wantsRunning) { cancel(s); return LanResponse.json(503, LanResponse.failure("服务已关闭")) }
            sessions[platform] = s; scanStates[platform] = "waiting"
            android.util.Log.i("YinDuo", "浏览器登录 出码 $platform${if (platform == "qq") "/$channel" else ""}")
            LanResponse.json(200, LanResponse.qr(s.token, if (s.image == null) s.payload else null,
                s.image?.let { Base64.encodeToString(it, Base64.NO_WRAP) }, s.expiresAt / 1000))
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            LanResponse.json(500, LanResponse.failure(e.message ?: "出码失败"))
        }
    }

    /** QQ 渠道是 QQLogin 自己在跑的长任务（出码 → 等扫码 → 存凭证）：后台跑它，第一张码交给 /api/qr，状态交给 /api/qr/poll。 */
    private suspend fun beginQQ(ch: QQChannel): Session.QQ {
        val s = Session.QQ(System.currentTimeMillis() + if (ch == QQChannel.QQ) 120_000 else 180_000)
        s.job = main.launch {
            try {
                val name = repo.qq.login.scan(ch, fresh = true, onImage = { b -> if (s.image == null) s.image = b }, onStatus = { t ->
                    s.state = if (t.contains("已扫码")) "scanned" else "waiting"
                    if (sessions["qq"] === s) scanStates["qq"] = s.state
                })
                s.state = "loggedIn"; s.name = name
                onLoggedIn(Platform.QQ)
            } catch (e: CancellationException) { s.state = "expired"; s.message = "已取消"
            } catch (e: Exception) { val t = e.message ?: "QQ 登录失败"; s.state = if (t.contains("过期")) "expired" else "error"; s.message = t }
            if (sessions["qq"] === s && s.state != "waiting" && s.state != "scanned") scanStates.remove("qq")
        }
        // 等第一张码（最多 25 秒）；任务先失败就把错误抛给 /api/qr
        val deadline = System.currentTimeMillis() + 25_000
        while (s.image == null) {
            if (s.state == "error" || s.state == "expired") throw IllegalStateException(s.message ?: "QQ 出码失败")
            if (System.currentTimeMillis() > deadline) { cancel(s); throw IllegalStateException("QQ 出码超时，请重试") }
            delay(100)
        }
        return s
    }

    // ---------------- 轮询（电脑端驱动：每问一次，就转调一次对应平台的 poll） ----------------

    private suspend fun poll(platform: String, token: String): org.json.JSONObject {
        finished[platform]?.let { (t, n) -> if (t == token) return LanResponse.poll("loggedIn", n) }
        val s = sessions[platform] ?: return LanResponse.poll("expired", message = "没有这张二维码，请重新出码")
        if (s.token != token) return LanResponse.poll("expired", message = "二维码已更换，请用新的")
        if (s is Session.QQ) return finish(platform, token, s.state, s.name, s.message)
        // 同一平台上一次还没回来就先回上次的状态，不叠请求
        if (!polling.add(platform)) return LanResponse.poll(scanStates[platform] ?: "waiting")
        var state: String; var name: String? = null; var msg: String? = null
        try {
            when (s) {
                is Session.Netease -> {
                    val check = s.api.qrCheckFull(s.key)
                    when (check.optInt("code")) {
                        802 -> state = "scanned"
                        800 -> { state = "expired"; msg = "二维码过期了，请重新出码" }
                        803 -> {
                            val cookies = s.api.authenticationCookies()
                            if (cookies["MUSIC_U"].isNullOrEmpty()) { state = "error"; msg = "扫码成功但没拿到登录凭证，请重新出码" }
                            else {
                                repo.netease.client.setCookies(cookies)
                                state = "loggedIn"; name = check.optString("nickname").ifEmpty { "网易云用户" }
                                onLoggedIn(Platform.NETEASE)
                            }
                        }
                        else -> state = "waiting"
                    }
                }
                is Session.Qishui -> {
                    when (val st = qishui?.poll(s.token) ?: QishuiLogin.State.Expired) {
                        QishuiLogin.State.Waiting -> state = "waiting"
                        QishuiLogin.State.Scanned -> state = "scanned"
                        QishuiLogin.State.Processing -> state = scanStates[platform] ?: "waiting"
                        QishuiLogin.State.Expired -> { state = "expired"; msg = "二维码过期了，请重新出码" }
                        is QishuiLogin.State.LoggedIn -> { state = "loggedIn"; name = st.nickname; onLoggedIn(Platform.QISHUI) }
                    }
                }
                is Session.Kugou -> when (val st = repo.kugou.poll(s.qr)) {
                    me.rrmm.yinduo.kugou.KugouApi.QrState.Waiting -> state = "waiting"
                    me.rrmm.yinduo.kugou.KugouApi.QrState.Scanned -> state = "scanned"
                    me.rrmm.yinduo.kugou.KugouApi.QrState.Expired -> { state = "expired"; msg = "二维码过期了，请重新出码" }
                    is me.rrmm.yinduo.kugou.KugouApi.QrState.LoggedIn -> { state = "loggedIn"; name = st.name; onLoggedIn(Platform.KUGOU) }
                }
                is Session.Bodian -> when (val st = repo.bodian.poll(s.qr)) {
                    me.rrmm.yinduo.bodian.BodianApi.QrState.Waiting -> state = "waiting"
                    me.rrmm.yinduo.bodian.BodianApi.QrState.Scanned -> state = "scanned"
                    me.rrmm.yinduo.bodian.BodianApi.QrState.Expired -> { state = "expired"; msg = "二维码过期了，请重新出码" }
                    is me.rrmm.yinduo.bodian.BodianApi.QrState.LoggedIn -> { state = "loggedIn"; name = st.name; onLoggedIn(Platform.BODIAN) }
                }
                is Session.QQ -> state = "error"
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { state = "error"; msg = e.message ?: "网络错误" }
        finally { polling.remove(platform) }
        if (sessions[platform]?.token != token) return LanResponse.poll("expired", message = "二维码已更换，请用新的")
        return finish(platform, token, state, name, msg)
    }

    private fun finish(platform: String, token: String, state: String, name: String?, msg: String?): org.json.JSONObject {
        when (state) {
            "loggedIn" -> { finished[platform] = token to name.orEmpty(); sessions.remove(platform); scanStates.remove(platform)
                android.util.Log.i("YinDuo", "浏览器登录 $platform 登录成功") }
            "expired", "error" -> { sessions.remove(platform)?.let { cancel(it) }; scanStates.remove(platform) }
            else -> scanStates[platform] = state
        }
        return LanResponse.poll(state, name, msg)
    }

    private fun cancel(s: Session) {
        when (s) {
            is Session.Qishui -> qishui?.cancel()
            is Session.QQ -> { s.job?.cancel(); repo.qq.login.cancel() }
            is Session.Netease -> {}
            is Session.Kugou, is Session.Bodian -> {}
        }
    }

    fun cancelVerification() { qishui?.cancelVerification() }

    // ---------------- 小工具 ----------------

    /** 浏览器页用：把扫码内容（链接）画成二维码 PNG（白底黑码，每模块 8px）。 */
    private fun qrPNG(text: String): ByteArray? {
        if (text.isEmpty()) return null
        return runCatching {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M))
            val n = m.width; val sz = n * 8
            val px = IntArray(sz * sz) { val x = (it % sz) / 8; val y = (it / sz) / 8; if (m.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
            val bmp = Bitmap.createBitmap(px, sz, sz, Bitmap.Config.ARGB_8888)
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }.getOrNull()
    }

    private val build: String get() = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toString() else @Suppress("DEPRECATION") pi.versionCode.toString()
    }.getOrDefault("0")

    private val deviceName: String get() =
        runCatching { android.provider.Settings.Global.getString(ctx.contentResolver, "device_name") }.getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL

    companion object {
        /** 本机局域网 IPv4（Wi-Fi wlan 优先，其次热点 / 有线）。 */
        fun localAddresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .filter { n -> listOf("wlan", "eth", "ap", "swlan", "rndis").any { n.name.startsWith(it) } }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { n -> n.inetAddresses.toList().filterIsInstance<Inet4Address>().map { it.hostAddress.orEmpty() } }
                .filter { it.isNotEmpty() && !it.startsWith("169.254.") }.distinct()
        }.getOrDefault(emptyList())
    }
}
