package me.rrmm.yinduo.ui2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.AggMerge
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Comment
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Song
import androidx.compose.material.icons.filled.Bedtime
import me.rrmm.yinduo.player.OffTimer
import me.rrmm.yinduo.player.PlayMode
import me.rrmm.yinduo.player.SleepTimerChoice
import me.rrmm.yinduo.player.PlayerController
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.ui.AppViewModel
import kotlin.math.max
import kotlin.math.roundToInt

private val CyanM = Color(0xFF64D2FF)
private val CardFill = Color(0xF21C1C1E)

/** iOS SongMenuCenter：菜单 / 提示条 / 评论页 / 待播清单页的开关，全 App 一份。 */
object SongMenuCenter {
    var song by mutableStateOf<Song?>(null); private set
    var fromDock by mutableStateOf(false); private set
    var toast by mutableStateOf<String?>(null); private set
    var toastToken by mutableIntStateOf(0); private set
    var commentsOpen by mutableStateOf(false)
    var queueOpen by mutableStateOf(false)
    var pendingArtist by mutableStateOf<AggState.AggArtist?>(null)
    var pendingAlbum by mutableStateOf<AggMerge.Collected<MusicRepository.AlbumItem>?>(null)
    var routeTab: PanelTab? = null
    var routeToken by mutableIntStateOf(0); private set
    var player: PlayerController? = null

    /** 打开时直接停在下载页（长按胶囊的下载键）。 */
    var downloadPage by mutableStateOf(false); private set
    fun present(s: Song, fromDock: Boolean = false, download: Boolean = false) { this.fromDock = fromDock; downloadPage = download; song = s }
    private val scope = kotlinx.coroutines.MainScope()

    /** 下载一首：正在放的这首已经整首在本地就直接存进下载，不重下；其余（或存不进的）照常联网下载（iOS SongMenuCenter.download）。 */
    fun download(s: Song, quiet: Boolean = false) {
        val dl = me.rrmm.yinduo.player.Downloads
        if (dl.isDownloaded(s)) { if (!quiet) say("已下载，在「我的 › 已下载」里"); return }
        if (dl.isPending(s)) { if (!quiet) say("正在下载，到「我的 › 已下载」看进度"); return }
        val playing = player?.loadedAudio(s)
        scope.launch {
            if (playing != null && dl.adoptPlaying(s, playing)) {
                if (!quiet) say("已下载（用正在放的这份，不重新下载）")
                return@launch
            }
            dl.enqueue(listOf(s), null, null, dl.quality)
            if (!quiet) say("开始下载（${dl.qualityName(dl.quality)}）")
        }
    }
    fun dismiss() { song = null }
    /** 屏幕下方的提示条，2.4 秒收（计时在 YinDuoRoot）。 */
    fun say(text: String) { toast = text; toastToken++; android.util.Log.i("YinDuo", "提示条 $text") }
    fun clearToast() { toast = null }
    fun open(tab: PanelTab) { routeTab = tab; routeToken++; dismiss() }
}

/** iOS NowCapsule.short：1.2w / 12w / 1.2亿 */
internal fun shortCount(n: Int): String = when {
    n >= 100_000_000 -> "%.1f亿".format(n / 1e8)
    n >= 10_000 -> (if (n >= 100_000) "%.0fw" else "%.1fw").format(n / 1e4)
    else -> "$n"
}

/** iOS CapsuleActions.cap：胶囊上的数字封顶 99w+ */
internal fun capCount(n: Int): String = if (n <= 0) "" else if (n >= 1_000_000) "99w+" else shortCount(n)

/** 盖在面板上的整页：吃掉落空的点按，不漏到下面那页。 */
internal fun Modifier.swallowTaps() = pointerInput(Unit) { detectTapGestures { } }

/** 列表行长按（iOS SongRowMenu：系统菜单里「下一首播放」+「加入歌单 / 歌手 / 专辑…」）。 */
@Composable
fun SongRowMenu(song: Song, open: Boolean, close: () -> Unit) {
    if (!open) return
    val player = SongMenuCenter.player
    val isCurrent = player?.ui?.value?.current?.key == song.key
    DropdownMenu(true, close) {
        DropdownMenuItem(text = { Text("下一首播放", fontSize = pt(15f)) }, enabled = !isCurrent,
            leadingIcon = { Icon(Icons.Filled.SkipNext, null, modifier = Modifier.size(20.dp)) },
            onClick = { close(); player?.let { SongMenuCenter.say(it.playNext(song)) } })
        DropdownMenuItem(text = { Text("加入歌单 / 歌手 / 专辑…", fontSize = pt(15f)) },
            leadingIcon = { Icon(Icons.Filled.MoreHoriz, null, modifier = Modifier.size(20.dp)) },
            onClick = { close(); SongMenuCenter.present(song) })
        // iOS DownloadMenuItems：已下载 → 删除下载；下载中 → 灰；否则 下载（音质）
        val dl = me.rrmm.yinduo.player.Downloads
        when {
            dl.isDownloaded(song) -> DropdownMenuItem(text = { Text("删除下载", fontSize = pt(15f), color = Color(0xFFFF453A)) },
                leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = Color(0xFFFF453A), modifier = Modifier.size(20.dp)) },
                onClick = { close(); dl.delete(setOf(song.key)) })
            dl.isPending(song) -> DropdownMenuItem(text = { Text("下载中…", fontSize = pt(15f)) }, enabled = false,
                leadingIcon = { Icon(Icons.Filled.Downloading, null, modifier = Modifier.size(20.dp)) }, onClick = {})
            else -> DropdownMenuItem(text = { Text("下载（${dl.qualityName(dl.quality)}）", fontSize = pt(15f)) },
                leadingIcon = { Icon(Icons.Filled.ArrowCircleDown, null, modifier = Modifier.size(20.dp)) },
                onClick = { close(); dl.enqueue(listOf(song), null, null, dl.quality); SongMenuCenter.say("开始下载（${dl.qualityName(dl.quality)}）") })
        }
    }
}

