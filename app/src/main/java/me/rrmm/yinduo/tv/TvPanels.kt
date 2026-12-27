package me.rrmm.yinduo.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.data.SourceTier
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.player.FxState
import me.rrmm.yinduo.player.PlayMode
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.player.QishuiTuner
import me.rrmm.yinduo.pond.PondBeat
import me.rrmm.yinduo.pond.PondCatalog
import me.rrmm.yinduo.pond.PondSfx
import me.rrmm.yinduo.ui.AppViewModel
import me.rrmm.yinduo.ui2.AggState
import me.rrmm.yinduo.ui2.CoverThumb
import me.rrmm.yinduo.ui2.CyanC
import me.rrmm.yinduo.ui2.LiveSettings
import me.rrmm.yinduo.ui2.LyricFont
import me.rrmm.yinduo.ui2.LyricPlace
import me.rrmm.yinduo.ui2.PlatformBrand
import me.rrmm.yinduo.ui2.YDPrefs
import me.rrmm.yinduo.ui2.pt
import me.rrmm.yinduo.ui2.w

/** 在电视界面里：手机那套 tap 小控件（登录面板等）选中时也画亮边。 */
val LocalTv = staticCompositionLocalOf { false }

/** 现在选中的是谁。可选项自己登记、消失时自己注销；空着就由 KeepFocus 补一个。 */
internal object TvFocus { var holder by mutableStateOf<Any?>(null) }

internal fun Modifier.tvTrack(onChange: (Boolean) -> Unit = {}): Modifier = composed {
    val me = remember { Any() }
    DisposableEffect(Unit) { onDispose { if (TvFocus.holder === me) TvFocus.holder = null } }
    onFocusChanged {
        if (it.isFocused) TvFocus.holder = me else if (TvFocus.holder === me) TvFocus.holder = null
        onChange(it.isFocused)
    }
}

/** 选中亮边。要放在 clickable 前面。 */
internal fun Modifier.tvRing(): Modifier = composed {
    var on by remember { mutableStateOf(false) }
    tvTrack { on = it }.drawWithContent {
        drawContent()
        if (on) { val s = 3.dp.toPx(); drawRoundRect(Color.White, Offset(-s, -s), Size(size.width + s * 2, size.height + s * 2), CornerRadius(10.dp.toPx()), Stroke(s)) }
    }
}

/** 遥控器能选中的一块：选中时放大加亮边。 */
@Composable
internal fun TvItem(name: String, modifier: Modifier = Modifier, focus: FocusRequester? = null, corner: Dp = 14.dp, fill: Color = w(0.08f), grow: Float = 1.03f,
                    onFocus: () -> Unit = {}, onClick: () -> Unit, content: @Composable BoxScope.(Boolean) -> Unit) {
    var on by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(corner)
    Box(modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
        .tvTrack { on = it; if (it) onFocus() }
        .graphicsLayer { val s = if (on) grow else 1f; scaleX = s; scaleY = s }
        .background(fill, shape).border(if (on) 3.dp else 1.dp, if (on) Color.White else w(0.12f), shape)
        .clickable(remember { MutableInteractionSource() }, null, onClick = onClick)
        .semantics { contentDescription = name + if (on) "_on" else "" }) { content(on) }
}

/** 没有选中项时（刚打开、换页、列表换了内容）补一个，免得遥控器按了没反应。先试第一个，迟迟接不住再轮后面的。 */
@Composable
internal fun KeepFocus(vararg targets: FocusRequester) {
    val now by rememberUpdatedState(targets)
    val lost = TvFocus.holder == null
    LaunchedEffect(lost) {
        if (!lost) return@LaunchedEffect
        delay(60)
        var n = 0
        while (true) { val t = now[if (n < 5) 0 else n % now.size]; runCatching { t.requestFocus() }; n++; delay(120) }
    }
}

enum class TvMenuPage { MAIN, FX, SOURCE, LOOK }

