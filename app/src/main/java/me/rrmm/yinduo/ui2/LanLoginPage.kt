package me.rrmm.yinduo.ui2

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import me.rrmm.yinduo.lan.LanLogin
import me.rrmm.yinduo.lan.LanProtocol
import me.rrmm.yinduo.ui.AppViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 全局开关：入口行和首次自动弹出都只改它（iOS LanLoginNav）。 */
object LanLoginNav { var open by androidx.compose.runtime.mutableStateOf(false) }

/** 挂在根视图：弹出页面；首次启动一家都没登录时自动弹一次（iOS LanLoginHost）。 */
@Composable
fun LanLoginHost(vm: AppViewModel, agg: AggState) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val lan = androidx.compose.runtime.remember { LanLogin(ctx.applicationContext, vm.repo, { p -> vm.accounts.value[p]?.nickname }) { p -> vm.loggedIn(p) } }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (YDPrefs.bool(ctx, "lanLoginAutoShown", false)) return@LaunchedEffect
        YDPrefs.setBool(ctx, "lanLoginAutoShown", true)
        kotlinx.coroutines.delay(1200)
        if (me.rrmm.yinduo.model.Platform.entries.none { vm.repo.isLoggedIn(it) }) LanLoginNav.open = true
    }
    if (LanLoginNav.open) FullDialog({ LanLoginNav.open = false }) { LanLoginPage(vm, agg, lan) { LanLoginNav.open = false } }
}

/**
 * 浏览器登录页（iOS LanLoginPage）：页面在前台时开局域网服务，电脑浏览器输入本页显示的地址就能出各家二维码，
 * 用各平台官方 App 扫，登录结果落在这台手机的音多里。页面关闭即停服务；进后台暂停监听；10 分钟自动关；停留期间保持亮屏。
 * 入口：「我的」账号区一行。
 */
