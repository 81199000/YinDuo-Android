package me.rrmm.yinduo.ui2

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.wrapContentWidth
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.qishui.QishuiApi

/**
 * 今天页数据（iOS YDAggToday + YDListeningModes）：
 * - 融合日推 = 已登录且开着的各家日推按名次交错，同一首（歌名 + 首位歌手）只留先到的那家；
 * - 听歌模式 = 汽水 /luna/pc/feed/mode（去掉「默认推荐」），15 分钟内不重复拉。
 * 平台列表跟 AggState.platforms 走：登录 / 退出 / 设置里开关平台都会立刻重排。
 */
class TodayState(private val repo: MusicRepository, private val scope: CoroutineScope) {
    val daily = mutableStateMapOf<String, List<Song>>()
    val errors = mutableStateMapOf<String, String>()
    val loading = mutableStateMapOf<String, Boolean>()
    var platforms by mutableStateOf<List<String>>(emptyList())
        private set
    var merged by mutableStateOf<List<Song>>(emptyList())
        private set
    private val loadedAt = HashMap<String, Long>()

    var modes by mutableStateOf<List<QishuiApi.Scene>>(emptyList())
        private set
    var modesError by mutableStateOf<String?>(null)
        private set
    var modesLoading by mutableStateOf(false)
        private set
    private var modesAt = 0L
    private var modesUser: String? = null

    /** 平台变了：丢掉不在的那家，重拼融合；新出现的那家去拉。 */
    fun sync(next: List<String>) {
        platforms = next
        daily.keys.filter { it !in next }.forEach { daily.remove(it); errors.remove(it); loadedAt.remove(it) }
        rebuild()
        load(force = false)
        if ("qishui" !in next) { modes = emptyList(); modesError = null; modesUser = null }
    }

    fun load(force: Boolean) {
        for (p in platforms) {
            if (loading[p] == true) continue
            if (!force && daily[p] != null && System.currentTimeMillis() - (loadedAt[p] ?: 0) < 1_800_000) continue
            loading[p] = true
            scope.launch {
                try {
                    val songs = repo.daily(Platform.entries.first { it.tag == p })
                    if (p in platforms) { daily[p] = songs; errors.remove(p); loadedAt[p] = System.currentTimeMillis() }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    if (p in platforms) errors[p] = e.message ?: "加载失败"
                } finally { loading[p] = false; rebuild() }
            }
        }
        if ("qishui" in platforms) scope.launch { loadModes(force) }
    }

    suspend fun loadModes(force: Boolean = false) {
        val api = repo.qishui
        if (!api.isLoggedIn || "qishui" !in platforms) { modes = emptyList(); return }
        val user = api.userID
        if (!force && modesUser == user && modes.isNotEmpty() && System.currentTimeMillis() - modesAt < 900_000) return
        if (modesLoading) return
        modesLoading = true
        try {
            val fresh = api.listeningScenes()
            if (api.userID != user) return
            modes = fresh.filter { it.id != QishuiApi.DEFAULT_SCENE.id }
            modesUser = user; modesAt = System.currentTimeMillis(); modesError = null
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (modes.isEmpty()) modesError = "听歌模式没拉到：${e.message}"
        } finally { modesLoading = false }
    }

    private fun rebuild() {
        merged = interleave(platforms.mapNotNull { daily[it] })
    }

    companion object {
        /** 按名次交错：先放各家第 1 首，再各家第 2 首 …；同一首只留第一次出现的。 */
        fun interleave(lists: List<List<Song>>): List<Song> {
            val seen = HashSet<String>(); val out = ArrayList<Song>()
            val longest = lists.maxOfOrNull { it.size } ?: 0
            for (rank in 0 until longest) for (l in lists) if (rank < l.size && seen.add(songKey(l[rank]))) out += l[rank]
            return out
        }

        /** 歌名 + 首位歌手，忽略大小写、空白和标点（括号保留：「晴天」与「晴天 (Live)」算两首）。 */
        fun songKey(s: Song): String {
            fun squash(t: String) = t.lowercase().filter { c ->
                !c.isWhitespace() && (c in "()（）[]【】" || !(Character.getType(c).let {
                    it == Character.CONNECTOR_PUNCTUATION.toInt() || it == Character.DASH_PUNCTUATION.toInt() ||
                        it == Character.START_PUNCTUATION.toInt() || it == Character.END_PUNCTUATION.toInt() ||
                        it == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || it == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                        it == Character.OTHER_PUNCTUATION.toInt()
                }))
            }
            val first = s.artists.firstOrNull()?.name ?: s.artistText.split('/', '、', ',', '，', '&').first()
            return squash(s.name) + "|" + squash(first)
        }
    }
}