// ------------------------------------------------------------------ 评论页（iOS CommentsPanel）

@Composable
fun CommentsPanel(repo: MusicRepository, song: Song, agg: AggState, back: () -> Unit) {
    // TAB = 已登录的各家 + 这首歌本身所属那家（有它自己的 id，不登录也读得到评论）
    val platforms = agg.order.filter { it in agg.platforms || it == song.platform.tag }
    var tab by remember { mutableStateOf(song.platform.tag) }
    var latest by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf<List<Comment>>(emptyList()) }
    var more by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("加载中…") }
    val counts = remember { mutableStateMapOf<String, Int>() }
    val scope = rememberCoroutineScope()

    suspend fun load(reset: Boolean) {
        val p = tab; val l = latest
        if (reset) { items = emptyList(); more = false; status = "加载中…" }
        try {
            val page = repo.comments(song, Platform.fromTag(p)!!, l, if (reset) 0 else items.size)
            if (p != tab || l != latest) return
            val seen = items.map { it.id }.toHashSet()
            items = items + page.items.filter { seen.add(it.id) }
            more = page.more && page.items.isNotEmpty()
            counts[p] = page.total
            if (items.isEmpty()) status = "还没有评论"
            android.util.Log.i("YinDuo", "评论 $p 最新=$l 本页=${page.items.size} 累计=${items.size} 总数=${page.total} 还有=${page.more}")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            if (p != tab || l != latest) return
            val why = e.message ?: "网络错误"
            status = if (why.contains("没有这首")) "${PlatformBrand.name(p)}没有这首" else "评论加载失败：$why"
            android.util.Log.i("YinDuo", "评论 $p 失败 $status")
        }
    }
    LaunchedEffect(tab, latest) { load(true) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.height(44.dp).tap(back).padding(end = 24.dp).semantics { contentDescription = "评论返回" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(20.dp))
                Text("评论", fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
                counts[tab]?.takeIf { it > 0 }?.let { Text(shortCount(it), fontSize = pt(13f), color = w(0.6f)) }
            }
            Spacer(Modifier.weight(1f))
            // 系统分段控件：热门 / 最新，宽 120
            Row(Modifier.width(120.dp).height(32.dp).background(w(0.12f), RoundedCornerShape(9.dp)).padding(2.dp)) {
                for ((title, v) in listOf("热门" to false, "最新" to true)) {
                    val on = latest == v
                    Box(Modifier.weight(1f).fillMaxSize().then(if (on) Modifier.background(w(0.28f), RoundedCornerShape(7.dp)) else Modifier)
                        .tap { latest = v }, contentAlignment = Alignment.Center) {
                        Text(title, fontSize = pt(13f), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = Color.White)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in platforms) {
                val on = tab == p
                Box(Modifier.height(30.dp).background(if (on) PlatformBrand.color(p).copy(alpha = 0.55f) else w(0.08f), CircleShape)
                    .tap { tab = p }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text(PlatformBrand.name(p).replace("音乐", ""), fontSize = pt(13f), fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        color = if (on) Color.White else w(0.6f))
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            if (items.isEmpty()) item {
                Text(status, fontSize = pt(14f), color = w(0.6f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 30.dp))
            }
            items(items, key = { it.id }) { c -> CommentRow(c) }
            if (more) item {
                Text("加载更多", fontSize = pt(17f), color = Color(0xFF0A84FF), textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().tap { scope.launch { load(false) } }.padding(vertical = 12.dp))
            }
        }
    }
}

private val dayFormat = java.text.SimpleDateFormat("yyyy年M月d日", java.util.Locale.CHINA)

@Composable
private fun CommentRow(c: Comment) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Gray.copy(alpha = 0.3f))) {
                if (!c.avatar.isNullOrEmpty()) AsyncImage(c.avatar, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.nickname, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = w(0.6f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (c.likeCount > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Filled.FavoriteBorder, null, tint = w(0.5f), modifier = Modifier.size(12.dp))
                        Text(shortCount(c.likeCount), fontSize = pt(11f), color = w(0.5f))
                    }
                }
                Text(c.content, fontSize = pt(15f), color = Color.White)
                if (c.timeMs > 0) Text(dayFormat.format(java.util.Date(c.timeMs)), fontSize = pt(11f), color = w(0.4f))
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = 62.dp).height(0.5.dp).background(w(0.08f)))
    }
}

// ------------------------------------------------------------------ 待播清单（iOS PlayQueueEntryRow / PlayQueuePage）