/** 当前歌的菜单（右侧面板）：收藏、音效、换平台、播放模式。 */
@Composable
internal fun TvMenu(vm: AppViewModel, agg: AggState, ui: PlayerUi, page: TvMenuPage, open: (TvMenuPage) -> Unit, onLike: () -> Unit, onMode: () -> Unit, inPond: Boolean?, onPond: () -> Unit) {
    val ctx = LocalContext.current
    val first = remember { FocusRequester() }
    val fx by FxState.ui.collectAsState()
    KeepFocus(first)
    // 从音效 / 换平台退回来，停在刚才进去的那一项
    var from by remember { mutableStateOf(TvMenuPage.MAIN) }
    LaunchedEffect(page) { if (page != TvMenuPage.MAIN) from = page }
    val look = if (inPond != null) "歌词和鱼池" else "歌词"
    fun at(p: TvMenuPage) = if (from == p) first else null
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (page == TvMenuPage.LOOK) 0.1f else 0.5f))) {   // 调外观时要看得见效果
        Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(380.dp).background(Color(0xF216181D)).padding(horizontal = 28.dp, vertical = 30.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CoverThumb(ui.current?.cover, 56f, round = false, corner = 8f)
                Column {
                    Text(ui.current?.name.orEmpty(), fontSize = pt(20f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(ui.current?.artistText.orEmpty(), fontSize = pt(14f), color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(when (page) { TvMenuPage.MAIN -> "这首歌"; TvMenuPage.FX -> "音效"; TvMenuPage.SOURCE -> "换平台"; TvMenuPage.LOOK -> look },
                fontSize = pt(15f), color = w(0.5f), modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
            when (page) {
                TvMenuPage.MAIN -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MenuRow("tvMenu.like", if (ui.liked) "取消收藏" else "收藏", if (ui.liked) "已收藏" else "", at(TvMenuPage.MAIN), onClick = onLike)
                    MenuRow("tvMenu.fx", "音效", fx.preset?.title ?: "没开", at(TvMenuPage.FX)) { open(TvMenuPage.FX) }
                    MenuRow("tvMenu.source", "换平台", PlatformBrand.short((ui.usingPlatform ?: ui.current?.platform)?.tag.orEmpty()), at(TvMenuPage.SOURCE)) { open(TvMenuPage.SOURCE) }
                    MenuRow("tvMenu.mode", "播放模式", ui.playMode.title, onClick = onMode)
                    if (inPond != null) MenuRow("tvMenu.pond", if (inPond) "切到听歌模式" else "切到鱼池", "", onClick = onPond)
                    MenuRow("tvMenu.look", look, LiveSettings.font.title, at(TvMenuPage.LOOK)) { open(TvMenuPage.LOOK) }
                }
                TvMenuPage.FX -> {
                    val list = fx.catalog?.visible.orEmpty()
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 6.dp)) {
                        item { MenuRow("tvFx.off", "原声", if (fx.key.isEmpty()) "正在用" else "", first) { if (fx.key.isNotEmpty()) FxState.select(ctx, fx.key) } }
                        itemsIndexed(list) { _, p -> MenuRow("tvFx.${p.key}", p.title, if (fx.key == p.key) "正在用" else p.subtitle) { if (fx.key != p.key) FxState.select(ctx, p.key) } }
                        if (!QishuiTuner.available || list.isEmpty()) item {
                            Text(if (!QishuiTuner.available) "这台电视用不了汽水音效" else if (!vm.repo.qishui.isLoggedIn) "登录汽水音乐后可用" else "正在读取汽水音效…", fontSize = pt(15f), color = w(0.6f))
                        }
                    }
                }
                TvMenuPage.SOURCE -> TvSource(vm, agg, ui, first)
                TvMenuPage.LOOK -> TvLook(first, inPond != null)
            }
        }
    }
}

@Composable
private fun TvSource(vm: AppViewModel, agg: AggState, ui: PlayerUi, first: FocusRequester) {
    val song = ui.current ?: return
    val rows = remember(song.key) { mutableStateMapOf<Platform, MusicRepository.SourceVersion>() }
    val ps = remember(song.key, agg.platforms) { (listOf(song.platform).filter { vm.repo.isLoggedIn(it) } + agg.platforms.mapNotNull { Platform.fromTag(it) }).distinct() }
    LaunchedEffect(song.key, ps) { for (p in ps) if (rows[p] == null) launch { rows[p] = vm.repo.probeSource(song, p) } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 6.dp)) {
        item { MenuRow("tvSource.auto", "自动选择", if (!ui.manualSource) "正在用" else "", first) { if (ui.manualSource) vm.player.restoreAuto() } }
        itemsIndexed(ps) { _, p ->
            val v = rows[p]; val using = (ui.usingPlatform ?: song.platform) == p
            MenuRow("tvSource.${p.tag}", PlatformBrand.name(p.tag), when {
                v == null -> "正在查…"
                !v.playable -> v.reason ?: "放不了"
                using -> SourceTier.label(v.tier) + " · 正在用"
                else -> SourceTier.label(v.tier)
            }) { if (v?.playable == true && !using) vm.player.switchSource(p) }
        }
    }
}