/** iOS AggTodayPage（单列）：顶部范围栏（音多 = 融合；点某家 = 只看那家）。
 *  聚合：融合日推 → 听歌模式 → 为你推荐歌单 → 模式探索 → 各家榜单 → 新歌热播 → 全部日推；
 *  单家：日推横排 → 雷达 → 货架（推荐歌单 / 热播 / 电台）→ 榜单。下拉刷新全部重拉。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AggTodayPage(today: TodayState, shelves: TodayShelves, explore: ExploreState, ui: PlayerUi, onPlayNamed: (List<Song>, Int, String) -> Unit,
                 onFeed: (QishuiApi.Scene) -> Unit, off: List<String> = emptyList(), goMine: () -> Unit) {
    val columns = LocalPanelColumns.current
    var scope by rememberSaveable { mutableStateOf("") }
    var detail by remember { mutableStateOf<TodayList?>(null) }
    // 发现页栈（iOS AggExploreNav）：每层记住自己的滚动位置，退出那层就清掉
    val exStack = ExploreNav.stack
    val pages = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // 进广场 / 歌单再退回来，今天页停在原来的位置（iOS 是盖一层上去，底下没动）
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val exPop = { pages.removeState("ex${exStack.lastIndex}"); ExploreNav.pop() }
    // iOS playList(name:)：融合 =「融合日推」，单家 =「网易云 · 每日推荐」，胶囊副标题显示这个名字
    val listName = if (scope.isEmpty()) "融合日推" else "${PlatformBrand.coreName(scope)} · ${PlatformBrand.dailyTitle(scope)}"
    val onPlay: (List<Song>, Int) -> Unit = { l, i -> onPlayNamed(l, i, listName) }
    val ps = today.platforms
    LaunchedEffect(ps) {
        if (scope.isNotEmpty() && scope !in ps) scope = ""
        detail?.let { if (it.platform !in ps) detail = null }
        shelves.sync(ps)
        explore.sync(ps)
        if (ps.isEmpty()) exStack.clear()
    }
    PanelBack(detail != null || exStack.isNotEmpty()) { if (detail != null) detail = null else exPop() }
    detail?.let { d -> TodayListDetail(shelves, d, ui, onPlayNamed) { detail = null }; return }
    val open: (TodayList) -> Unit = { detail = it }
    exStack.lastOrNull()?.let { r ->
        pages.SaveableStateProvider("ex${exStack.lastIndex}") {
            if (r.list != null) TodayListDetail(shelves, r.list, ui, onPlayNamed, pushed = true) { exPop() }
            else ExplorePage(explore, shelves, r.kind, ui, ps, onPlayNamed, { ExploreNav.push(ExploreRoute("list", it)) }, { ExploreNav.push(ExploreRoute(it)) }) { exPop() }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        AggScopeTabs(scope, ps) { scope = it }
        if (ps.isEmpty()) { AggLoginHint(goMine); return@Column }
        val list = if (scope.isEmpty()) today.merged else today.daily[scope].orEmpty()
        val playingKey = ui.current?.key
        val refreshing = today.loading.values.any { it } || shelves.loading.values.any { it }
        var pulled by remember { mutableStateOf(false) }
        LaunchedEffect(refreshing) { if (!refreshing) pulled = false }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = pulled && refreshing,
            onRefresh = { pulled = true; today.load(force = true); shelves.load(force = true) }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = listState) {
            if (scope.isEmpty() && columns >= 2) {
                // 内屏（iOS AggTodayTiles）：各模块收成同高卡片，点开整宽展开
                item(key = "tiles") { TodayTilesBlock(today, shelves, explore, ui, ps, onPlay, onPlayNamed, onFeed, open) }
                item { OffPlatforms(off, goMine) }
                item { ExploreEntries(explore) { ExploreNav.push(ExploreRoute(it)) } }
            } else if (scope.isEmpty()) {
                item { FusionCard(today, ui, onPlay) }
                if ("qishui" in ps) item { ListeningModeRow(today, ui, onFeed) }
                val fl = shelves.fusionPlaylists(ps)
                if (fl.isNotEmpty()) item {
                    Column(Modifier.semantics { contentDescription = "aggFusionPlaylists" }) {
                        TodaySubhead("为你推荐歌单", fl.map { it.platform }.toSet().size.takeIf { it >= 2 }?.let { "$it 家混排" })
                        SquareRow(fl, open)
                    }
                }
                item { ModeGrid(shelves.fusionModes(ps), open) }
                item { Box(Modifier.padding(top = 26.dp)) { HotCard(explore, ui, onPlayNamed) { ExploreNav.push(ExploreRoute(it)) } } }
                val fc = shelves.fusionCharts(ps)
                if (fc.isNotEmpty()) {
                    item { TodaySubhead("各家榜单", "前 3 首速览") }
                    items(fc.size, key = { "fc:" + fc[it].key }) { i ->
                        val c = fc[i]; LaunchedEffect(c.key) { shelves.loadTop(c) }
                        ChartPreviewRow(c, shelves.chartTop[c.key].orEmpty()) { open(c) }
                    }
                }
                item { SongShelf("新歌热播", "各家新歌 / 热播混排", shelves.fusionSongs(ps, today.merged), ui) { l, i -> onPlayNamed(l, i, "新歌热播") } }
                item { OffPlatforms(off, goMine) }
                item { ExploreEntries(explore) { ExploreNav.push(ExploreRoute(it)) } }
            } else {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(PlatformBrand.color(scope), CircleShape))
                        Spacer(Modifier.size(8.dp))
                        Text(PlatformBrand.coreName(scope), fontSize = pt(19f), fontWeight = FontWeight.ExtraBold, color = Color.White)
                        Spacer(Modifier.weight(1f))
                        if (today.loading[scope] == true || shelves.loading[scope] == true) CircularProgressIndicator(Modifier.size(14.dp), Color.White, strokeWidth = 2.dp)
                    }
                }
                today.errors[scope]?.let { e -> item { Text("日推：$e", fontSize = pt(12f), color = Color(0xFFFF9F0A), modifier = Modifier.padding(vertical = 8.dp)) } }
                item { DailyCards(PlatformBrand.dailyTitle(scope), list, ui, onPlay) }
                if (scope == "qishui") item { ListeningModeRow(today, ui, onFeed) }
                val b = shelves.blocks[scope]
                if (b != null) {
                    if (b.radars.isNotEmpty()) item { TodaySubhead("私人雷达"); SquareRow(b.radars, open) }
                    for (sh in b.shelves) item(key = "sh:$scope:${sh.title}") {
                        if (sh.lists.isNotEmpty()) {
                            if (sh.title == "电台") ModeGrid(sh.lists, open) else { TodaySubhead(sh.title); SquareRow(sh.lists, open) }
                        } else SongShelf(sh.title, null, sh.songs, ui) { l, i -> onPlayNamed(l, i, "${PlatformBrand.coreName(scope)} · ${sh.title}") }
                    }
                    if (b.charts.isNotEmpty()) item { TodaySubhead("榜单"); SquareRow(b.charts, open) }
                } else if (shelves.loading[scope] == true) item { Text("加载中…", fontSize = pt(13f), color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 12.dp)) }
            }
            if (scope.isEmpty() && columns < 2 && list.isNotEmpty()) item {
                Text("全部日推", fontSize = pt(12f), fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.5f),
                    modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
            }
            if (list.isEmpty() && scope.isEmpty() && today.loading.values.any { it })
                item { Text("正在拉各家日推…", fontSize = pt(13f), color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 20.dp)) }
            if (scope.isEmpty() && columns < 2) itemsIndexed(list, key = { _, s -> s.key }) { i, s -> ListSongRow(s, i, s.key == playingKey) { onPlay(list, i) } }
            item { Spacer(Modifier.height(16.dp)) }
        }
        }
    }
}

@Composable
private fun TodayTilesBlock(today: TodayState, shelves: TodayShelves, explore: ExploreState, ui: PlayerUi, ps: List<String>, onPlay: (List<Song>, Int) -> Unit,
                            onPlayNamed: (List<Song>, Int, String) -> Unit, onFeed: (QishuiApi.Scene) -> Unit, open: (TodayList) -> Unit) {
    // 收起时模块视图不在，数据得在这里先拉
    LaunchedEffect(ps) { explore.loadHot(); if ("qishui" in ps) today.loadModes() }
    val fl = shelves.fusionPlaylists(ps); val md = shelves.fusionModes(ps); val fs = shelves.fusionSongs(ps, today.merged)
    val charts = ps.flatMap { shelves.blocks[it]?.charts.orEmpty() }
    val modules = TodayModule.entries.filter { m -> when (m) {
        TodayModule.LISTENING -> "qishui" in ps
        TodayModule.PLAYLISTS -> fl.isNotEmpty()
        TodayModule.MODES -> md.isNotEmpty()
        TodayModule.SONGS -> fs.isNotEmpty()
        else -> true
    } }
    AggTodayTiles(modules, subtitle = { m -> when (m) {
        TodayModule.DAILY -> if (today.merged.isEmpty()) "各家每日推荐交错合并" else "${today.platforms.count { !today.daily[it].isNullOrEmpty() }} 家合并 · ${today.merged.size} 首"
        TodayModule.LISTENING -> if (today.modes.isEmpty()) "汽水按情绪连续推歌" else "${today.modes.size} 种 · 汽水连续推歌"
        TodayModule.PLAYLISTS -> "${fl.size} 个歌单 · 各家混排"
        TodayModule.MODES -> "${md.size} 个电台 · 点开即听"
        TodayModule.HOT -> if (explore.hot.isEmpty()) "各家热歌榜合并去重" else "去重后 ${explore.hot.size} 首"
        TodayModule.CHARTS -> "${charts.size} 张榜 · 前 3 首速览"
        TodayModule.SONGS -> "${fs.size} 首 · 各家新歌热播"
    } }, covers = { m -> when (m) {
        TodayModule.DAILY -> today.merged.take(8).mapNotNull { it.cover }
        TodayModule.LISTENING -> emptyList()
        TodayModule.PLAYLISTS -> fl.take(8).mapNotNull { it.cover }
        TodayModule.MODES -> md.take(8).mapNotNull { it.cover }
        TodayModule.HOT -> explore.hot.take(8).mapNotNull { it.song.cover }
        TodayModule.CHARTS -> charts.take(8).mapNotNull { it.cover }
        TodayModule.SONGS -> fs.take(8).mapNotNull { it.cover }
    } }) { m -> when (m) {
        TodayModule.DAILY -> FusionCard(today, ui, onPlay)
        TodayModule.LISTENING -> ListeningModeRow(today, ui, onFeed)
        TodayModule.PLAYLISTS -> {
            TodaySubhead("为你推荐歌单", fl.map { it.platform }.toSet().size.takeIf { it >= 2 }?.let { "$it 家混排" })
            SquareRow(fl, open, 118f)
        }
        TodayModule.MODES -> ModeGrid(md, open)
        TodayModule.HOT -> HotCard(explore, ui, onPlayNamed) { ExploreNav.push(ExploreRoute(it)) }
        TodayModule.CHARTS -> {
            TodaySubhead("各家榜单", "前 3 首速览")
            for (c in shelves.fusionCharts(ps)) { LaunchedEffect(c.key) { shelves.loadTop(c) }; ChartPreviewRow(c, shelves.chartTop[c.key].orEmpty()) { open(c) } }
        }
        TodayModule.SONGS -> SongShelf("新歌热播", "各家新歌 / 热播混排", fs, ui) { l, i -> onPlayNamed(l, i, "新歌热播") }
    } }
}

/** 没登录 / 已关闭的平台：一排灰色小标，点了去「我的」登录（iOS offPlatforms）。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun OffPlatforms(off: List<String>, goMine: () -> Unit) {
    if (off.isEmpty()) return
    androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 24.dp).tap(goMine).semantics { contentDescription = "offPlatforms" },
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (p in off) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(8.dp).border(1.5.dp, PlatformBrand.color(p).copy(alpha = 0.7f), CircleShape))
            Text(PlatformBrand.coreName(p), fontSize = pt(11.5f), fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.4f))
        }
        Text("未登录 ›", fontSize = pt(11.5f), color = Color.White.copy(alpha = 0.4f))
    }
}

/** 融合日推大卡（iOS AggTodayFusion）：标题、各家条数、播放键、前 4 首。 */
@Composable
private fun FusionCard(today: TodayState, ui: PlayerUi, onPlay: (List<Song>, Int) -> Unit) {
    val songs = today.merged
    val lit = today.platforms.count { !today.daily[it].isNullOrEmpty() }
    val playing = ui.feedScene == null && songs.isNotEmpty() && ui.queue.size == songs.size && ui.queue.firstOrNull()?.key == songs.first().key
    val shape = RoundedCornerShape(26.dp)
    Box(Modifier.padding(top = 6.dp).fillMaxWidth().clip(shape).glassIn(shape, Color(0xFF30B0C7).copy(alpha = 0.18f))) {
    Box(Modifier.matchParentSize()) { FusionCollage(songs.take(8).mapNotNull { it.cover }, Modifier.align(Alignment.TopEnd)) }
    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("融合日推", fontSize = pt(24f), fontWeight = FontWeight.Black, color = Color.White)
                Text(if (songs.isEmpty()) "各家每日推荐交错合并" else "$lit 家每日推荐交错合并 · 去重后 ${songs.size} 首",
                    fontSize = pt(13f), color = Color.White.copy(alpha = 0.7f))
                // 五家一行放不下时换到第二行；单行 Row 会把最后一家挤成竖排、把卡片撑高
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (p in today.platforms) {
                        val n = today.daily[p]?.size ?: 0
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.then(if (n == 0) Modifier.background(Color.Transparent) else Modifier)) {
                            Box(Modifier.size(7.dp).background(PlatformBrand.color(p).copy(alpha = if (n == 0) 0.35f else 1f), CircleShape))
                            Text("${PlatformBrand.short(p)} $n", fontSize = pt(11f), fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                                color = Color.White.copy(alpha = if (n == 0) 0.35f else 1f))
                        }
                    }
                }
            }
            Box(Modifier.size(62.dp).clip(CircleShape).background(Color(0xFF00C7BE).copy(alpha = if (songs.isEmpty()) 0.2f else 0.45f))
                .border(0.6.dp, Color.White.copy(alpha = 0.3f), CircleShape).tap { if (songs.isNotEmpty()) onPlay(songs, 0) },
                Alignment.Center) {
                if (playing) Text("♫", fontSize = pt(24f), color = Color.White, fontWeight = FontWeight.Bold)
                else Canvas(Modifier.size(22.dp)) {
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width * 0.18f, 0f); lineTo(size.width, size.height / 2); lineTo(size.width * 0.18f, size.height); close()
                    }
                    drawPath(p, Color.White)
                }
            }
        }
        if (songs.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = 0.12f)))
            Text("前几首", fontSize = pt(12f), fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.5f))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                songs.take(if (LocalPanelColumns.current >= 2) 6 else 4).forEachIndexed { i, s ->
                    Row(Modifier.fillMaxWidth().tap { onPlay(songs, i) }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoverThumb(s.cover, 30f, round = false)
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(s.name, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (ui.current?.key == s.key) CyanC else Color.White, modifier = Modifier.weight(1f, fill = false))
                            Text(s.artistText, fontSize = pt(12f), color = Color.White.copy(alpha = 0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                        }
                        Box(Modifier.size(6.dp).background(PlatformBrand.color(s.platform.tag), CircleShape))
                    }
                }
            }
        }
    }
    }
}