/** 设置 › 播放 里的入口行。 */
@Composable
fun QueueEntryRow(vm: AppViewModel) {
    val ui by vm.player.ui.collectAsState()
    val cur = ui.current
    val left = max(0, ui.queue.size - ui.index - 1)
    Row(Modifier.fillMaxWidth().heightIn(min = 66.dp).tap { SongMenuCenter.queueOpen = true }.padding(horizontal = 16.dp)
        .semantics { contentDescription = "playQueueEntry" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = CyanM, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("待播清单", fontSize = pt(17f), lineHeight = pt(22f), color = Color.White)
            Text(if (cur == null) "还没有在放的歌" else "正在放「${cur.name}」 · 后面还有 $left 首", fontSize = pt(12f), lineHeight = pt(16f), color = w(0.6f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(if (ui.queue.isNotEmpty()) "${ui.queue.size} 首" else "空", fontSize = pt(17f), color = w(0.6f))
        Icon(Icons.Filled.ChevronRight, null, tint = w(0.3f), modifier = Modifier.size(18.dp))
    }
}

@Composable
fun PlayQueuePanel(player: PlayerController, ui: PlayerUi, back: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val upcoming = max(0, ui.queue.size - ui.index - 1)
    val state = rememberLazyListState()
    val unique = remember(ui.queue) { ui.queue.map { it.key }.toSet().size == ui.queue.size }
    LaunchedEffect(Unit) { if (ui.index > 2) state.scrollToItem(ui.index - 2) }
    Column(Modifier.fillMaxSize()) {
        PushBackBar("待播清单", back)
        // 三个按钮加来源一行放不下：来源和首数单独一行，按钮在下面
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (ui.sourceName.isEmpty()) "当前队列" else "来自「${ui.sourceName}」", fontSize = pt(14f), fontWeight = FontWeight.SemiBold,
                    color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("共 ${ui.queue.size} 首 · 后面还有 $upcoming 首", fontSize = pt(12f), color = w(0.6f), maxLines = 1, softWrap = false)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QueuePill(if (editing) "完成" else "排序", if (editing) Icons.Filled.Check else Icons.Filled.SwapVert, if (editing) CyanM else null,
                ui.queue.size >= 2, "playQueueSort") { editing = !editing }
            @Suppress("UNUSED_VARIABLE") val dv = me.rrmm.yinduo.player.Downloads.version
            val todo = ui.queue.filter { !me.rrmm.yinduo.player.Downloads.isDownloaded(it) && !me.rrmm.yinduo.player.Downloads.isPending(it) }
            QueuePill(if (todo.isEmpty()) "已全下" else "全部下载", Icons.Outlined.ArrowCircleDown, null, todo.isNotEmpty(), "playQueueDownloadAll") {
                me.rrmm.yinduo.player.Downloads.enqueue(todo, null, null, me.rrmm.yinduo.player.Downloads.quality)
            }
            QueuePill("清空后面的", Icons.Filled.PlaylistRemove, null, upcoming > 0, "playQueueClear") { confirm = true }
            }
        }
        if (ui.queue.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = CyanM, modifier = Modifier.size(38.dp))
                Text("待播清单是空的", fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White)
                Text("去今天 / 搜索 / 歌手里点一首开始放，或者长按一首选「下一首播放」。", fontSize = pt(13f), color = w(0.6f), textAlign = TextAlign.Center)
            }
        } else LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state) {
            itemsIndexed(ui.queue, key = { i, s -> if (unique) s.key else "$i:${s.key}" }) { i, s ->
                QueueRow(i, s, ui, editing, onJump = { player.jump(it) }, onRemove = { player.removeFromQueue(it) },
                    onMove = { from, to ->
                        if (to in 0..ui.queue.size) {
                            val top = state.firstVisibleItemIndex; val off = state.firstVisibleItemScrollOffset
                            player.moveQueue(from, to)
                            state.requestScrollToItem(top, off)
                        }
                    })
            }
            item {
                val parts = buildList {
                    add("点右边箭头下载这首，顶上「全部下载」一次下完整个清单。")
                    add("点一首直接跳过去放；左滑删除（正在放的不能删）；点「排序」后拖右边把手调整顺序。")
                    add("在任何歌曲列表里长按一首 →「下一首播放」，它就排到正在放的这首后面。")
                    if (ui.feedScene != null) add("现在放的是推荐流，放到最后几首会自动往后续歌；「清空后面的」会停掉自动续。")
                }
                Text(parts.joinToString("\n"), fontSize = pt(13f), color = w(0.5f), modifier = Modifier.padding(horizontal = 16.dp).padding(top = 14.dp, bottom = 16.dp))
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("清空正在放的这首后面的 $upcoming 首？") },
        text = { Text(if (ui.feedScene != null) "推荐流也会停，放完这首不再自动续歌。" else "正在放的这首不受影响。") },
        confirmButton = { TextButton({ confirm = false; player.clearUpcoming() }) { Text("清空后面的", color = Color(0xFFFF453A)) } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
    )
}

