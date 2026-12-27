package me.rrmm.yinduo.ui2

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.qq.QQChannel
import me.rrmm.yinduo.net.AppForeground
import me.rrmm.yinduo.net.MemoryStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.ui.AppViewModel

/*
 * 「我的 › 音乐平台」行下面就地展开的登录面板，照 iOS PanelTabs.swift：
 * PlatformQRPane（网易云扫码）、QQLoginPane（QQ / 微信 / QQ 音乐 / 手机号）、PhoneCodeLoginForm。
 */

private val GreenC = Color(0xFF30D158)

/** 网易云：用已登录的网易云 App 扫码（iOS PlatformQRPane）。隔离客户端出码，2.5 秒轮询一次，切走暂停、回来立刻查。 */
@Composable
fun NeteaseQRPane(vm: AppViewModel, onDone: () -> Unit) {
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在获取二维码…") }
    var refresh by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        image = null; saved = false; status = "正在获取二维码…"
        try {
            val api = NeteaseApi(NeteaseClient(MemoryStore()))
            val key = api.qrKey()
            image = withContext(Dispatchers.Default) { qrBitmap(api.qrUrl(key)) }
            status = "等待扫码"
            while (true) {
                AppForeground.pause(2500)
                val check = try { AppForeground.request { api.qrCheckFull(key) } } catch (e: AppForeground.Away) { continue }
                when (check.optInt("code")) {
                    802 -> status = "已扫码，请在手机上点确认"
                    800 -> { status = "二维码过期了，点「刷新二维码」"; return@LaunchedEffect }
                    803 -> {
                        status = "正在完成登录…"
                        val cookies = api.authenticationCookies()
                        if (cookies["MUSIC_U"].isNullOrEmpty()) throw IllegalStateException("扫码成功但没拿到登录凭证，请刷新重扫")
                        vm.repo.netease.client.setCookies(cookies)
                        val name = check.optString("nickname").ifEmpty { "网易云用户" }
                        status = "登录成功：$name"; onDone(); return@LaunchedEffect
                    }
                    else -> status = "等待扫码"
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { status = "失败：${e.message ?: "网络错误"}" }
    }
    QRBlock("用已登录的网易云 App 扫码并确认", image, status, false, saved, { refresh++ }) { saved = it }
}

/** 波点音乐：用波点音乐 App 扫码。 */
@Composable
fun BodianQRPane(vm: AppViewModel, onDone: () -> Unit) = ScanPane("用已登录的波点音乐 App 扫码并确认", onDone) {
    val api = vm.repo.bodian; val qr = api.qrCode()
    qr.url to { when (val st = api.poll(qr)) {
        me.rrmm.yinduo.bodian.BodianApi.QrState.Waiting -> Scan.Waiting
        me.rrmm.yinduo.bodian.BodianApi.QrState.Scanned -> Scan.Scanned
        me.rrmm.yinduo.bodian.BodianApi.QrState.Expired -> Scan.Expired
        is me.rrmm.yinduo.bodian.BodianApi.QrState.LoggedIn -> Scan.Done(st.name)
    } }
}

/** 酷狗音乐：用酷狗音乐 App 扫码。 */
@Composable
fun KugouQRPane(vm: AppViewModel, onDone: () -> Unit) = ScanPane("用已登录的酷狗音乐 App 扫码并确认", onDone) {
    val api = vm.repo.kugou; val qr = api.qrCode()
    qr.url to { when (val st = api.poll(qr)) {
        me.rrmm.yinduo.kugou.KugouApi.QrState.Waiting -> Scan.Waiting
        me.rrmm.yinduo.kugou.KugouApi.QrState.Scanned -> Scan.Scanned
        me.rrmm.yinduo.kugou.KugouApi.QrState.Expired -> Scan.Expired
        is me.rrmm.yinduo.kugou.KugouApi.QrState.LoggedIn -> Scan.Done(st.name)
    } }
}

private sealed interface Scan { data object Waiting : Scan; data object Scanned : Scan; data object Expired : Scan; data class Done(val name: String) : Scan }

/** 出码 → 轮询 → 登录成功。begin 返回（二维码内容，问一次状态）。 */
@Composable
private fun ScanPane(hint: String, onDone: () -> Unit, begin: suspend () -> Pair<String, suspend () -> Scan>) {
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在获取二维码…") }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        image = null; saved = false; failed = false; status = "正在获取二维码…"
        try {
            val (url, poll) = begin()
            image = withContext(Dispatchers.Default) { qrBitmap(url) }
            status = "等待扫码"
            while (true) {
                AppForeground.pause(2500)
                when (val st = try { AppForeground.request { poll() } } catch (e: AppForeground.Away) { continue }) {
                    Scan.Waiting -> status = "等待扫码"
                    Scan.Scanned -> status = "已扫码，请在手机上点确认"
                    Scan.Expired -> { status = "二维码过期了，点「刷新二维码」"; return@LaunchedEffect }
                    is Scan.Done -> { status = "登录成功：${st.name}"; onDone(); return@LaunchedEffect }
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = true; status = e.message ?: "登录失败" }
    }
    QRBlock(hint, image, status, failed, saved, { refresh++ }) { saved = it }
}

/**
 * 汽水音乐：用汽水音乐 App 扫码（iOS PlatformQRPane + YDQishui）。
 * 出码 / 查码都在藏起来的 WebView 里由汽水官方安全 SDK 签名；新号可能要二次验证（滑块 / 短信），
 * 这时把官方验证页铺满屏给用户操作，做完自动继续。
 */
@Composable
fun QishuiQRPane(vm: AppViewModel, onDone: () -> Unit) {
    val ctx = LocalContext.current
    // iOS QRLoginPane：「扫码 / 手机号」两种；手机号的收码、填码都是原生界面
    var phone by remember { mutableStateOf(false) }
    var verifyView by remember { mutableStateOf<android.webkit.WebView?>(null) }
    val login = remember {
        me.rrmm.yinduo.qishui.QishuiLogin(ctx.applicationContext, vm.repo.qishui,
            ctx.getSharedPreferences("yinduo", Context.MODE_PRIVATE))
    }
    androidx.compose.runtime.DisposableEffect(login) {
        login.onVerification = { verifyView = it }
        onDispose { login.onVerification = null; login.cancel() }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Segmented(listOf("扫码", "手机号"), if (phone) 1 else 0, Modifier.padding(horizontal = 16.dp)) {
            if ((it == 1) != phone) { login.cancel(); phone = it == 1 }
        }
        if (phone) PhoneCodeLoginForm("用汽水音乐账号绑定的手机号登录",
            send = { login.sendSmsCode(it) }, login = { p, c -> login.smsLogin(p, c).also { onDone() } },
            modifier = Modifier.padding(horizontal = 16.dp))
        else QishuiScan(login, onDone)
    }
    verifyView?.let { web ->
        androidx.compose.ui.window.Dialog({ login.cancelVerification() },
            androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(Color(0xFF1C1C1E))) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("汽水安全验证", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f))
                    if (!phone) Text("改用手机号", fontSize = pt(15f), color = CyanC, modifier = Modifier.padding(end = 20.dp).tap { login.cancel(); phone = true })
                    Text("取消", fontSize = pt(15f), color = CyanC, modifier = Modifier.tap { login.cancelVerification() })
                }
                androidx.compose.ui.viewinterop.AndroidView({ (web.parent as? android.view.ViewGroup)?.removeView(web); web },
                    Modifier.fillMaxSize().background(Color.White))
            }
        }
    }
}

