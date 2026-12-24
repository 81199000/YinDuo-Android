package me.rrmm.yinduo.ui2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.PersonOff
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rrmm.yinduo.model.Song

// 聚合页共用小件。都在面板玻璃里面，所以玻璃一律走 insideGlass 降级（白 0.10 填 + 白 0.22 描边），与 iOS LiquidGlassMod 一致。

internal val CyanC = Color(0xFF64D2FF)
internal val OrangeC = Color(0xFFFF9F0A)   // SwiftUI .orange（深色）
internal val PinkC = Color(0xFFFF375F)
internal val PurpleC = Color(0xFFBF5AF2)
internal val RedC = Color(0xFFFF453A)
internal fun w(a: Float) = Color.White.copy(alpha = a)

internal fun Modifier.glassIn(shape: Shape, tint: Color? = null) =
    this.background(tint ?: w(0.10f), shape).border(0.6.dp, w(0.22f), shape)

/** iOS SectionHeader：17 bold + 右侧 cyan 13 semibold 按钮；上 16 下 8 */
@Composable
fun SectionHeader(title: String, action: String? = null, onAction: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
        trailing()
        Spacer(Modifier.weight(1f))
        if (action != null && onAction != null)
            Text(action, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC, modifier = Modifier.tap(onAction))
    }
}

/** 面板里推进页的返回：先退这一层，不收面板。上面还盖着待播清单 / 评论 / 歌曲菜单时让它们先收。 */
@Composable
fun PanelBack(enabled: Boolean, back: () -> Unit) =
    androidx.activity.compose.BackHandler(enabled && !SongMenuCenter.queueOpen && !SongMenuCenter.commentsOpen && SongMenuCenter.song == null, back)

/** iOS palettePage / queuePage 的标题栏：左上角「‹ 标题」，17 bold，高 44，左右 20。 */
@Composable
fun PushBackBar(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(Modifier.heightIn(min = 44.dp).tap(back).padding(end = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Filled.ArrowBackIosNew, "返回", tint = Color.White, modifier = Modifier.size(17.dp))
            Text(title, fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** iOS AggBackBar：‹ 返回（15 semibold）| 标题居中 | 56 占位；padding h20 top8 bottom4 */
@Composable
fun AggBackBar(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.tap(back), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.ArrowBackIosNew, null, tint = Color.White, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text("返回", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        Spacer(Modifier.weight(1f))
        Text(title, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.width(56.dp))
    }
}

/** iOS GlassField：放大镜 + 输入框 + 清除；padding h16，高 46，胶囊玻璃 */
@Composable
fun GlassField(text: String, onText: (String) -> Unit, prompt: String, onSubmit: () -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    Row(modifier.fillMaxWidth().height(46.dp).glassIn(CircleShape).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Filled.Search, null, tint = w(0.6f), modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Text(prompt, fontSize = pt(17f), color = w(0.45f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(text, onText, singleLine = true, cursorBrush = SolidColor(CyanC),
                textStyle = TextStyle(color = Color.White, fontSize = pt(17f)),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); onSubmit() }),
                modifier = Modifier.fillMaxWidth())
        }
        if (text.isNotEmpty()) Icon(Icons.Filled.Cancel, null, tint = w(0.5f), modifier = Modifier.size(18.dp).tap { onText("") })
    }
}

/** 平台色点一排 */
@Composable
fun AggDots(platforms: List<String>, size: Float = 7f) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (p in platforms) Box(Modifier.size(size.dp).background(PlatformBrand.color(p), CircleShape))
    }
}