@Composable
private fun QueuePill(title: String, icon: ImageVector, tint: Color?, enabled: Boolean, id: String, action: () -> Unit) {
    Row(Modifier.height(32.dp).alpha(if (enabled) 1f else 0.4f).glassIn(CircleShape, tint?.copy(alpha = 0.35f))
        .then(if (enabled) Modifier.tap(action) else Modifier).padding(horizontal = 10.dp).semantics { contentDescription = id },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(15.dp))
        Text(title, fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

@Composable
private fun QueueRow(i: Int, s: Song, ui: PlayerUi, editing: Boolean, onJump: (Int) -> Unit, onRemove: (Int) -> Unit, onMove: (Int, Int) -> Unit) {
    val current = i == ui.index
    val past = i < ui.index
    val idx by rememberUpdatedState(i)
    val move by rememberUpdatedState(onMove)
    val remove by rememberUpdatedState(onRemove)
    var dx by remember { mutableFloatStateOf(0f) }
    var lift by remember { mutableFloatStateOf(0f) }
    val off = me.rrmm.yinduo.player.Offline.state(s)
    val h = if (off.note == null) 52.dp else 86.dp
    val rowH = with(LocalDensity.current) { h.toPx() }
    val full = with(LocalDensity.current) { 96.dp.toPx() }
    Box(Modifier.fillMaxWidth().height(h).zIndex(if (lift != 0f) 1f else 0f).semantics { contentDescription = "playQueueRow.$i" }) {
        if (dx < 0f) Box(Modifier.fillMaxSize().background(Color(0xFFFF453A)), contentAlignment = Alignment.CenterEnd) {
            Text("删除", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(end = 22.dp))
        }
        Row(Modifier.fillMaxSize().offset { IntOffset(dx.roundToInt(), lift.roundToInt()) }
            .background(when { current -> Color(0xFF163A47); dx < 0f || lift != 0f -> Color(0xFF242426); else -> Color.Transparent })
            .then(if (!editing && !current) Modifier.pointerInput(Unit) {
                // 左滑删除：拉过 96 松手就删（iOS swipeActions allowsFullSwipe）
                detectHorizontalDragGestures(onDragEnd = { if (dx < -full) remove(idx); dx = 0f }, onDragCancel = { dx = 0f }) { c, d ->
                    c.consume(); dx = (dx + d).coerceAtMost(0f)
                }
            } else Modifier)
            .tap { if (!current) onJump(idx) }
            .alpha(if (off.isGrey && !current) 0.4f else 1f)
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                if (current) Icon(Icons.Filled.GraphicEq, null, tint = CyanM, modifier = Modifier.size(18.dp))
                else Text("${i + 1}", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = w(if (past) 0.3f else 0.5f))
            }
            Box(Modifier.alpha(if (past) 0.55f else 1f)) { CoverThumb(s.cover, 42f, round = false, corner = 42f * 0.18f) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(s.name, fontSize = pt(15f), fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (current) CyanM else w(if (past) 0.55f else 1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (current) "正在播放 · ${s.artistText}" else s.artistText, fontSize = pt(12f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                OfflineNote(off)
            }
            AggDots(listOf(s.platform.tag))
            if (!editing) {
                // iOS downloadIcon：行尾直接下载这首
                @Suppress("UNUSED_VARIABLE") val v = me.rrmm.yinduo.player.Downloads.version
                val done = me.rrmm.yinduo.player.Downloads.isDownloaded(s); val busy = me.rrmm.yinduo.player.Downloads.isPending(s)
                Box(Modifier.size(36.dp, 44.dp).tap { if (!done && !busy) me.rrmm.yinduo.player.Downloads.enqueue(listOf(s), null, null, me.rrmm.yinduo.player.Downloads.quality) },
                    contentAlignment = Alignment.Center) {
                    Icon(if (done) Icons.Filled.ArrowCircleDown else if (busy) Icons.Filled.Downloading else androidx.compose.material.icons.Icons.Outlined.ArrowCircleDown,
                        if (done) "已下载" else if (busy) "下载中" else "下载", tint = if (done) CyanM else w(if (busy) 0.5f else 0.8f), modifier = Modifier.size(22.dp))
                }
            }
            if (editing) Box(Modifier.size(40.dp, 44.dp).semantics { contentDescription = "playQueueHandle.$i" }.pointerInput(Unit) {
                // 拖把手：每越过一行就挪一格，正在放的那首跟着挪、不打断
                detectDragGestures(onDragEnd = { lift = 0f }, onDragCancel = { lift = 0f }) { c, d ->
                    c.consume(); lift += d.y
                    if (lift > rowH * 0.6f) { move(idx, idx + 2); lift -= rowH }
                    else if (lift < -rowH * 0.6f) { move(idx, idx - 1); lift += rowH }
                }
            }, contentAlignment = Alignment.Center) { Icon(Icons.Filled.DragHandle, null, tint = w(0.5f), modifier = Modifier.size(22.dp)) }
        }
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 52.dp).height(0.5.dp).background(w(0.08f)))
    }
}

// ------------------------------------------------------------------ 长按菜单浮层 + 提示条（iOS SongMenuOverlay / SongMenuCard）

@Composable
fun SongMenuOverlay(vm: AppViewModel, agg: AggState, ui: PlayerUi, width: Float, bottom: Float) {
    val song = SongMenuCenter.song
    val density = LocalDensity.current
    val ime = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        if (song != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).tap { SongMenuCenter.dismiss() })
            key(song.key, SongMenuCenter.fromDock, SongMenuCenter.downloadPage) {
                SongMenuCard(vm, agg, ui, song, SongMenuCenter.fromDock,
                    Modifier.padding(bottom = if (ime > bottom.dp) ime + 10.dp else bottom.dp).width(width.dp))
            }
        }
        SongMenuCenter.toast?.let { t ->
            Text(t, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = (bottom + 6f).dp).background(CardFill, CircleShape)
                    .border(0.6.dp, w(0.22f), CircleShape).padding(horizontal = 16.dp, vertical = 10.dp).semantics { contentDescription = "songMenuToast" })
        }
    }
}

