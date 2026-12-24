package me.rrmm.yinduo.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import me.rrmm.yinduo.model.Platform

/**
 * 登录：
 * - 网易云：扫码（拿另一台手机的网易云 App 扫）或网页登录（手机号/验证码，在 App 内完成）
 * - QQ 音乐：App 内网页登录 y.qq.com，登录成功后从 Cookie 读 uin + qm_keyst
 * 凭证只存在本机 SharedPreferences，不上传任何服务器。
 */
@Composable
fun LoginScreen(vm: AppViewModel, platform: Platform, inPanel: Boolean = false, onDone: () -> Unit) {
    when (platform) {
        Platform.NETEASE -> {
            var mode by remember { mutableIntStateOf(0) }
            Column(Modifier.fillMaxSize()) {
                if (!inPanel) Header("登录网易云")
                TabRow(mode, containerColor = if (inPanel) androidx.compose.ui.graphics.Color.Transparent else Pond.deep,
                    contentColor = if (inPanel) androidx.compose.ui.graphics.Color(0xFF64D2FF) else Pond.koi,
                    divider = {},
                    indicator = { pos -> if (inPanel) androidx.compose.material3.TabRowDefaults.SecondaryIndicator(
                        androidx.compose.material3.TabRowDefaults.run { Modifier.tabIndicatorOffset(pos[mode]) },
                        height = 2.5.dp, color = androidx.compose.ui.graphics.Color(0xFF64D2FF))
                        else androidx.compose.material3.TabRowDefaults.SecondaryIndicator(androidx.compose.material3.TabRowDefaults.run { Modifier.tabIndicatorOffset(pos[mode]) }) }) {
                    Tab(mode == 0, { mode = 0 }, text = { Text("扫码") })
                    Tab(mode == 1, { mode = 1 }, text = { Text("网页登录") })
                }
                if (mode == 0) NeteaseQr(vm, onDone)
                else WebLogin("https://music.163.com/m/login", "https://music.163.com") { cookie ->
                    val map = parseCookie(cookie)
                    if (map["MUSIC_U"].isNullOrEmpty()) false
                    else { vm.repo.netease.client.setCookies(map); true }
                }.also { if (it) LaunchedEffect(Unit) { onDone() } }
            }
        }
        Platform.QQ -> Column(Modifier.fillMaxSize()) {
            if (!inPanel) Header("登录 QQ 音乐", "用 QQ 或微信登录，登录完自动返回")
            val ok = WebLogin("https://y.qq.com/n/ryqq/profile", "https://y.qq.com", desktop = true) { cookie ->
                vm.repo.qq.absorbWebCookies(cookie)
            }
            if (ok) LaunchedEffect(Unit) { onDone() }
        }
        Platform.KUGOU, Platform.BODIAN -> Text("在「我的」里扫码登录", color = Pond.mist, modifier = Modifier.padding(20.dp))
        Platform.QISHUI -> Text("汽水音乐下一批接入", color = Pond.mist, modifier = Modifier.padding(20.dp))
    }
}

@Composable
private fun NeteaseQr(vm: AppViewModel, onDone: () -> Unit) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("正在取二维码…") }
    LaunchedEffect(Unit) {
        val api = vm.repo.netease
        while (true) {
            val key = runCatching { api.qrKey() }.getOrNull()
            if (key == null) { status = "取二维码失败，3 秒后重试"; delay(3000); continue }
            bitmap = qr(api.qrUrl(key), 640)
            status = "用另一台手机的网易云音乐 App 扫码"
            while (true) {
                delay(2000)
                when (runCatching { api.qrCheck(key) }.getOrDefault(801)) {
                    800 -> { status = "二维码过期，已刷新"; break }
                    802 -> status = "已扫码，请在手机上确认"
                    803 -> { status = "登录成功"; onDone(); return@LaunchedEffect }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(260.dp).background(Color.White).padding(10.dp), Alignment.Center) {
            bitmap?.let { Image(it.asImageBitmap(), "登录二维码", Modifier.fillMaxSize()) }
        }
        Text(status, color = Pond.ink, fontSize = 15.sp)
        Text("只有这一台手机？切到「网页登录」用手机号验证码登录。", color = Pond.mist, fontSize = 12.sp)
    }
}

/** 返回是否已登录成功。check 收到当前域名的 Cookie 串，认出凭证就存下并返回 true。 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebLogin(url: String, cookieUrl: String, desktop: Boolean = false, check: (String) -> Boolean): Boolean {
    var done by remember { mutableStateOf(false) }
    if (done) { Text("登录成功", color = Pond.koi, modifier = Modifier.padding(20.dp)); return true }
    LaunchedEffect(Unit) {
        while (!done) {
            delay(1500)
            val c = CookieManager.getInstance().getCookie(cookieUrl).orEmpty()
            if (c.isNotEmpty() && check(c)) done = true
        }
    }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
        CookieManager.getInstance().setAcceptCookie(true)
        WebView(ctx).apply {
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            if (desktop) {
                settings.userAgentString = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                settings.useWideViewPort = true; settings.loadWithOverviewMode = true
                settings.builtInZoomControls = true; settings.displayZoomControls = false
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, u: String?) {
                    val c = CookieManager.getInstance().getCookie(cookieUrl).orEmpty()
                    if (!done && c.isNotEmpty() && check(c)) done = true
                }
            }
            loadUrl(url)
        }
    })
    return false
}

private fun parseCookie(c: String): Map<String, String> = c.split(";").mapNotNull {
    val i = it.indexOf('='); if (i <= 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
}.toMap()

private fun qr(text: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}