/** 本家已退出的歌：行上一行小字（iOS AggOfflineNote：「汽水未登录」/「改用QQ」/「汽水未登录，别家没有这首」）。 */
@Composable
fun OfflineNote(state: me.rrmm.yinduo.data.RowState) {
    val note = state.note ?: return
    val local = state is me.rrmm.yinduo.data.RowState.LocalOnly
    val c = if (state.isGrey) OrangeC else if (local) w(0.5f) else CyanC.copy(alpha = 0.85f)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(if (state.isGrey) Icons.Filled.PersonOff else if (local) Icons.Filled.ArrowCircleDown else Icons.Filled.SwapHoriz, null, tint = c, modifier = Modifier.size(13.dp))
        Text(note, fontSize = pt(11f), fontWeight = FontWeight.Medium, color = c, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** iOS AggSearchSongRow：序号(可选) + 封面 46 + 歌名/歌手·专辑 + 右侧音质/色点；padding v6 */
@Composable
fun AggSongRow(song: Song, index: Int?, playing: Boolean, platforms: List<String> = emptyList(), showDots: Boolean = false,
               tier: Int = song.maxTier, tierPlatform: String? = null, onTap: () -> Unit) {
    val off = me.rrmm.yinduo.player.Offline.state(song)
    androidx.compose.runtime.LaunchedEffect(song.key, me.rrmm.yinduo.player.Offline.gen) { me.rrmm.yinduo.player.Offline.resolve(song) }
    val menu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    Row(Modifier.fillMaxWidth().combinedClickable(androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null,
            onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu.value = true }, onClick = onTap)
        .padding(vertical = 6.dp).graphicsLayer { alpha = if (off.isGrey) 0.4f else 1f }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SongRowMenu(song, menu.value) { menu.value = false }
        if (index != null) Text("${index + 1}", fontSize = pt(14f), fontWeight = FontWeight.ExtraBold,
            color = if (index < 3) OrangeC else w(0.45f), modifier = Modifier.width(22.dp))
        CoverThumb(song.cover, 46f, round = false, corner = 46f * 0.18f)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(song.name, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = if (playing) CyanC else Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (song.album.isEmpty()) song.artistText else "${song.artistText} · ${song.album}", fontSize = pt(12f),
                color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            OfflineNote(off)
            DownloadNoteLine(song)
        }
        DownloadBadge(song)
        if (playing) Icon(Icons.Filled.GraphicEq, null, tint = CyanC, modifier = Modifier.size(18.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            // iOS AggSearchQualityTag：「Hi-Res · 网易云」，无损及以上金色
            if (tier > 0) {
                val t = when (tier) { 3 -> "Hi-Res"; 2 -> "无损"; else -> "极高" }
                Text(if (showDots && platforms.size > 1 && tierPlatform != null) "$t · ${PlatformBrand.short(tierPlatform)}" else t,
                    fontSize = pt(9.5f), fontWeight = FontWeight.Bold, color = if (tier >= 2) Color(0xFFFFD60A) else w(0.85f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.border(0.8.dp, w(0.35f), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 2.dp))
            } else if (song.vip) Text("VIP", fontSize = pt(9f), fontWeight = FontWeight.Bold, color = Color(0xFFFFD60A),
                modifier = Modifier.border(0.6.dp, Color(0xFFFFD60A).copy(alpha = 0.6f), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp))
            if (showDots) AggDots(platforms)
        }
    }
}

/** iOS SongRow：序号 13 semibold 灰 → 封面 46 → 歌名 / 歌手 · 专辑 → 播放中 → 下载角标 → 平台色点。
 *  搜索结果和搜索页的榜单用 AggSongRow（橙色前三 + 音质小标），其余列表都用这个。 */
@Composable
fun ListSongRow(song: Song, index: Int?, playing: Boolean, onTap: () -> Unit) {
    val off = me.rrmm.yinduo.player.Offline.state(song)
    androidx.compose.runtime.LaunchedEffect(song.key, me.rrmm.yinduo.player.Offline.gen) { me.rrmm.yinduo.player.Offline.resolve(song) }
    val menu = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    Row(Modifier.fillMaxWidth().combinedClickable(androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null,
            onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu.value = true }, onClick = onTap)
        .padding(vertical = 6.dp).graphicsLayer { alpha = if (off.isGrey) 0.4f else 1f }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SongRowMenu(song, menu.value) { menu.value = false }
        if (index != null) Text("${index + 1}", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = w(0.45f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.width(22.dp))
        CoverThumb(song.cover, 46f, round = false, corner = 46f * 0.18f)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(song.name, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = if (playing) CyanC else Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (song.album.isEmpty()) song.artistText else "${song.artistText} · ${song.album}", fontSize = pt(12f),
                color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            OfflineNote(off)
            DownloadNoteLine(song)
        }
        if (playing) Icon(Icons.Filled.GraphicEq, null, tint = CyanC, modifier = Modifier.size(18.dp))
        DownloadBadge(song)
        Box(Modifier.size(7.dp).background(PlatformBrand.color(song.platform.tag), CircleShape))
    }
}

/** 胶囊小按钮（榜单切换、歌单墙筛选） */
@Composable
fun GlassChip(text: String, on: Boolean, tint: Color, dot: Color? = null, onTap: () -> Unit) {
    Row(Modifier.height(30.dp).glassIn(CircleShape, if (on) tint else null).tap(onTap).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (dot != null) Box(Modifier.size(7.dp).background(dot, CircleShape))
        Text(text, fontSize = pt(13f), fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold,
            color = if (on) Color.White else w(0.7f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

@Composable
fun Spinner() {
    Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
    }
}

@Composable
fun Footnote(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = pt(13f), color = w(0.55f), modifier = modifier)

/** iOS SettingsIcon：圆角方块（r = size*0.27）tint 0.95→0.72 竖渐变 + 白色符号 size*0.5 */
@Composable
fun SettingsIcon(icon: ImageVector, tint: Color, size: Float = 30f) {
    Box(Modifier.size(size.dp).background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.95f), tint.copy(alpha = 0.72f))),
        RoundedCornerShape((size * 0.27f).dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size((size * 0.55f).dp))
    }
}

/** iOS 设置行 cell：图标 + 标题(15.5 semibold)/副标题 + 值 + 角标 + chevron；padding h15，minHeight 60 */
@Composable
fun SettingsCell(icon: ImageVector, tint: Color, title: String, sub: String = "", value: String? = null, badge: Int = 0, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).tap(onTap).padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsIcon(icon, tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = pt(15.5f), fontWeight = FontWeight.SemiBold, color = Color.White)
            if (sub.isNotEmpty()) Text(sub, fontSize = pt(12f), color = w(0.5f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (value != null) Text(value, fontSize = pt(13f), color = w(0.45f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (badge > 0) Box(Modifier.heightIn(min = 18.dp).background(Color.Red, CircleShape).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
            Text("$badge", fontSize = pt(11f), fontWeight = FontWeight.Bold, color = Color.White)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = w(0.3f), modifier = Modifier.size(16.dp))
    }
}

@Composable
fun GlassDivider(start: Float = 60f) =
    Box(Modifier.fillMaxWidth().padding(start = start.dp).height(0.5.dp).background(w(0.08f)))