private enum class MenuPage(val title: String) { MAIN(""), PLAYLISTS("加入歌单"), CREATE("新建歌单"), ARTISTS("去歌手页"), DOWNLOAD("下载"), TIMER("定时关闭") }

/** 这首歌在某家的落点：searching = 还在找；song = 找到的同一首；reason = 找不到的原因。 */
private data class Avail(val song: Song? = null, val searching: Boolean = false, val reason: String? = null)

/** 这家现在能不能建歌单；返回 nil = 能。汽水建歌单 / 加歌要走外部签名服务，这里还没接。 */
private fun createBlocker(p: String): String? = if (p == "qishui") "汽水歌单暂不支持在这里新建 / 添加" else null

@Composable
private fun SongMenuCard(vm: AppViewModel, agg: AggState, ui: PlayerUi, song: Song, fromDock: Boolean, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(if (SongMenuCenter.downloadPage) MenuPage.DOWNLOAD else MenuPage.MAIN) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    var newPlatform by remember { mutableStateOf("") }
    val platforms = agg.platforms
    val avail = remember { mutableStateMapOf<String, Avail>() }
    val lists = remember { mutableStateMapOf<String, List<PlaylistInfo>>() }
    var reading by remember { mutableStateOf(true) }
    LaunchedEffect(platforms) {
        for (p in platforms) {
            val pl = Platform.fromTag(p) ?: continue
            if (pl == song.platform) avail[p] = Avail(song = song)
            else if (avail[p] == null) {
                avail[p] = Avail(searching = true)
                launch { avail[p] = runCatching { vm.repo.matchOn(song, pl) }.fold({ Avail(song = it) }, { Avail(reason = it.message ?: "这家没有这首") }) }
            }
        }
        kotlinx.coroutines.coroutineScope {
            for (p in platforms) launch { Platform.fromTag(p)?.let { pl -> runCatching { vm.repo.ownedPlaylists(pl) }.onSuccess { lists[p] = it } } }
        }
        reading = false
    }
    val isCurrent = ui.current?.key == song.key
    val names = song.artists.map { it.name }.filter { it.isNotBlank() }.distinct()

    fun goArtist(n: String) {
        busy = if (page == MenuPage.ARTISTS) "artist:$n" else "artist"; error = null
        scope.launch {
            val a = runCatching { agg.findArtist(n) }.getOrNull()
            busy = null
            if (a == null) error = "没找到歌手「$n」" else { SongMenuCenter.pendingArtist = a; SongMenuCenter.open(PanelTab.ARTIST) }
        }
    }
    fun goAlbum() {
        val id = song.albumId
        if (id.isNullOrEmpty() || song.album.isEmpty()) { error = "这首没有专辑信息"; return }
        val item = MusicRepository.AlbumItem(song.platform, id, song.album, song.artistText, song.cover, 0)
        SongMenuCenter.pendingAlbum = AggMerge.Collected(item, listOf(song.platform.tag to item))
        SongMenuCenter.open(PanelTab.MINE)
    }
    fun add(l: PlaylistInfo) {
        busy = l.id; error = null
        scope.launch {
            try {
                vm.repo.addToPlaylist(song, l)
                android.util.Log.i("YinDuo", "加入歌单 ${song.key} → ${l.platform.tag}:${l.id} 成功")
                SongMenuCenter.say("已加入「${l.name}」（${agg.name(l.platform.tag)}）"); SongMenuCenter.dismiss()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                android.util.Log.i("YinDuo", "加入歌单 ${song.key} → ${l.platform.tag}:${l.id} 失败 ${e.message}")
                error = "没加进去：${e.message ?: "网络错误"}"
            }
            busy = null
        }
    }
    fun create(target: Song?) {
        val name = newName.trim(); val p = Platform.fromTag(newPlatform) ?: return
        if (name.isEmpty()) return
        busy = "create"; error = null
        scope.launch {
            try {
                val pl = vm.repo.createPlaylist(p, name)
                android.util.Log.i("YinDuo", "新建歌单 ${p.tag}:${pl.id} 带歌=${target != null}")
                if (target != null) {
                    try { vm.repo.addToPlaylist(song, pl); SongMenuCenter.say("已在${agg.name(p.tag)}新建「$name」并加入这首") }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { SongMenuCenter.say("已在${agg.name(p.tag)}新建「$name」，但这首没加进去：${e.message}") }
                } else SongMenuCenter.say("已在${agg.name(p.tag)}新建空歌单「$name」")
                SongMenuCenter.dismiss()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                android.util.Log.i("YinDuo", "新建歌单 ${p.tag} 失败 ${e.message}")
                error = "没建成：${e.message ?: "网络错误"}"
            }
            busy = null
        }
    }

    Column(modifier.clip(RoundedCornerShape(28.dp)).background(CardFill).border(0.6.dp, w(0.22f), RoundedCornerShape(28.dp))
        .pointerInput(Unit) {
            // 子页整张卡向右划 = 回主页
            var total = 0f
            detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (page != MenuPage.MAIN && total > 80.dp.toPx()) { page = MenuPage.MAIN; error = null } }) { _, d -> total += d }
        }.swallowTaps().semantics { contentDescription = "songMenuCard" }) {
        // 头
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (page != MenuPage.MAIN) Box(Modifier.size(30.dp, 40.dp).tap { page = MenuPage.MAIN; error = null }.semantics { contentDescription = "songMenuBack" },
                contentAlignment = Alignment.Center) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(19.dp)) }
            CoverThumb(song.cover, 44f, round = false, corner = 44f * 0.18f)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(if (page == MenuPage.MAIN) (if (fromDock) "正在播放" else "这首歌") else page.title, fontSize = pt(15f), fontWeight = FontWeight.Bold,
                    color = Color.White, maxLines = 1)
                Text("${song.name} · ${song.artistText}", fontSize = pt(12f), color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            AggDots(listOf(song.platform.tag))
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(w(0.12f)))
        when (page) {
            MenuPage.MAIN -> Column(Modifier.padding(vertical = 6.dp)) {
                if (fromDock) {
                    // 底栏滚筒长按：顶上一排切播放方式（单曲循环 / 随机 / 顺序）
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(top = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in PlayMode.entries) {
                            val on = ui.playMode == m
                            val shape = RoundedCornerShape(14.dp)
                            Column(Modifier.weight(1f).height(58.dp).background(w(if (on) 0.16f else 0.05f), shape).border(0.8.dp, w(if (on) 0.28f else 0.08f), shape)
                                .tap { vm.player.setPlayMode(m) }.semantics { contentDescription = "playMode_${m.raw}" + if (on) "_on" else "" },
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
                                Icon(when (m) { PlayMode.REPEAT_ONE -> Icons.Filled.RepeatOne; PlayMode.SHUFFLE -> Icons.Filled.Shuffle; PlayMode.ORDER -> Icons.Filled.Repeat },
                                    null, tint = w(if (on) 1f else 0.55f), modifier = Modifier.size(20.dp))
                                Text(m.title, fontSize = pt(11.5f), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = w(if (on) 1f else 0.55f))
                            }
                        }
                    }
                    MenuItem("定时关闭", Icons.Filled.Bedtime, OffTimer.statusText, chevron = true, enabled = busy == null, id = "songMenuTimer") { page = MenuPage.TIMER }
                } else {
                    MenuItem("下一首播放", Icons.Filled.SkipNext, if (isCurrent) "正在放的就是这首；在列表里长按别的歌用这项" else null,
                        enabled = !isCurrent && busy == null, id = "songMenuNext") {
                        SongMenuCenter.say(vm.player.playNext(song)); SongMenuCenter.dismiss()
                    }
                    val dl = me.rrmm.yinduo.player.Downloads
                    val all = ui.queue.ifEmpty { listOf(song) }; val have = all.count { dl.isDownloaded(it) }
                    MenuItem("下载", Icons.Filled.ArrowCircleDown, "当前列表 ${all.size} 首" + (if (have > 0) "，已下载 $have" else "") + " · ${dl.qualityName(dl.quality)}",
                        chevron = true, enabled = busy == null, id = "songMenuDownload") { page = MenuPage.DOWNLOAD }
                }
                val okAdd = platforms.filter { avail[it]?.song != null }
                MenuItem("加入歌单", Icons.AutoMirrored.Filled.PlaylistAdd,
                    if (platforms.isEmpty()) "还没登录任何平台" else if (okAdd.isEmpty()) "正在查各家有没有这首…" else "可加到：" + okAdd.joinToString("、") { agg.name(it) },
                    chevron = true, enabled = platforms.isNotEmpty() && busy == null, id = "songMenuAdd") { page = MenuPage.PLAYLISTS }
                val okCreate = platforms.filter { createBlocker(it) == null }
                MenuItem("新建歌单", Icons.Filled.LibraryAdd,
                    if (okCreate.isEmpty()) "没有能建歌单的已登录平台" else "建在：" + okCreate.joinToString(" / ") { agg.name(it) },
                    chevron = true, enabled = okCreate.isNotEmpty() && busy == null, id = "songMenuCreate") {
                    newPlatform = if (song.platform.tag in okCreate) song.platform.tag else okCreate.firstOrNull { avail[it]?.song != null } ?: okCreate.firstOrNull() ?: ""
                    page = MenuPage.CREATE
                }
                MenuItem("去歌手页", Icons.Filled.Mic, names.joinToString(" / "), chevron = names.size > 1, spinning = busy == "artist",
                    enabled = names.isNotEmpty() && (busy == null || busy == "artist"), id = "songMenuArtist") {
                    if (names.size > 1) page = MenuPage.ARTISTS else names.firstOrNull()?.let { goArtist(it) }
                }
                MenuItem("去专辑页", Icons.Filled.Album, if (song.album.isEmpty()) "这首没有专辑信息" else song.album,
                    enabled = song.album.isNotEmpty() && busy == null, id = "songMenuAlbum") { goAlbum() }
            }
            MenuPage.PLAYLISTS -> Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                for (p in platforms) {
                    val st = avail[p] ?: Avail(searching = true)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(8.dp).background(PlatformBrand.color(p), CircleShape))
                        Text(agg.name(p), fontSize = pt(14f), fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                        if (st.searching) CircularProgressIndicator(Modifier.size(12.dp), color = Color.White, strokeWidth = 1.5.dp)
                    }
                    val target = st.song
                    val blocked = createBlocker(p)
                    if (blocked != null) {
                        Text(blocked, fontSize = pt(12f), color = w(0.4f), modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
                    } else if (target != null) {
                        val ls = lists[p].orEmpty()
                        if (ls.isEmpty()) Text(if (reading) "正在读这家的歌单…" else "这家还没有自建歌单，用「新建歌单」建一个", fontSize = pt(12f), color = w(0.5f),
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
                        for (l in ls) Row(Modifier.fillMaxWidth().alpha(if (busy != null && busy != l.id) 0.4f else 1f)
                            .then(if (busy == null) Modifier.tap { add(l) } else Modifier).padding(horizontal = 18.dp, vertical = 6.dp)
                            .semantics { contentDescription = "songMenuList.${l.name}" },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CoverThumb(l.cover, 34f, round = false, corner = 34f * 0.18f)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(l.name, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (l.trackCount > 0) "${l.trackCount} 首" else "空歌单", fontSize = pt(11f), color = w(0.5f))
                            }
                            if (busy == l.id) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 1.5.dp)
                            else Icon(Icons.Filled.AddCircleOutline, null, tint = w(0.7f), modifier = Modifier.size(20.dp))
                        }
                        if (target.platform != song.platform) Text("这家用的是匹配到的同一首：${target.name} · ${target.artistText}", fontSize = pt(11f),
                            color = w(0.45f), modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 4.dp))
                    } else {
                        Text(st.reason ?: "", fontSize = pt(12f), color = w(0.4f), modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
                    }
                }
                if (reading && lists.isEmpty()) Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 1.5.dp)
                    Text("正在读歌单…", fontSize = pt(13f), color = Color.White)
                }
            }
            MenuPage.CREATE -> Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in platforms) {
                        val blocked = createBlocker(p) != null
                        Row(Modifier.height(32.dp).alpha(if (blocked) 0.4f else 1f).background(w(if (newPlatform == p) 0.22f else 0.06f), CircleShape)
                            .then(if (blocked) Modifier else Modifier.tap { newPlatform = p; error = null }).padding(horizontal = 12.dp)
                            .semantics { contentDescription = "songMenuPlatform.$p" },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(8.dp).background(PlatformBrand.color(p), CircleShape))
                            Text(agg.name(p), fontSize = pt(13f), fontWeight = if (newPlatform == p) FontWeight.Bold else FontWeight.Medium, color = Color.White)
                        }
                    }
                }
                val target = if (newPlatform.isEmpty()) null else avail[newPlatform]
                BasicTextField(newName, { newName = it.take(40) }, singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = pt(16f)), cursorBrush = SolidColor(CyanM),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { create(target?.song) }),
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(42.dp).background(w(0.08f), RoundedCornerShape(14.dp))
                        .semantics { contentDescription = "songMenuNewName" },
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
                            if (newName.isEmpty()) Text("歌单名字", fontSize = pt(16f), color = w(0.35f))
                            inner()
                        }
                    })
                val hint = when {
                    target == null -> "先选一个平台"
                    target.song != null -> if (target.song.platform == song.platform) "建在${agg.name(newPlatform)}，建好把这首加进去"
                        else "${agg.name(newPlatform)}有同一首（${target.song.name} · ${target.song.artistText}），建好加进去"
                    target.searching -> "正在查${agg.name(newPlatform)}有没有这首…"
                    else -> "${target.reason ?: "这家没有这首"}：只能建个空歌单"
                }
                Text(hint, fontSize = pt(12f), color = if (target?.song == null) Color(0xFFFF9F0A) else w(0.55f), modifier = Modifier.padding(horizontal = 18.dp))
                val can = busy == null && newPlatform.isNotEmpty() && newName.isNotBlank()
                Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp).fillMaxWidth().height(44.dp).alpha(if (can) 1f else 0.4f)
                    .glassIn(CircleShape, CyanM.copy(alpha = 0.45f)).then(if (can) Modifier.tap { create(target?.song) } else Modifier)
                    .semantics { contentDescription = "songMenuCreateGo" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    if (busy == "create") { CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 1.5.dp); Spacer(Modifier.width(8.dp)) }
                    Text(if (target?.song == null) "只建空歌单" else "新建并加入这首", fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
            MenuPage.DOWNLOAD -> DownloadPage(ui.queue.ifEmpty { listOf(song) }, ui.index, ui.current?.key)
            MenuPage.TIMER -> Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in SleepTimerChoice.entries.filter { it != SleepTimerChoice.NONE }.chunked(3)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in row) TimerKey(c.label, OffTimer.choice == c, "songMenuTimer.${c.minutes}", Modifier.weight(1f)) {
                            OffTimer.set(c, vm.player)
                            SongMenuCenter.say(if (c == SleepTimerChoice.END_OF_SONG) "放完这首就停" else "${c.label}后停止播放"); SongMenuCenter.dismiss()
                        }
                    }
                }
                if (OffTimer.active) TimerKey("取消定时（${OffTimer.statusText}）", false, "songMenuTimer.cancel", Modifier.fillMaxWidth()) {
                    OffTimer.set(SleepTimerChoice.NONE, vm.player)
                    SongMenuCenter.say("已取消定时关闭"); SongMenuCenter.dismiss()
                }
            }
            MenuPage.ARTISTS -> Column(Modifier.padding(vertical = 6.dp)) {
                for (n in names) MenuItem(n, Icons.Filled.Mic, spinning = busy == "artist:$n", enabled = busy == null || busy == "artist:$n",
                    id = "songMenuArtist.$n") { goArtist(n) }
            }
        }
        error?.let { Text(it, fontSize = pt(12f), color = Color(0xFFFF9F0A), modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 12.dp)) }
    }
}

