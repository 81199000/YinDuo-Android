package me.rrmm.yinduo.ui2

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.HeartBroken
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.data.SourceTier
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerController
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.ui.AppViewModel
import kotlin.math.max
import kotlin.math.min

/** iOS MusicDock.albumCardH：长按黑胶，胶囊拉高这么多露出专辑卡。 */
const val ALBUM_CARD_H = 196f

private val CyanX = Color(0xFF64D2FF)
private val SheetFill = Color(0xFB1C1C1E)
private fun shortName(p: String) = PlatformBrand.name(p).replace("音乐", "")

/** 各家分享链接（iOS YinDuoPlatforms.shareURL）。 */
private fun shareUrl(s: Song): String? = when (s.platform) {
    Platform.NETEASE -> "https://music.163.com/song?id=${s.id}"
    Platform.QQ -> "https://y.qq.com/n/ryqq/songDetail/${s.id}"
    Platform.KUGOU -> "https://www.kugou.com/song/#hash=${s.id}"
    Platform.BODIAN -> null
    Platform.QISHUI -> "https://music.douyin.com/qishui/share/track?track_id=${s.id}"
}

// ------------------------------------------------------------------ 专辑卡（iOS App/AlbumCard.swift）

@Composable
fun AlbumCard(ui: PlayerUi, dockRadius: Float, likePlatforms: List<Platform>, player: PlayerController, onComments: () -> Unit, onSource: () -> Unit) {
    val song = ui.current ?: return
    val ctx = LocalContext.current
    val inset = 18f
    val cover = 116f
    Column(Modifier.fillMaxSize().padding(horizontal = inset.dp).padding(top = inset.dp).semantics { contentDescription = "albumCard" },
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
            val r = min(cover / 2, max(0f, dockRadius - inset))
            Box(Modifier.shadow(10.dp, RoundedCornerShape(r.dp))) { CoverThumb(song.cover, cover, round = false, corner = r) }
            Column(Modifier.weight(1f).height(cover.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(song.album.takeIf { it.isNotBlank() } ?: song.name, fontSize = pt(18f), fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(song.artistText, fontSize = pt(14f), fontWeight = FontWeight.Medium, color = w(0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                SourceEntry(ui, onSource)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(if (ui.liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (ui.liked) Color(0xFFFF375F) else Color.White, "喜欢",
                if (ui.liked) "albumUnlike" else "albumLike", Modifier.weight(1f)) { player.toggleLike(likePlatforms) }
            Pill(Icons.Filled.ChatBubbleOutline, Color.White, if (ui.commentCount > 0) shortCount(ui.commentCount) else "评论", "albumComments",
                Modifier.weight(1f), onComments)
            shareUrl(song)?.let { url ->
                Pill(Icons.AutoMirrored.Filled.Reply, Color.White, "转发", "albumShare", Modifier.weight(1f)) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, song.name)
                        .putExtra(Intent.EXTRA_TEXT, "${song.name} - ${song.artistText}\n$url")
                    runCatching { ctx.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            // 更多：加入歌单 / 新建歌单 / 去歌手页 / 去专辑页（沿用长按滚筒那份菜单）
            Box(Modifier.size(44.dp, 40.dp).glassIn(CircleShape).tap { SongMenuCenter.present(song, fromDock = true) }.semantics { contentDescription = "albumMore" },
                contentAlignment = Alignment.Center) { Icon(Icons.Filled.MoreHoriz, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun Pill(icon: ImageVector, tint: Color, text: String, id: String, modifier: Modifier, action: () -> Unit) {
    Row(modifier.height(40.dp).glassIn(CircleShape).tap(action).semantics { contentDescription = id }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(17.dp))
        Text(text, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** iOS AggSourceEntry：「当前来源 ● 平台 · 档 手动 ›」+ 红心同步状态。 */
@Composable
private fun SourceEntry(ui: PlayerUi, open: () -> Unit) {
    val song = ui.current ?: return
    val p = (ui.usingPlatform ?: song.platform).tag
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.tap(open).semantics { contentDescription = "sourceEntry" }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("当前来源", fontSize = pt(13f), color = w(0.5f))
            Box(Modifier.size(7.dp).background(PlatformBrand.color(p), CircleShape))
            Text(shortName(p) + (ui.quality?.let { " · " + SourceTier.label(SourceTier.of(it)) } ?: ""), fontSize = pt(13f), fontWeight = FontWeight.SemiBold,
                color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (ui.manualSource) Text("手动", fontSize = pt(10f), fontWeight = FontWeight.Bold, color = CyanX)
            Icon(Icons.Filled.ChevronRight, null, tint = w(0.4f), modifier = Modifier.size(14.dp))
        }
        val target = ui.likeTarget
        if (target != null && ui.likeStates.isNotEmpty()) {
            val syncing = ui.likeStates.count { it.value == "syncing" }
            val failed = ui.likeStates.any { it.value !in setOf("ok", "missing", "syncing") }
            Row(Modifier.semantics { contentDescription = "sourceLikeLine" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (syncing > 0) {
                    CircularProgressIndicator(Modifier.size(10.dp), color = Color.White, strokeWidth = 1.2.dp)
                    Text("同步中 ${ui.likeStates.count { it.value == "ok" }}/${ui.likeStates.size}", fontSize = pt(11f), color = w(0.6f))
                } else {
                    Icon(if (target) Icons.Filled.Favorite else Icons.Filled.HeartBroken, null, tint = if (failed) RedC else if (target) PinkC else w(0.5f),
                        modifier = Modifier.size(11.dp))
                    Text(likeSummary(ui.likeStates, target), fontSize = pt(11f), color = if (failed) RedC else w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** iOS YDAggSource.likeSummary：已收藏：QQ、网易云 · 汽水没有这首 · 汽水失败：… */
internal fun likeSummary(states: Map<Platform, String>, liked: Boolean): String {
    val ok = states.filter { it.value == "ok" }.keys.map { shortName(it.tag) }
    val missing = states.filter { it.value == "missing" }.keys.map { shortName(it.tag) }
    val failed = states.filter { it.value !in setOf("ok", "missing", "syncing") }
    val parts = ArrayList<String>()
    if (ok.isNotEmpty()) parts += (if (liked) "已收藏：" else "已取消：") + ok.joinToString("、")
    if (missing.isNotEmpty()) parts += missing.joinToString("、") + "没有这首"
    for ((p, why) in failed) parts += shortName(p.tag) + "失败：" + why
    return if (parts.isEmpty()) "没有已登录的平台" else parts.joinToString(" · ")
}

// ------------------------------------------------------------------ 换源面板（iOS AggSourceSheet）

@Composable
fun SourceSheet(vm: AppViewModel, agg: AggState, ui: PlayerUi, close: () -> Unit) {
    BackHandler(onBack = close)
    val song = ui.current
    val rows = remember(song?.key) { mutableStateMapOf<Platform, MusicRepository.SourceVersion>() }
    val platforms = remember(song?.key, agg.platforms) {
        val ps = agg.platforms.mapNotNull { Platform.fromTag(it) }
        if (song != null && song.platform !in ps && vm.repo.isLoggedIn(song.platform)) listOf(song.platform) + ps else ps
    }
    LaunchedEffect(song?.key, platforms) {
        val s = song ?: return@LaunchedEffect
        for (p in platforms) if (rows[p] == null) launch {
            val v = vm.repo.probeSource(s, p)
            android.util.Log.i("YinDuo", "换源探测 ${s.key} ${p.tag} 能放=${v.playable} 档=${v.tier} ${v.reason ?: ""}")
            rows[p] = v
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).tap(close), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().heightIn(min = 320.dp, max = 640.dp).background(SheetFill, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .border(0.6.dp, w(0.16f), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).tap {}.semantics { contentDescription = "sourceSheet" }
            .verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 24.dp)) {
            if (song == null) { Text("还没有在放的歌", color = w(0.6f), modifier = Modifier.padding(40.dp)); return@Column }
            val usingP = ui.usingPlatform ?: song.platform
            val waiting = platforms.count { rows[it] == null }
            // 排序：能放的在前、档高的在前，同档按平台顺序
            val ranked = platforms.filter { rows[it] != null }.sortedWith(compareBy({ if (rows[it]!!.playable) 0 else 1 }, { -rows[it]!!.tier }, { platforms.indexOf(it) }))
            val best = ranked.firstOrNull { rows[it]!!.playable }
            val all = ranked + platforms.filter { rows[it] == null }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("换源", fontSize = pt(20f), fontWeight = FontWeight.Bold, color = Color.White)
                Text("${song.name} · ${song.artistText}", fontSize = pt(13f), color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (ui.manualSource) Text("恢复自动", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = CyanX,
                    modifier = Modifier.tap { vm.player.restoreAuto() }.semantics { contentDescription = "sourceAuto" })
            }
            val n = ranked.count { rows[it]!!.playable }
            Text(if (waiting > 0) "正在问 $waiting 个平台…  已有 $n 家能放" else if (n > 0) "$n 个平台能放这首，各家能给的最高音质：" else "已登录的平台都放不了这首",
                fontSize = pt(12f), color = w(0.6f), modifier = Modifier.padding(top = 4.dp, bottom = 12.dp).semantics { contentDescription = "sourceSubtitle" })
            Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(20.dp))) {
                all.forEachIndexed { i, p ->
                    val v = rows[p]
                    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 14.dp).semantics { contentDescription = "sourceRow.${p.tag}" },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val ok = v?.playable == true
                        Box(Modifier.size(10.dp).alpha(if (v == null) 0.5f else if (ok) 1f else 0.4f).background(PlatformBrand.color(p.tag), CircleShape))
                        Text(PlatformBrand.name(p.tag), fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = w(if (v == null) 0.6f else if (ok) 1f else 0.55f))
                        if (v == null) { Spacer(Modifier.weight(1f)); CircularProgressIndicator(Modifier.size(15.dp), color = Color.White, strokeWidth = 1.5.dp) }
                        else {
                            if (ok) {
                                Text(SourceTier.label(v.tier), fontSize = pt(11f), fontWeight = FontWeight.Bold, color = Color.White,
                                    modifier = Modifier.background(if (v.tier >= 4) Color(0xFFFFD60A).copy(alpha = 0.25f) else if (v.tier == 3) CyanX.copy(alpha = 0.22f) else w(0.12f), CircleShape)
                                        .padding(horizontal = 7.dp, vertical = 2.dp))
                                if (best == p) Text("最高", fontSize = pt(10f), fontWeight = FontWeight.Bold, color = w(0.6f))
                                Spacer(Modifier.weight(1f))
                            } else Text(v.reason ?: "放不了", fontSize = pt(12f), color = RedC.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f))
                            if (usingP == p) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.Filled.Check, null, tint = CyanX, modifier = Modifier.size(14.dp))
                                Text("正在用", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = CyanX)
                            } else if (ok) Box(Modifier.height(30.dp).glassIn(CircleShape).tap { vm.player.switchSource(p) }.padding(horizontal = 14.dp)
                                .semantics { contentDescription = "sourceSwitch.${p.tag}" }, contentAlignment = Alignment.Center) {
                                Text("切换", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                    }
                    if (i < all.size - 1) Box(Modifier.padding(start = 34.dp).fillMaxWidth().height(0.5.dp).background(w(0.1f)))
                }
            }
            val off = Platform.entries.filter { !vm.repo.isLoggedIn(it) }.map { shortName(it.tag) }
            Text("自动：本家能放完整版就用本家；只给试听或放不了，自动换到别家的同一首。手动切换只对这一首生效。" +
                (if (off.isNotEmpty()) "未登录：${off.joinToString("、")}。" else ""), fontSize = pt(12f), color = w(0.6f), modifier = Modifier.padding(top = 12.dp))
            // 红心同步
            val target = ui.likeTarget
            if (target != null && ui.likeStates.isNotEmpty()) {
                val syncing = ui.likeStates.count { it.value == "syncing" }
                val failed = ui.likeStates.filter { it.value !in setOf("ok", "missing", "syncing") }
                Row(Modifier.padding(top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(if (target) Icons.Filled.Favorite else Icons.Filled.HeartBroken, null, tint = if (target) PinkC else w(0.6f), modifier = Modifier.size(17.dp))
                    Text(if (syncing > 0) "红心同步中…" else likeSummary(ui.likeStates, target), fontSize = pt(15f), fontWeight = FontWeight.SemiBold,
                        color = if (failed.isNotEmpty() && syncing == 0) RedC else Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).semantics { contentDescription = "sourceLikeSummary" })
                    if (failed.isNotEmpty() && syncing == 0) Text("全部重试", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = RedC,
                        modifier = Modifier.tap { vm.player.retryLike() }.semantics { contentDescription = "sourceRetryAll" })
                }
                Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(20.dp))) {
                    val ps = platforms.filter { ui.likeStates[it] != null }
                    ps.forEachIndexed { i, p ->
                        val st = ui.likeStates[p] ?: "syncing"
                        Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 14.dp).semantics { contentDescription = "sourceLike.${p.tag}" },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.size(10.dp).background(PlatformBrand.color(p.tag), CircleShape))
                            Text(PlatformBrand.name(p.tag), fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White)
                            Spacer(Modifier.width(6.dp))
                            when (st) {
                                "syncing" -> { Spacer(Modifier.weight(1f)); CircularProgressIndicator(Modifier.size(15.dp), color = Color.White, strokeWidth = 1.5.dp) }
                                "ok" -> { Spacer(Modifier.weight(1f)); Icon(Icons.Filled.Check, null, tint = Color(0xFF30D158), modifier = Modifier.size(14.dp))
                                    Text(if (target) "已同步" else "已取消", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color(0xFF30D158)) }
                                "missing" -> Text("该平台没有这首，不用同步", fontSize = pt(12f), color = w(0.6f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
                                else -> {
                                    Text(st, fontSize = pt(12f), color = RedC, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.End)
                                    Box(Modifier.height(28.dp).glassIn(CircleShape).tap { vm.player.retryLike(listOf(p)) }.padding(horizontal = 12.dp)
                                        .semantics { contentDescription = "sourceRetry.${p.tag}" }, contentAlignment = Alignment.Center) {
                                        Text("重试", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = RedC)
                                    }
                                }
                            }
                        }
                        if (i < ps.size - 1) Box(Modifier.padding(start = 34.dp).fillMaxWidth().height(0.5.dp).background(w(0.1f)))
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ 放不了的横幅（iOS PlayFailBanner）

@Composable
fun PlayFailBanner(fail: Pair<String, String>?, top: Float, hide: () -> Unit) {
    val f = fail ?: return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val shape = RoundedCornerShape(18.dp)
        Row(Modifier.padding(horizontal = 16.dp).padding(top = (top + 8f).dp).fillMaxWidth().background(Color.Black.copy(alpha = 0.78f), shape)
            .border(0.8.dp, OrangeC.copy(alpha = 0.5f), shape).tap(hide).padding(horizontal = 14.dp, vertical = 12.dp).semantics { contentDescription = "playFailBanner" },
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Filled.Warning, null, tint = OrangeC, modifier = Modifier.size(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(f.first, fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White)
                Text(f.second, fontSize = pt(13f), color = w(0.8f))
            }
        }
    }
}