@Composable
private fun QishuiScan(login: me.rrmm.yinduo.qishui.QishuiLogin, onDone: () -> Unit) {
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在获取二维码…") }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        image = null; saved = false; failed = false; status = "正在获取二维码…"
        try {
            val qr = login.qrCode()
            image = withContext(Dispatchers.Default) { qrBitmap(qr.scanURL) }
            status = "等待扫码"
            while (true) {
                AppForeground.pause(2500)
                val st = try { AppForeground.request { login.poll(qr.token) } } catch (e: AppForeground.Away) { continue }
                when (st) {
                    me.rrmm.yinduo.qishui.QishuiLogin.State.Waiting -> status = "等待扫码"
                    me.rrmm.yinduo.qishui.QishuiLogin.State.Scanned -> status = "已扫码，请在手机上点确认"
                    me.rrmm.yinduo.qishui.QishuiLogin.State.Processing -> status = "正在完成登录…"
                    me.rrmm.yinduo.qishui.QishuiLogin.State.Expired -> { status = "二维码过期了，点「刷新二维码」"; return@LaunchedEffect }
                    is me.rrmm.yinduo.qishui.QishuiLogin.State.LoggedIn -> { status = "登录成功：${st.nickname}"; onDone(); return@LaunchedEffect }
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            failed = true; status = e.message ?: "登录失败"
        }
    }
    QRBlock("用已登录的汽水音乐 App 扫码并确认", image, status, failed, saved, { refresh++ }) { saved = it }
}

/** QQ 音乐：四个渠道，同 iOS QQLoginPane。首次展开若还挂着同渠道没过期的码就接着等；刷新 / 换渠道才出新码。 */
@Composable
fun QQLoginPane(vm: AppViewModel, onDone: () -> Unit) {
    val login = vm.repo.qq.login
    var channel by remember { mutableStateOf(QQChannel.QQ) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在获取二维码…") }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var fresh by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    fun newCode() { fresh = true; refresh++ }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Segmented(QQChannel.entries.map { it.title }, channel.ordinal, Modifier.padding(horizontal = 16.dp)) {
            if (channel != QQChannel.entries[it]) { channel = QQChannel.entries[it]; newCode() }
        }
        if (channel == QQChannel.PHONE) {
            PhoneCodeLoginForm("用 QQ 音乐账号绑定的手机号登录（平台要求人机验证时请改用扫码）",
                send = { login.sendPhoneCode(it) }, login = { p, c -> login.phoneLogin(p, c).also { onDone() } },
                modifier = Modifier.padding(horizontal = 16.dp))
        } else {
            QRBlock(channel.hint, image, status, failed, saved, { newCode() }) { saved = it }
        }
    }
    LaunchedEffect(refresh) {
        if (channel == QQChannel.PHONE) { login.cancel(); return@LaunchedEffect }
        val resume = !fresh && login.canResume(channel)
        if (!resume) { image = null; saved = false; status = "正在获取二维码…" }
        failed = false
        try {
            val name = login.scan(channel, fresh = !resume, onImage = { b ->
                BitmapFactory.decodeByteArray(b, 0, b.size)?.let { image = it }
            }, onStatus = { status = it })
            status = "登录成功：$name"
            onDone()
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            failed = true; status = e.message ?: "登录失败"
        }
        fresh = false
    }
}