@Composable
private fun TimerKey(text: String, on: Boolean, id: String, modifier: Modifier, action: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.height(46.dp).background(w(if (on) 0.2f else 0.06f), shape).border(0.8.dp, w(if (on) 0.3f else 0.08f), shape)
        .tap(action).semantics { contentDescription = id }, contentAlignment = Alignment.Center) {
        Text(text, fontSize = pt(14f), fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = Color.White, maxLines = 1)
    }
}

@Composable
private fun MenuItem(title: String, icon: ImageVector, note: String? = null, chevron: Boolean = false, spinning: Boolean = false,
                     enabled: Boolean = true, id: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).alpha(if (enabled) 1f else 0.4f).then(if (enabled && !spinning) Modifier.tap(action) else Modifier)
        .padding(horizontal = 18.dp).semantics { contentDescription = id }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!note.isNullOrEmpty()) Text(note, fontSize = pt(11.5f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (spinning) CircularProgressIndicator(Modifier.size(15.dp), color = Color.White, strokeWidth = 1.5.dp)
        else if (chevron) Icon(Icons.Filled.ChevronRight, null, tint = w(0.4f), modifier = Modifier.size(16.dp))
    }
}

/** 当前在听的列表：每行可单独下，也可勾选批量下（iOS SongMenu.downloadPage）。 */
@Composable
private fun DownloadPage(songs: List<Song>, index: Int, playingKey: String?) {
    val dl = me.rrmm.yinduo.player.Downloads
    @Suppress("UNUSED_VARIABLE") val v = dl.version
    var picked by remember { mutableStateOf(setOf<String>()) }
    val chosen = songs.filter { it.key in picked && !dl.isDownloaded(it) && !dl.isPending(it) }.distinctBy { it.key }
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (chosen.isEmpty()) "全选" else "全不选", fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = CyanM,
            modifier = Modifier.tap { picked = if (chosen.isEmpty()) songs.filter { !dl.isDownloaded(it) && !dl.isPending(it) }.map { it.key }.toSet() else emptySet() }
                .padding(vertical = 6.dp).semantics { contentDescription = "songMenuDownloadAll" })
        Spacer(Modifier.weight(1f))
        Box(Modifier.height(32.dp).glassIn(CircleShape, CyanM.copy(alpha = if (chosen.isEmpty()) 0.08f else 0.45f)).tap {
            if (chosen.isNotEmpty()) {
                chosen.forEach { SongMenuCenter.download(it, quiet = true) }
                SongMenuCenter.say("已加入下载 ${chosen.size} 首，到「我的 › 已下载」看进度"); picked = emptySet()
            }
        }.padding(horizontal = 14.dp).semantics { contentDescription = "songMenuDownloadPicked" }, contentAlignment = Alignment.Center) {
            Text(if (chosen.isEmpty()) "勾选要下载的歌" else "下载已选 ${chosen.size} 首", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = CyanM)
        }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState(if (songs.size > 6) max(0, index - 1) else 0)
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(minOf(380, songs.size * 54 + 6).dp), list) {
        items(songs.size) { i ->
            val s = songs[i]; val done = dl.isDownloaded(s); val busy = dl.isPending(s); val on = s.key in picked
            Row(Modifier.fillMaxWidth().height(54.dp).padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).tap { if (!done && !busy) picked = if (on) picked - s.key else picked + s.key }.semantics { contentDescription = "songMenuPick.${s.name}" },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (done || on) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null, tint = if (done) w(0.25f) else if (on) CyanM else w(0.4f), modifier = Modifier.size(20.dp))
                    CoverThumb(s.cover, 40f, round = false, corner = 7f)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.name, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = if (s.key == playingKey) CyanM else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.artistText, fontSize = pt(12f), color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(Modifier.size(44.dp, 40.dp).tap { SongMenuCenter.download(s) }.semantics { contentDescription = if (done) "已下载" else if (busy) "下载中" else "下载这首" }, contentAlignment = Alignment.Center) {
                    Icon(if (busy) Icons.Filled.Downloading else Icons.Filled.ArrowCircleDown, null, tint = if (done) CyanM else w(0.85f), modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}