/** 各家日推前几首的封面斜铺在卡片右上，淡出到左下，不抢字（iOS AggTodayFusion.collage）。 */
@Composable
private fun FusionCollage(covers: List<String>, modifier: Modifier) {
    if (covers.isEmpty()) return
    Box(modifier.wrapContentWidth(Alignment.End, unbounded = true)
        .graphicsLayer { alpha = 0.32f; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color.Black, Color.Transparent),
                start = androidx.compose.ui.geometry.Offset(size.width, 0f), end = androidx.compose.ui.geometry.Offset(0f, size.height)),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
        }) {
        Row(Modifier.graphicsLayer { rotationZ = -12f; translationX = 40.dp.toPx(); translationY = -18.dp.toPx() },
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (u in covers) CoverThumb(u, 64f, round = false, corner = 12f)
        }
    }
}

// ---------------- 听歌模式（iOS AggListeningModeRow + ListeningModeCard） ----------------

@Composable
private fun ListeningModeRow(today: TodayState, ui: PlayerUi, onFeed: (QishuiApi.Scene) -> Unit) {
    LaunchedEffect(Unit) { today.loadModes() }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(PlatformBrand.color("qishui"), CircleShape))
            Text("听歌模式", fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White)
            val sub = ui.feedScene?.takeIf { it.id != QishuiApi.DEFAULT_SCENE.id }?.let { "正在听「${it.title}」· 汽水连续推歌" }
                ?: if (today.modes.isEmpty()) "汽水按情绪连续推歌" else "${today.modes.size} 种 · 汽水按情绪连续推歌"
            Text(sub, fontSize = pt(12f), color = Color.White.copy(alpha = 0.45f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (today.modesLoading && today.modes.isNotEmpty()) CircularProgressIndicator(Modifier.size(14.dp), Color.White, strokeWidth = 2.dp)
        }
        val modes = today.modes
        if (modes.isEmpty()) {
            val err = today.modesError
            if (err != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(err, fontSize = pt(12f), color = Color.White.copy(alpha = 0.6f), maxLines = 2, modifier = Modifier.weight(1f))
                Text("重试", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.background(Color(0xFFFF9F0A).copy(alpha = 0.35f), RoundedCornerShape(50)).tap {
                        today.load(force = true)
                    }.padding(horizontal = 14.dp, vertical = 6.dp))
            } else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(6) { Box(Modifier.size(ModeCard.SIDE.dp).background(Color.White.copy(alpha = 0.07f), RoundedCornerShape(ModeCard.RADIUS.dp))) }
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (m in modes) {
                    val current = ui.feedScene?.id == m.id
                    ModeCard(m, loading = current && ui.feedLoading, current = current && !ui.feedLoading, playing = ui.playing) { onFeed(m) }
                }
            }
        }
    }
}