/** 二维码块：说明 · 180 白底圆角码 · 状态 · 刷新 / 存到相册。 */
@Composable
private fun QRBlock(hint: String, image: Bitmap?, status: String, failed: Boolean, saved: Boolean,
                    onRefresh: () -> Unit, onSaved: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(hint, fontSize = pt(13f), color = w(0.7f))
        Box(Modifier.size(180.dp).background(Color.White, RoundedCornerShape(14.dp)).padding(10.dp), Alignment.Center) {
            if (image != null) Image(image.asImageBitmap(), "登录二维码", Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
            else CircularProgressIndicator(Modifier.size(22.dp), color = Color.Black, strokeWidth = 2.dp)
        }
        Text(status, fontSize = pt(13f), color = if (failed) RedC else w(0.6f), textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BorderedButton("刷新二维码", true, onRefresh)
            if (!me.rrmm.yinduo.tv.LocalTv.current) BorderedButton(if (saved) "已存到相册" else "存到相册", image != null) {
                image?.let { if (saveToGallery(ctx, it)) onSaved(true) }
            }
        }
    }
}

/** 手机号 + 短信验证码，同 iOS PhoneCodeLoginForm。 */
@Composable
fun PhoneCodeLoginForm(hint: String, send: suspend (String) -> Int, login: suspend (String, String) -> String, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var countdown by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var loggingIn by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(countdown > 0) { while (countdown > 0) { delay(1000); if (countdown > 0) countdown-- } }
    val canSend = countdown == 0 && !sending && phone.length == 11
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(hint, fontSize = pt(13f), color = w(0.7f), textAlign = TextAlign.Center)
        LoginField {
            Text("+86", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = w(0.7f))
            Input(phone, "手机号", Modifier.weight(1f)) { v -> phone = v.filter { it.isDigit() }.take(11) }
        }
        LoginField {
            Input(code, "短信验证码", Modifier.weight(1f)) { v -> code = v.filter { it.isDigit() }.take(8) }
            Text(if (countdown > 0) "$countdown 秒后重发" else if (sending) "发送中…" else "获取验证码",
                fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = if (canSend) CyanC else w(0.35f),
                modifier = Modifier.tap {
                    if (!canSend) return@tap
                    scope.launch {
                        sending = true; error = null; done = null
                        try { countdown = send(phone) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message }
                        sending = false
                    }
                })
        }
        val enabled = !loggingIn && phone.length == 11 && code.length >= 4
        Box(Modifier.fillMaxWidth().height(40.dp).background(CyanC.copy(alpha = if (enabled) 1f else 0.35f), RoundedCornerShape(10.dp))
            .tap {
                if (!enabled) return@tap
                scope.launch {
                    loggingIn = true; error = null
                    try { done = "登录成功：" + login(phone, code) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message }
                    loggingIn = false
                }
            }, Alignment.Center) {
            Text(if (loggingIn) "正在登录…" else "登录", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.Black)
        }
        error?.let { Text(it, fontSize = pt(13f), color = RedC, textAlign = TextAlign.Center) }
            ?: done?.let { Text(it, fontSize = pt(13f), color = GreenC) }
    }
}