/** 歌词和鱼池的外观：键名、选项同手机设置页，改了立刻生效。 */
@Composable
private fun TvLook(first: FocusRequester, pond: Boolean) {
    val ctx = LocalContext.current
    val s = LiveSettings
    val catalog = remember { PondCatalog.load(ctx) }
    val fish = s.fish?.split(',')?.filter { it.isNotEmpty() } ?: catalog.theme("pebbles")?.defaultFish.orEmpty()
    @Composable fun head(t: String) = Text(t, fontSize = pt(14f), color = w(0.5f), modifier = Modifier.padding(top = 8.dp, start = 4.dp))
    @Composable fun pick(name: String, title: String, on: Boolean, k: String, v: String, focus: FocusRequester? = null, face: FontFamily? = null) =
        MenuRow("tvLook.$name", title, if (on) "正在用" else "", focus, face) { YDPrefs.setStr(ctx, k, v) }
    @Composable fun flip(name: String, title: String, on: Boolean, k: String) =
        MenuRow("tvLook.$name", title, if (on) "开" else "关") { YDPrefs.setBool(ctx, k, !on) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 6.dp)) {
        item { head("歌词字体") }
        itemsIndexed(LyricFont.entries) { i, f ->
            pick("font.${f.name}", f.title, s.font == f, LiveSettings.FONT, f.id, if (i == 0) first else null, remember(f) { FontFamily(f.face(ctx)) })
        }
        item { flip("trans", "显示翻译", s.trans, YDPrefs.TRANS) }
        if (!pond) return@LazyColumn
        item { head("鱼池歌词") }
        itemsIndexed(LyricPlace.entries) { _, p -> pick("place.${p.raw}", p.title, s.place == p, LiveSettings.PLACE, p.raw) }
        item { MenuRow("tvLook.mist", "歌词背景", if (s.mist) "开" else "关") { YDPrefs.setStr(ctx, LiveSettings.BACKING, if (s.mist) "none" else "mist") } }
        item { head("池底") }
        itemsIndexed(catalog.themes) { _, t -> pick("theme.${t.id}", t.name, s.theme.ifEmpty { "pebbles" } == t.id, YDPrefs.THEME, t.id) }
        item { flip("cover", "水底封面", s.cover, YDPrefs.COVER) }
        item { flip("sfx", "水声", s.sfx, PondSfx.KEY) }
        item { flip("beat", "跟着音乐起波纹", s.beat, PondBeat.KEY) }
        item { head("池中的鱼") }
        itemsIndexed(catalog.fish) { _, f ->
            val on = f.id in fish
            MenuRow("tvLook.fish.${f.id}", f.name, if (on) "开" else "关") { YDPrefs.setStr(ctx, YDPrefs.FISH, (if (on) fish - f.id else fish + f.id).joinToString(",")) }
        }
    }
}

@Composable
private fun MenuRow(name: String, title: String, note: String, focus: FocusRequester? = null, face: FontFamily? = null, onClick: () -> Unit) {
    TvItem(name, Modifier.fillMaxWidth().height(54.dp), focus, onClick = onClick) {
        Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, fontSize = pt(18f), fontWeight = if (face == null) FontWeight.SemiBold else null, fontFamily = face, color = Color.White, maxLines = 1)
            Text(note, fontSize = pt(14f), color = if (note.endsWith("正在用")) CyanC else w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
        }
    }
}

/** 退出确认：默认停在「继续听」，连按返回不会误退。 */
@Composable
internal fun TvExit(stay: () -> Unit, quit: () -> Unit) {
    val first = remember { FocusRequester() }
    KeepFocus(first)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.65f)), Alignment.Center) {
        Column(Modifier.background(Color(0xFF1C1E24), RoundedCornerShape(24.dp)).padding(36.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("要退出音多吗？", fontSize = pt(26f), fontWeight = FontWeight.Bold, color = Color.White)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                for ((i, t) in listOf("继续听", "停止播放并退出").withIndex())
                    TvItem("tvExit.$i", Modifier.size(200.dp, 54.dp), if (i == 0) first else null, onClick = if (i == 0) stay else quit) {
                        Text(t, fontSize = pt(18f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.align(Alignment.Center))
                    }
            }
        }
    }
}

internal fun PlayMode.following(): PlayMode = when (this) { PlayMode.ORDER -> PlayMode.SHUFFLE; PlayMode.SHUFFLE -> PlayMode.REPEAT_ONE; PlayMode.REPEAT_ONE -> PlayMode.ORDER }
