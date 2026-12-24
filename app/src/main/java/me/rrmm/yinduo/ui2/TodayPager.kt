package me.rrmm.yinduo.ui2

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerController
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.qishui.QishuiApi
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 一张「今天」卡（iOS TodayPager.Item）。source = 播放时的队列名，用来判断「正在放这张」。 */
class TodayCard(
    val id: String, val title: String, val caption: String, val cover: String?, val icon: ImageVector, val tint: Color,
    val source: String, val songs: List<Song> = emptyList(), val play: suspend () -> Unit,
)

/** 卡片预取（iOS TodayPreview）：推荐流 / 听歌模式 / 推荐歌单先拉头一批歌，封面和横排才有东西看。30 分钟内不重拉。 */
class TodayPreview(private val repo: MusicRepository, private val shelves: TodayShelves) {
    val songs = mutableStateMapOf<String, List<Song>>()
    private val at = HashMap<String, Long>()

    suspend fun warm(qishui: Boolean, modes: List<QishuiApi.Scene>, lists: List<TodayList>) {
        val jobs = ArrayList<Pair<String, suspend () -> List<Song>>>()
        if (qishui) for (s in listOf(QishuiApi.DEFAULT_SCENE) + modes)
            jobs += (if (s.id == QishuiApi.DEFAULT_SCENE.id) "fusion" else "mode-${s.id}") to { repo.qishui.nextFeed(repo.qishui.feedState(s), emptySet()).first }
        for (l in lists) jobs += "list-${l.key}" to { shelves.songs(l) }
        val now = System.currentTimeMillis()
        // 一次 3 个，别一下子把十几个请求砸给平台
        for (chunk in jobs.filter { now - (at[it.first] ?: 0) > 1_800_000 || songs[it.first].isNullOrEmpty() }.chunked(3)) coroutineScope {
            chunk.map { (k, run) -> async {
                val got = try { run() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
                if (got.isNotEmpty()) { songs[k] = got; at[k] = System.currentTimeMillis() }
            } }.forEach { it.await() }
        }
    }
}

private fun isCurrent(c: TodayCard, ui: PlayerUi): Boolean {
    if (ui.queue.isEmpty()) return false
    if (c.id == "now") return true
    ui.feedScene?.let { return c.id == if (it.id == QishuiApi.DEFAULT_SCENE.id) "fusion" else "mode-${it.id}" }
    return ui.sourceName == c.source
}

/** 全部卡片：融合推荐 → 融合日推 → 热歌合榜 → 听歌模式 → 推荐歌单；在放的不在里面就最前面补一张「正在播放」。 */
@Composable
fun rememberTodayCards(on: Boolean, player: PlayerController, repo: MusicRepository, today: TodayState, shelves: TodayShelves, explore: ExploreState,
                       ps: List<String>, ui: PlayerUi, onLogin: () -> Unit): List<TodayCard> {
    val preview = remember { TodayPreview(repo, shelves) }
    val login by rememberUpdatedState(onLogin)
    val base by remember(on, ps) { derivedStateOf {
        if (!on) return@derivedStateOf emptyList<TodayCard>()
        val r = ArrayList<TodayCard>(); val fusion = QishuiApi.DEFAULT_SCENE
        // 融合推荐、听歌模式是汽水推荐流，汽水没登录就不放这两类
        val qishui = "qishui" in ps
        if (qishui) { val pre = preview.songs["fusion"].orEmpty()
            r += TodayCard("fusion", "融合推荐", "汽水连续推歌", pre.firstOrNull()?.cover, Icons.Filled.AutoAwesome, TEAL, fusion.title, pre) { player.playFeed(fusion) } }
        today.merged.takeIf { it.isNotEmpty() }?.let { l ->
            r += TodayCard("daily", "融合日推", "${l.size} 首 · 各家每日推荐", l.first().cover, Icons.Filled.WbSunny, OrangeC, "融合日推", l) { player.playQueue(l, 0, "融合日推") } }
        explore.hot.map { it.song }.takeIf { it.isNotEmpty() }?.let { l ->
            r += TodayCard("hot", HOT_NAME, "去重后 ${l.size} 首", l.first().cover, Icons.Filled.LocalFireDepartment, RedC, HOT_NAME, l) { player.playQueue(l, 0, HOT_NAME) } }
        if (qishui) for (m in today.modes.take(8)) { val pre = preview.songs["mode-${m.id}"].orEmpty()
            r += TodayCard("mode-${m.id}", m.title, "听歌模式", pre.firstOrNull()?.cover, Icons.Filled.GraphicEq, MINT, m.title, pre) { player.playFeed(m) } }
        for (l in shelves.fusionPlaylists(ps).take(10)) { val pre = preview.songs["list-${l.key}"].orEmpty()
            r += TodayCard("list-${l.key}", l.name, l.desc?.takeIf { it.isNotBlank() } ?: "推荐歌单", pre.firstOrNull()?.cover ?: l.cover, Icons.Filled.Layers, INDIGO, l.name, pre) {
                val songs = pre.ifEmpty { try { shelves.songs(l) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() } }
                if (songs.isNotEmpty()) player.playQueue(songs, 0, l.name) else SongMenuCenter.say("「${l.name}」没拉到歌")
            } }
        r
    } }
    if (on) {
        // 卡片条一直在，不等打开「今天」页就把数据拉起来
        LaunchedEffect(ps) { shelves.sync(ps); explore.sync(ps); if (ps.isNotEmpty()) explore.loadHot() }
        val lists by remember(ps) { derivedStateOf { shelves.fusionPlaylists(ps).take(10) } }
        LaunchedEffect(ps, today.modes, lists.map { it.key }) { delay(800); preview.warm("qishui" in ps, today.modes.take(8), lists) }
    }
    if (!on) return emptyList()
    return remember(base, ui.feedScene, ui.sourceName, ui.current?.key, ui.queue.isEmpty()) {
        val r = ArrayList(base)
        if (ui.queue.isNotEmpty() && r.none { isCurrent(it, ui) }) {
            val name = ui.feedScene?.title ?: ui.sourceName
            r.add(0, TodayCard("now", name.ifEmpty { "正在播放" }, "正在播放", ui.current?.cover, Icons.Filled.MusicNote, PinkC, name) {})
        }
        if (r.isEmpty()) r += TodayCard("login", "登录音乐平台", "登录汽水 / QQ / 网易云 / 酷狗任一家，这里就有今天的推荐", null, Icons.Filled.PersonAdd, TEAL, "\u0000") { login() }
        r
    }
}

private val TEAL = Color(0xFF40C8E0); private val MINT = Color(0xFF63E6E2); private val INDIGO = Color(0xFF5E5CE6)

/**
 * 内屏横屏左边那个胶囊（iOS TodayPager）：一次一张卡，上下滑翻卡（只翻不放）；点封面 / 上滑拉条 = 铺开全部卡片，
 * 点横排里某首 = 从那首放起。玻璃由鱼池那层画，这里只画内容。openP 0 = 胶囊，1 = 铺开。
 */
@Composable
fun TodayPager(lay: DockLayout, cards: List<TodayCard>, player: PlayerController, ui: PlayerUi, openP: Animatable<Float, *>, alpha: Float, gripAlpha: Float, onLogin: () -> Unit) {
    if (cards.isEmpty()) return
    val scope = rememberCoroutineScope()
    val p = openP.value.coerceIn(0f, 1f)
    val h0 = lay.collapsedH; val openH = lay.stripOpenH(cards.size)
    val w = lay.stripW(p); val h = lay.stripH(cards.size, p)
    // 停在哪张：记 id，不记第几张；数据陆续到、最前面插卡都不会跳到别的卡
    var curID by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val at = cards.indexOfFirst { it.id == curID }.takeIf { it >= 0 } ?: cards.indexOfFirst { isCurrent(it, ui) }.coerceAtLeast(0)
    val pos = remember { Animatable(at.toFloat()) }
    var moving by remember { mutableStateOf(false) }
    LaunchedEffect(at, moving) { if (!moving) pos.snapTo(at.toFloat()) }
    val nowCards by rememberUpdatedState(cards); val nowAt by rememberUpdatedState(at); val nowUi by rememberUpdatedState(ui)
    val login by rememberUpdatedState(onLogin)
    fun setOpen(on: Boolean) { scope.launch { openP.animateTo(if (on) 1f else 0f, spring(0.86f, 224f)) } }
    fun tap(c: TodayCard) {
        if (c.id == "login") { login(); return }
        if (isCurrent(c, nowUi)) return
        busy = c.id
        scope.launch { try { c.play() } finally { busy = null } }
    }
    fun pick(c: TodayCard, i: Int) {
        if (isCurrent(c, nowUi)) { player.jump(i); return }
        // 推荐流的横排只是预览：点哪首都起这条流，才能一直往下推
        if (c.id == "fusion" || c.id.startsWith("mode-")) tap(c) else player.playQueue(c.songs, i, c.source)
    }
    Box(Modifier.offset(lay.left.dp, (lay.bottom - h).dp).size(w.dp, h.dp).alpha(alpha)) {
        Column(Modifier.fillMaxSize().clip(RoundedCornerShape(min(lay.cornerR, h / 2).dp)).tourTarget(TourStop.PAGER)
            .semantics { contentDescription = "今天卡片" }, verticalArrangement = Arrangement.Bottom) {
            // 铺开的全部卡片按最终尺寸排好，拉的过程只露一截
            if (p > 0.01f) Box(Modifier.fillMaxWidth().weight(1f).alpha(min(1f, p * 1.6f)).clipToBounds()
                .wrapContentSize(Alignment.TopStart, unbounded = true).size(lay.fullW.dp, (openH - h0).dp)) {
                CardGrid(cards, at, lay.stripColumns, ui) { c -> curID = c.id; setOpen(false); tap(c) }
            }
            Box(Modifier.fillMaxWidth().height(h0.dp).clipToBounds().pointerInput(Unit) {
                var dy = 0f; val vt = VelocityTracker()
                fun settle(projected: Float) {
                    val i = nowAt
                    val next = if (projected < -h0 * 0.4f) min(nowCards.lastIndex, i + 1) else if (projected > h0 * 0.4f) max(0, i - 1) else i
                    curID = nowCards[next].id
                    scope.launch { try { pos.animateTo(next.toFloat(), spring(0.86f, 305f)) } finally { moving = false } }
                }
                detectVerticalDragGestures(
                    onDragStart = { dy = 0f; vt.resetTracking(); moving = true },
                    onDragEnd = { settle(dy + vt.calculateVelocity().y / density * 0.2f) }, onDragCancel = { settle(0f) },
                ) { c, d ->
                    c.consume(); vt.addPosition(c.uptimeMillis, c.position); dy += d / density
                    val i = nowAt; val edge = (dy > 0 && i == 0) || (dy < 0 && i >= nowCards.lastIndex)
                    val shown = if (edge) dy * 0.25f else dy.coerceIn(-h0, h0)
                    scope.launch { pos.snapTo(i - shown / h0) }
                }
            }) {
                for ((k, c) in cards.withIndex()) if (abs(k - pos.value) < 1f) key(c.id) {
                    Box(Modifier.offset(y = ((k - pos.value) * h0).dp).alpha(if (k == at) 1f else 0.6f)) {
                        CardRow(c, w, h0, ui, busy == c.id, onCover = { if (c.id == "login") login() else setOpen(openP.targetValue < 0.5f) },
                            onRow = { if (c.id == "login") login() }, onSong = { pick(c, it) }, onPlay = { curID = c.id; setOpen(false); tap(c) })
                    }
                }
                if (cards.size > 1) Text("${at + 1}/${cards.size}", fontSize = pt(10f), fontWeight = FontWeight.SemiBold, color = w(0.5f),
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = (min(lay.cornerR, h0 / 2) * 0.35f + 4).dp))
            }
        }
        // 上沿拉条：整条宽都能拉，往上 = 铺开，往下 = 压回
        val span = max(1f, openH - h0); val nowSpan by rememberUpdatedState(span)
        Box(Modifier.zIndex(1f).offset(y = (-20).dp).fillMaxWidth().height(22.dp)
            .semantics { contentDescription = if (p > 0.5f) "收起全部卡片" else "展开全部卡片" }
            .pointerInput(Unit) {
                var dy = 0f; var from = 0f; val vt = VelocityTracker()
                detectVerticalDragGestures(onDragStart = { dy = 0f; from = openP.value; vt.resetTracking() },
                    onDragEnd = { setOpen(from - (dy + vt.calculateVelocity().y / density * 0.2f) / nowSpan > 0.5f) }, onDragCancel = { setOpen(from > 0.5f) }) { c, d ->
                    // 拉条自己跟着上沿走，位移要把它挪动的那截补回来
                    c.consume(); dy += d / density
                    vt.addPosition(c.uptimeMillis, androidx.compose.ui.geometry.Offset(0f, dy * density))
                    scope.launch { openP.snapTo((from - dy / nowSpan).coerceIn(0f, 1f)) }
                }
            }, contentAlignment = Alignment.Center) {
            if (p <= 0.5f) GripBar(Modifier.alpha(gripAlpha))
        }
    }
}