@Composable
private fun LoginField(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().height(44.dp).background(w(0.08f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun Input(value: String, prompt: String, modifier: Modifier, onChange: (String) -> Unit) {
    Box(modifier, Alignment.CenterStart) {
        if (value.isEmpty()) Text(prompt, fontSize = pt(15f), color = w(0.35f))
        BasicTextField(value, onChange, singleLine = true, cursorBrush = SolidColor(CyanC),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = TextStyle(color = Color.White, fontSize = pt(15f)), modifier = Modifier.fillMaxWidth())
    }
}

/** iOS .segmented（深色）：灰轨道 + 亮一点的选中块。 */
@Composable
fun Segmented(items: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().height(32.dp).background(Color(0x3D767680), RoundedCornerShape(9.dp)).padding(2.dp)) {
        items.forEachIndexed { i, t ->
            Box(Modifier.weight(1f).fillMaxSize()
                .background(if (i == selected) Color(0xFF636366) else Color.Transparent, RoundedCornerShape(7.dp))
                .tap { onSelect(i) }, Alignment.Center) {
                Text(t, fontSize = pt(13f), fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Medium, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

/** iOS .bordered 小按钮：浅灰底 + 青色字。 */
@Composable
private fun BorderedButton(title: String, enabled: Boolean, onTap: () -> Unit) {
    Box(Modifier.alpha(if (enabled) 1f else 0.4f).background(w(0.12f), RoundedCornerShape(8.dp))
        .tap { if (enabled) onTap() }.padding(horizontal = 12.dp, vertical = 7.dp)) {
        Text(title, fontSize = pt(13f), color = CyanC)
    }
}

private fun qrBitmap(text: String, size: Int = 512): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
    val px = IntArray(size * size) { if (m.get(it % size, it / size)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

private fun saveToGallery(ctx: Context, bmp: Bitmap): Boolean = runCatching {
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "yinduo-login-${System.currentTimeMillis()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/音多")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
    ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    true
}.getOrDefault(false)