@Composable
fun LanLoginPage(vm: AppViewModel, agg: AggState, lan: LanLogin, onClose: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val ctx = LocalContext.current
    var openPane by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onClose)
    // 开服务 + 亮屏；离开停服务、恢复息屏设置
    DisposableEffect(Unit) {
        val win = (ctx as? Activity)?.window ?: (ctx as? android.content.ContextWrapper)?.baseContext.let { it as? Activity }?.window
        val before = win?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        win?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lan.start()
        onDispose { lan.stop(); if (!before) win?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    // 进后台只关监听，回前台在期限内重开（iOS scenePhase）
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> when (e) { Lifecycle.Event.ON_START -> lan.resume(); Lifecycle.Event.ON_STOP -> lan.pause(); else -> {} } }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    // 弹窗窗口铺满整屏（含状态栏）：iOS fullScreenCover 是整屏黑底
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        // 顶栏：标题居中 +「完成」
        Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp)) {
            Text("浏览器登录", fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.align(Alignment.Center))
            Text("完成", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = CyanC,
                modifier = Modifier.align(Alignment.CenterEnd).tap(onClose).semantics { contentDescription = "lanDone" })
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("在电脑浏览器里扫码登录", fontSize = pt(22f), fontWeight = FontWeight.Bold, color = Color.White)
                Text("电脑和手机连同一个 Wi‑Fi，在电脑浏览器地址栏输入下面的地址，点平台出二维码，用那家官方 App 扫。\n也可以直接点下面没登录的平台，在本机出码。",
                    fontSize = pt(14f), color = w(0.7f))
            }
            SectionHeader("本机地址")
            Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if (lan.isRunning) Color(0xFF30D158) else OrangeC, CircleShape))
                    Text(if (lan.isRunning) "服务已开启" else if (lan.notice == null) "正在开启…" else "服务已关闭", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color.White)
                    Spacer(Modifier.weight(1f))
                    val stops = lan.stopsAt
                    if (stops != null && lan.isRunning) {
                        val left = ((stops - now) / 1000).coerceAtLeast(0)
                        Text("%d:%02d 后关闭".format(left / 60, left % 60), fontSize = pt(12f), color = w(0.5f), fontFamily = FontFamily.Monospace)
                    }
                }
                lan.port?.let { port ->
                    if (lan.addresses.isEmpty()) Text("没连上 Wi‑Fi，电脑浏览器打不开这台手机", fontSize = pt(15f), color = OrangeC)
                    else SelectionContainer { Column { for (ip in lan.addresses)
                        Text("http://$ip:$port", fontSize = pt(22f), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { contentDescription = "lanAddress" }) } }
                }
                lan.serviceName?.let { Text("局域网名称：$it", fontSize = pt(12f), color = w(0.5f)) }
                lan.notice?.let { n ->
                    Text(n, fontSize = pt(13f), color = OrangeC)
                    Text("重新开启", fontSize = pt(13f), color = Color.White, modifier = Modifier.background(w(0.12f), RoundedCornerShape(8.dp))
                        .tap { lan.start() }.padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
            SectionHeader("平台")
            Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp))) {
                LanProtocol.platforms.forEachIndexed { i, (id, _) ->
                    val acc = accounts[agg.platformOf(id)]
                    Row(Modifier.fillMaxWidth().height(48.dp).tap { if (acc == null) openPane = if (openPane == id) null else id }
                        .semantics { contentDescription = "lanPlatform $id" }.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(10.dp).background(PlatformBrand.color(id), CircleShape))
                        Text(PlatformBrand.name(id), fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
                        Spacer(Modifier.weight(1f))
                        when {
                            acc != null -> Text("✓ ${acc.nickname}", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color(0xFF30D158), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            lan.scanStates[id] == "scanned" -> Text("已扫码，请在手机上确认", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color(0xFFFFD60A))
                            lan.scanStates[id] == "waiting" -> Text("浏览器已出码，等待扫码", fontSize = pt(13f), color = w(0.7f))
                            else -> Text("未登录", fontSize = pt(13f), color = w(0.45f))
                        }
                        if (acc == null) Icon(if (openPane == id) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = w(0.45f), modifier = Modifier.size(16.dp))
                    }
                    if (openPane == id && acc == null) Box(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                        val done = { openPane = null; vm.loggedIn(agg.platformOf(id)) }
                        when (id) { "qq" -> QQLoginPane(vm, done); "qishui" -> QishuiQRPane(vm, done); "kugou" -> KugouQRPane(vm, done); "bodian" -> BodianQRPane(vm, done); else -> NeteaseQRPane(vm, done) }
                    }
                    if (i < LanProtocol.platforms.size - 1) Box(Modifier.fillMaxWidth().padding(start = 38.dp).height(0.5.dp).background(w(0.1f)))
                }
            }
            SectionHeader("已打开的浏览器")
            Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp))) {
                if (lan.clients.isEmpty()) Text("还没有浏览器打开", fontSize = pt(14f), color = w(0.5f), modifier = Modifier.padding(16.dp))
                else {
                    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                    for (c in lan.clients) Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Filled.Computer, null, tint = CyanC, modifier = Modifier.size(18.dp))
                        Text(c.ip, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = Color.White,
                            modifier = Modifier.weight(1f).semantics { contentDescription = "lanClient" })
                        Text(fmt.format(Date(c.lastSeen)), fontSize = pt(12f), color = w(0.5f))
                    }
                }
            }
            Text("登录凭证只保存在这台手机上，浏览器只拿到二维码和登录状态。离开本页或 10 分钟后服务自动关闭。",
                fontSize = pt(12f), color = w(0.45f), modifier = Modifier.padding(top = 14.dp, start = 4.dp, end = 4.dp))
        }
    }
    // 汽水扫码碰上官方安全验证：在这里铺出验证页（iOS QishuiVerificationSheet）
    lan.verifyView?.let { web ->
        androidx.compose.ui.window.Dialog({ lan.cancelVerification() }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(Color(0xFF1C1C1E))) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("汽水安全验证", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f))
                    Text("取消", fontSize = pt(15f), color = CyanC, modifier = Modifier.tap { lan.cancelVerification() })
                }
                androidx.compose.ui.viewinterop.AndroidView({ (web.parent as? android.view.ViewGroup)?.removeView(web); web }, Modifier.fillMaxSize().background(Color.White))
            }
        }
    }
}