private object ModeCard { const val SIDE = 104; const val RADIUS = 18 }

/** 方卡：情绪四色渐变 + 柔光云 + 汽水模式图标 + 名字；在放的那张内描白边、右上角跳动条。 */
@Composable
private fun ModeCard(scene: QishuiApi.Scene, loading: Boolean, current: Boolean, playing: Boolean, onTap: () -> Unit) {
    val mood = remember(scene.mode) { ModeMood.of(scene.mode) }
    val icon = modeIcon(scene.mode)
    val shape = RoundedCornerShape(ModeCard.RADIUS.dp)
    Box(Modifier.size(ModeCard.SIDE.dp).clip(shape).tap(onTap)) {
        Canvas(Modifier.fillMaxSize().rotate(mood.turn)) {
            val s = size.width; val c = mood.palette
            drawRect(Brush.linearGradient(listOf(c[0], c[3]), Offset.Zero, Offset(s, s)))
            fun cloud(col: Color, x: Float, y: Float, r: Float) =
                drawCircle(Brush.radialGradient(listOf(col, col.copy(alpha = 0f)), Offset(s / 2 + s * x, s / 2 + s * y), s * r), s * r, Offset(s / 2 + s * x, s / 2 + s * y))
            cloud(c[1], 0.28f, -0.24f, 0.42f); cloud(c[3], 0.2f, 0.22f, 0.45f); cloud(c[2], -0.1f, 0.04f, 0.3f); cloud(c[0], -0.2f, -0.26f, 0.45f)
        }
        Canvas(Modifier.fillMaxSize()) {
            val c = mood.palette[2]
            drawRect(Brush.radialGradient(listOf(c.copy(alpha = 0.35f), c.copy(alpha = 0f)), Offset.Zero, size.width * 0.7f))
            drawRect(Brush.verticalGradient(0.4f to c.copy(alpha = 0f), 1f to c.copy(alpha = 0.7f)))
        }
        if (icon != null) Image(icon, null, colorFilter = ColorFilter.tint(Color.White), modifier = Modifier.padding(11.dp).size(34.dp))
        Text(scene.title, fontSize = pt(14f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 11.dp))
        Box(Modifier.align(Alignment.TopEnd).padding(13.dp)) {
            if (loading) CircularProgressIndicator(Modifier.size(16.dp), Color.White, strokeWidth = 2.dp)
            else if (current) PlayingBars(playing)
        }
        Box(Modifier.fillMaxSize().border(0.5.dp, Color.White.copy(alpha = 0.08f), shape))
        if (current || loading) Box(Modifier.fillMaxSize().padding(3.dp).border(1.5.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape((ModeCard.RADIUS - 3).dp)))
    }
}

