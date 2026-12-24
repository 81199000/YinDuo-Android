package me.rrmm.yinduo.ui2

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rrmm.yinduo.BuildConfig
import me.rrmm.yinduo.R
import me.rrmm.yinduo.service.AboutContent
import me.rrmm.yinduo.service.AboutSection
import me.rrmm.yinduo.service.Notice
import me.rrmm.yinduo.service.YinDuoAbout
import me.rrmm.yinduo.service.YinDuoNotices
import me.rrmm.yinduo.service.YinDuoUpdate

private val card = RoundedCornerShape(20.dp)

/** 通知页（iOS SettingsNoticesPage） */
@Composable
fun NoticesPage() {
    val ctx = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { YinDuoNotices.refresh(); loading = false }
    val items = YinDuoNotices.items
    if (items.isEmpty()) Column(Modifier.fillMaxWidth().padding(vertical = 50.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.NotificationsOff, null, tint = w(0.35f), modifier = Modifier.size(32.dp))
        Text(if (loading) "正在获取…" else "暂时没有通知", fontSize = pt(16f), color = w(0.55f))
        Text("新功能、使用教程会在这里发", fontSize = pt(12f), color = w(0.4f))
    } else {
        if (YinDuoNotices.unread > 0) Text("全部已读", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC, textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth().tap { YinDuoNotices.markAllRead() })
        items.forEach { n -> NoticeCard(n, ctx) }
    }
}

@Composable
private fun NoticeCard(n: Notice, ctx: Context) {
    Column(Modifier.fillMaxWidth().glassIn(card).tap { YinDuoNotices.markRead(n) }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!YinDuoNotices.isRead(n)) Box(Modifier.size(8.dp).background(Color.Red, CircleShape))
            Text(n.title, fontSize = pt(16f), fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            n.date?.let { Text(it, fontSize = pt(12f), color = w(0.4f)) }
        }
        Text(n.body, fontSize = pt(14f), color = w(0.75f))
        n.url?.let { u -> Text((n.action ?: "去看看") + " ↗", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = CyanC,
            modifier = Modifier.tap { YinDuoNotices.markRead(n); YinDuoAbout.open(ctx, u) }) }
    }
}

/** 新通知弹一次（iOS popup）。 */
@Composable
fun NoticePopup() {
    val n = YinDuoNotices.popup ?: return
    val ctx = LocalContext.current
    val close = { YinDuoNotices.markRead(n); YinDuoNotices.popup = null }
    androidx.compose.material3.AlertDialog(onDismissRequest = close, title = { Text(n.title) }, text = { Text(n.body) },
        confirmButton = { androidx.compose.material3.TextButton({ n.url?.let { YinDuoAbout.open(ctx, it) }; close() }) { Text(if (n.url != null) n.action ?: "去看看" else "知道了") } },
        dismissButton = if (n.url != null) ({ androidx.compose.material3.TextButton(close) { Text("知道了") } }) else null)
}

/** 关于页（iOS SettingsAboutPage）。源码那行没放：公开仓库是 iOS 版的，不是这个 App 的。 */
@Composable
fun AboutPage(onTour: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { AboutContent.refresh(ctx) }
    LaunchedEffect(Unit) { if (!YinDuoUpdate.checked) YinDuoUpdate.check() }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.mipmap.ic_launcher), null, Modifier.size(84.dp).clip(RoundedCornerShape(19.dp)))
        Text("音多", fontSize = pt(24f), fontWeight = FontWeight.Bold, color = Color.White)
        Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", fontSize = pt(13f), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = w(0.5f))
    }
    UpdateCard()
    Column(Modifier.fillMaxWidth().glassIn(card)) {
        Line("支持平台", "汽水 · 网易云 · QQ · 酷狗 · 波点")
        GlassDivider(16f); Line("账号凭证", "只存在本机，不上传")
        GlassDivider(16f); Line("重看操作介绍", "", Icons.Outlined.TouchApp, CyanC, 20f, onTour)
    }
    AboutContent.sections.forEach { AboutSectionCard(it, ctx) }
    Text("音多只调用各平台官方网页接口，播放的都是平台给的普通文件，不破解任何加密格式。歌曲版权归各平台及权利人所有。",
        fontSize = pt(12f), color = w(0.4f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp))
}

/** 官网 about.json 里的一组：标题、若干行、底下一句说明。 */
@Composable
private fun AboutSectionCard(s: AboutSection, ctx: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (s.title.isNotEmpty()) Text(s.title, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = w(0.5f), modifier = Modifier.padding(start = 6.dp))
        Column(Modifier.fillMaxWidth().glassIn(card)) {
            s.items.forEachIndexed { i, a ->
                if (i > 0) GlassDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).tap { YinDuoAbout.openItem(ctx, a) }.padding(horizontal = 15.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val icon = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                    val local = when (a.icon) { "douduo.png" -> R.drawable.otherapp_douduo; "guoduo.png" -> R.drawable.otherapp_guoduo; "oneduo.png" -> R.drawable.otherapp_oneduo; else -> 0 }
                    if (local != 0) Image(painterResource(local), null, icon)
                    else coil.compose.AsyncImage(a.iconUrl, null, icon.background(w(0.12f)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(a.title, fontSize = pt(15.5f), fontWeight = FontWeight.SemiBold, color = Color.White)
                        if (a.subtitle.isNotEmpty()) Text(a.subtitle, fontSize = pt(12f), color = w(0.5f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Icon(Icons.Filled.ChevronRight, null, tint = w(0.3f), modifier = Modifier.size(16.dp))
                }
            }
        }
        if (s.footer.isNotEmpty()) Text(s.footer, fontSize = pt(12f), color = w(0.4f), modifier = Modifier.padding(horizontal = 6.dp))
    }
}

@Composable
private fun UpdateCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val up = YinDuoUpdate
    Column(Modifier.fillMaxWidth().glassIn(card).padding(15.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsIcon(Icons.Filled.Sync, Color(0.24f, 0.78f, 0.48f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("版本更新", fontSize = pt(15.5f), fontWeight = FontWeight.SemiBold, color = Color.White)
                Text(up.status, fontSize = pt(12f), color = if (up.hasUpdate) CyanC else w(0.5f))
            }
            Text("检查更新", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color.White,
                modifier = Modifier.background(w(0.12f), CircleShape).tap { scope.launch { up.check() } }.padding(horizontal = 12.dp, vertical = 7.dp))
        }
        val r = up.latest
        if (up.hasUpdate && r != null) {
            if (r.notes.isNotEmpty()) Text(r.notes, fontSize = pt(13f), color = w(0.75f))
            Text("下载后直接安装，不会丢登录和设置。", fontSize = pt(12f), color = w(0.5f))
            Box(Modifier.fillMaxWidth().height(42.dp).background(CyanC, RoundedCornerShape(12.dp)).tap { YinDuoAbout.open(ctx, r.url) }, contentAlignment = Alignment.Center) {
                Text("下载新版", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = Color.Black)
            }
        }
    }
}

@Composable
private fun Line(k: String, v: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, iconTint: Color = w(0.4f), iconSize: Float = 14f, go: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().height(48.dp).then(if (go != null) Modifier.tap(go) else Modifier).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(k, fontSize = pt(15f), color = Color.White); Spacer(Modifier.weight(1f)); Text(v, fontSize = pt(14f), color = w(0.55f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (icon != null) { Spacer(Modifier.width(8.dp)); Icon(icon, null, tint = iconTint, modifier = Modifier.size(iconSize.dp)) }
    }
}