/** 玻璃拉条（iOS GlassGrip，52×10）。 */
@Composable
private fun GripBar(modifier: Modifier) = Box(modifier.size(52.dp, 10.dp)
    .background(Brush.verticalGradient(listOf(w(0.30f), w(0.12f))), CircleShape).border(0.6.dp, w(0.35f), CircleShape))

@Composable
private fun CardIcon(c: TodayCard, side: Float, iconSize: Float, cover: String?, busy: Boolean = false) {
    Box(Modifier.size(side.dp).clip(CircleShape).background(c.tint.copy(alpha = 0.25f)), Alignment.Center) {
        if (cover != null) CoverThumb(cover, side) else Icon(c.icon, null, tint = c.tint, modifier = Modifier.size(iconSize.dp))
        if (busy) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)), Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), Color.White, strokeWidth = 2.dp) }
    }
}

/** 一张卡：左封面 + 标题 / 状态，右边横排几首（在放的那张 = 接下来几首）。 */
@Composable
private fun CardRow(c: TodayCard, width: Float, h: Float, ui: PlayerUi, busy: Boolean, onCover: () -> Unit, onRow: () -> Unit, onSong: (Int) -> Unit, onPlay: () -> Unit) {
    val cur = isCurrent(c, ui); val side = h - 16
    val peek = if (cur) ui.queue.drop(ui.index + 1).take(5).mapIndexed { i, s -> ui.index + 1 + i to s } else c.songs.take(5).mapIndexed { i, s -> i to s }
    val cover by rememberUpdatedState(onCover)
    // 有横排就跟它对半分（120…220），没有就整行给标题
    val rest = width - 8 - 56 - side - 12
    val titleW = if (peek.isEmpty()) rest else ((rest - 25) / 2).coerceIn(120f, 220f)
    Row(Modifier.size(width.dp, h.dp).tap(onRow).padding(start = 8.dp, end = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.semantics { contentDescription = "今天卡片封面" }.pointerInput(Unit) { detectTapGestures { cover() } }) {
            CardIcon(c, side, 26f, if (cur) ui.current?.cover ?: c.cover else c.cover, busy)
        }
        Column(Modifier.width(max(0f, titleW).dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(c.icon, null, tint = c.tint, modifier = Modifier.size(13.dp))
                Text(c.title, fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (cur) PlayingBars(ui.playing, Modifier.size(12.dp, 10.dp))
                Text(if (cur) ui.current?.let { "${it.name} · ${it.artistText}" } ?: "正在播放" else c.caption, fontSize = pt(12f),
                    color = w(if (cur) 0.9f else 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (peek.isNotEmpty()) {
            Box(Modifier.size(1.dp, (side * 0.6f).dp).background(w(0.15f)))
            val room = rest - titleW - 25
            Row(Modifier.weight(1f).clipToBounds().wrapContentWidth(Alignment.Start, unbounded = true), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (cur) "接下来" else "歌单里", fontSize = pt(10f), fontWeight = FontWeight.SemiBold, color = w(0.45f), maxLines = 1, softWrap = false)
                for ((i, s) in peek.take(max(1, ((room - 40) / 166).toInt()))) key(i, s.key) {
                    var menu by remember { mutableStateOf(false) }
                    val go by rememberUpdatedState { onSong(i) }
                    Box {
                        Row(Modifier.semantics { contentDescription = "今天卡片歌曲" }.pointerInput(Unit) { detectTapGestures(onLongPress = { menu = true }, onTap = { go() }) },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            CoverThumb(s.cover, 36f, round = false, corner = 8f)
                            Column(Modifier.width(113.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(s.name, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(s.artistText, fontSize = pt(10f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        DropdownMenu(menu, { menu = false }) { DropdownMenuItem(text = { Text("播放这张", fontSize = pt(15f)) }, onClick = { menu = false; onPlay() }) }
                    }
                }
            }
        }
    }
}

/** 铺开后的全部卡片：点哪张放哪张、胶囊收回；在放的那张不重放。 */
@Composable
private fun CardGrid(cards: List<TodayCard>, at: Int, columns: Int, ui: PlayerUi, onPick: (TodayCard) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("今天", fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White)
            Text("${cards.size} 张", fontSize = pt(12f), color = w(0.5f))
        }
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(cards, key = { _, c -> c.id }) { k, c ->
                val cur = isCurrent(c, ui)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(w(if (k == at) 0.16f else 0.06f)).tap { onPick(c) }.padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CardIcon(c, 44f, 19f, if (cur) ui.current?.cover ?: c.cover else c.cover)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(c.title, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (cur) PlayingBars(ui.playing, Modifier.size(10.dp, 8.dp))
                            Text(if (cur) "正在播放" else c.caption, fontSize = pt(11f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