@Composable
internal fun PlayingBars(animating: Boolean, modifier: Modifier = Modifier.size(14.dp)) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "bars")
    val phase: Float by t.animateFloat(0f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween<Float>(900)), label = "p")
    Canvas(modifier) {
        val w = size.width / 5
        for (i in 0 until 3) {
            val f = if (animating) 0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin((phase + i * 0.33f) * Math.PI.toFloat())) else 0.4f
            val h = size.height * f
            drawRoundRect(Color.White, Offset(i * w * 2, size.height - h), androidx.compose.ui.geometry.Size(w, h),
                androidx.compose.ui.geometry.CornerRadius(w / 2))
        }
    }
}

/** 汽水模式图标（assets/qishui-modes，来自 iOS QishuiModeIcons）：mode → scene_mode_<mode> → default。 */
@Composable
private fun modeIcon(mode: String): ImageBitmap? {
    val ctx = LocalContext.current
    return remember(mode) {
        val names = listOf(mode, "scene_mode_$mode", "default")
        names.firstNotNullOfOrNull { n -> ModeIcons.cache.getOrPut(n) {
            runCatching { ctx.assets.open("qishui-modes/$n.png").use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
        } }
    }
}

private object ModeIcons { val cache = HashMap<String, ImageBitmap?>() }

/** iOS ListeningModeMood：每种情绪四色（主 / 浅 / 深 / 第二色调），未知模式按名字哈希稳定落一组。 */
private class ModeMood(val palette: List<Color>, val turn: Float) {
    companion object {
        private val MOODS: List<Pair<List<Long>, List<String>>> = listOf(
            listOf(0x18A83AL, 0x9AD03AL, 0x0B5A2CL, 0x22B3A0L) to listOf("default", "chill", "lying_flat"),
            listOf(0x00B596L, 0x7FE8C8L, 0x045E5CL, 0x2FB9DEL) to listOf("fresh", "calm", "heal", "clean_up"),
            listOf(0x0A8BFFL, 0x5FD6FFL, 0x00409EL, 0x1FC9C0L) to listOf("beach", "travel", "bath", "fish"),
            listOf(0x2B6BFFL, 0x85B8FFL, 0x0B2A94L, 0x6A63FFL) to listOf("commute", "car_mode", "english"),
            listOf(0x3B3FD8L, 0x8F7BFFL, 0x140F5EL, 0x6A35D0L) to listOf("night_time", "bedtime", "slow_motion"),
            listOf(0x12799CL, 0x55C2D6L, 0x07324FL, 0x2A5FB8L) to listOf("focus", "library", "non_vocal"),
            listOf(0x3A5FC0L, 0x8FA3E8L, 0x14204FL, 0x6A4FB0L) to listOf("emo", "breakup", "rain"),
            listOf(0x8A2BFFL, 0xFF4FD8L, 0x2A0A7AL, 0x2296FFL) to listOf("electronic", "game", "dj", "douyin_roam"),
            listOf(0xC81F9EL, 0xFF7AB8L, 0x4A0A6BL, 0x7A2BE0L) to listOf("ktv", "drunk", "rnb"),
            listOf(0xFF3F7FL, 0xFF9EB8L, 0xA0104FL, 0xFF6F61L) to listOf("familiar", "love_song", "sweet_girl", "kpop", "jpop"),
            listOf(0xFF3B1FL, 0xFF9A3DL, 0x9A0A14L, 0xF0386BL) to listOf("sport", "rock", "rap"),
            listOf(0xFF8A00L, 0xFFCB3AL, 0xB83A00L, 0xFF5F3AL) to listOf("happy", "get_up", "lucky", "child"),
            listOf(0xC8662BL, 0xF2B26AL, 0x66280FL, 0xB8452FL) to listOf("folk", "country", "nostalgic", "classic"),
            listOf(0xD6283AL, 0xF2A65AL, 0x6E0F1EL, 0xC8502BL) to listOf("chinese_style", "cantonese"),
        )
        private val INDEX: Map<String, Int> = HashMap<String, Int>().apply { MOODS.forEachIndexed { i, m -> m.second.forEach { putIfAbsent(it, i) } } }

        fun of(mode: String): ModeMood {
            val name = mode.removePrefix("scene_mode_")
            var hash = 0
            for (b in name.toByteArray(Charsets.UTF_8)) hash = (hash * 31 + (b.toInt() and 0xFF)) and 0xFFFF
            val colors = MOODS[INDEX[name] ?: (hash % MOODS.size)].first.map { Color(0xFF000000 or it) }
            return ModeMood(colors, (hash % 8) * 45f)
        }
    }
}
