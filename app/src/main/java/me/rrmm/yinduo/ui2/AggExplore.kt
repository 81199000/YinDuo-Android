package me.rrmm.yinduo.ui2

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.player.PlayerUi

/**
 * 发现页（iOS AggExplorePage + YDAggExplore + ExploreCategoryModel）：歌单广场 / 排行榜 / 热歌合榜。
 * 今天页最下面一行「歌单广场 › / 排行榜 ›」点进来，面板内左推。
 */
class ExploreState(private val repo: MusicRepository, private val scope: CoroutineScope, private val shelves: TodayShelves) {
    // ---------------- 歌单广场 ----------------
    /** 一家的一种歌单流。feed：netease 推荐 rec / 精品 hq / 分类 cat:名；qq rec / cat:id；qishui rec。 */
    data class Source(val platform: String, val feed: String)
    data class Category(val title: String, val sources: List<Source>)

    private var platforms: List<String> = emptyList()
    var categories by mutableStateOf<List<Category>>(emptyList())
        private set
    private var qqCats: List<me.rrmm.yinduo.qq.QQMusicApi.Category> = emptyList()
    private var qqCatsAt = 0L

    fun sync(ps: List<String>) {
        if (ps == platforms) return
        platforms = ps; feeds.clear(); rebuild(); hot.clear(); hotAt = 0
    }

    private fun rebuild() {
        val all = ArrayList<Category>()
        fun add(t0: String, p: String, feed: String) {
            val t = ALIASES[t0] ?: t0
            val i = all.indexOfFirst { it.title == t }
            if (i < 0) all += Category(t, listOf(Source(p, feed)))
            else if (all[i].sources.none { it.platform == p }) all[i] = all[i].copy(sources = all[i].sources + Source(p, feed))
        }
        for (p in platforms) add("推荐歌单", p, "rec")
        if ("netease" in platforms) { add("热门歌单", "netease", "cat:全部"); add("精品歌单", "netease", "hq"); add("官方", "netease", "cat:官方") }
        if ("kugou" in platforms) for ((n, i) in listOf("热门歌单" to 6, "最新" to 7, "热藏" to 3, "飙升" to 8)) add(n, "kugou", "sort:$i")
        if ("netease" in platforms) for (s in NETEASE_STYLES) add(s, "netease", "cat:$s")
        if ("qq" in platforms) for (c in qqCats) add(c.name, "qq", "cat:${c.id}")
        if ("bodian" in platforms) for ((n, i) in me.rrmm.yinduo.bodian.BodianApi.CATEGORIES) add(n, "bodian", "cat:$i")
        val sorted = all.map { c -> c.copy(sources = c.sources.sortedBy { platforms.indexOf(it.platform) }) }
        categories = orderChips(sorted.map { it.title to it.sources.size }).mapNotNull { t -> sorted.firstOrNull { it.title == t } }
    }

    /** QQ 的分类问服务器（1 小时内不重问），其余写死。 */
    fun loadCategories() {
        rebuild()
        if ("qq" !in platforms || (qqCats.isNotEmpty() && System.currentTimeMillis() - qqCatsAt < 3_600_000)) return
        scope.launch {
            val fresh = withTimeoutOrNull(12_000) { runCatching { repo.qq.playlistCategories() }.getOrNull() } ?: return@launch
            qqCats = fresh; qqCatsAt = System.currentTimeMillis(); rebuild()
        }
    }

    /** 某分类的歌单流：各家并发拉一页，每轮各家轮流混排（后面的页不挪动前面的卡片）。 */
    inner class Feed(val category: Category) {
        val items = mutableStateListOf<PlaylistInfo>()
        var loading by mutableStateOf(false); private set
        var settled by mutableStateOf(false); private set
        private val next = HashMap<Source, Any?>()   // null = 没下一页
        private val errors = mutableStateMapOf<Source, String>()
        private val rounds = ArrayList<HashMap<Source, List<PlaylistInfo>>>()
        private val eligible get() = category.sources.filter { next.containsKey(it).not() || next[it] != null }.filter { errors[it] == null }
        val hasMore get() = eligible.isNotEmpty()
        val error: String? get() = if (!loading && eligible.isEmpty()) errors.values.firstOrNull() else null

        fun refresh(force: Boolean = false) {
            if (loading || (settled && !force)) return
            next.clear(); errors.clear(); rounds.clear(); rounds += HashMap(); run(category.sources, 0)
        }
        fun loadMore() {
            if (loading) return
            val targets = eligible.ifEmpty { errors.keys.toList() }
            if (targets.isEmpty()) return
            rounds += HashMap(); run(targets, rounds.size - 1)
        }
        private fun run(targets: List<Source>, round: Int) {
            loading = true
            targets.forEach { errors.remove(it) }
            scope.launch {
                val jobs = targets.map { s -> s to scope.async { withTimeoutOrNull(15_000) { runCatching { page(s, next[s]) } } ?: Result.failure(Exception("请求超时")) } }
                for ((s, j) in jobs) {
                    j.await().fold({ (list, n) -> rounds[round][s] = list; next[s] = n; mix() },
                        { e -> if (e is CancellationException) throw e; errors[s] = e.message ?: "失败"; android.util.Log.w("YinDuo", "歌单广场 ${category.title} ${s.platform} 没拉到：${e.message}") })
                }
                settled = true; loading = false
                android.util.Log.i("YinDuo", "歌单广场 ${category.title} 共=${items.size} 各家=${category.sources.map { s -> s.platform + ":" + rounds.sumOf { it[s]?.size ?: 0 } }}")
            }
        }
        private fun mix() {
            val seen = HashSet<String>()
            val out = rounds.flatMap { r ->
                val groups = category.sources.map { r[it].orEmpty() }
                (0 until (groups.maxOfOrNull { it.size } ?: 0)).flatMap { i -> groups.mapNotNull { it.getOrNull(i) } }
            }.filter { seen.add(it.platform.tag + ":" + it.id) }
            items.clear(); items.addAll(out)
        }
    }

    /** 一页：返回 (歌单, 下一页游标或 null)。照 iOS ExploreCategoryModel.request。 */
    private suspend fun page(s: Source, cur: Any?): Pair<List<PlaylistInfo>, Any?> = when (s.platform) {
        "netease" -> when {
            s.feed == "rec" -> repo.netease.personalizedPlaylists(100) to null
            s.feed == "hq" -> repo.netease.highQualityPlaylists((cur as? Long) ?: 0L).let { it.first to it.second }
            else -> { val off = (cur as? Int) ?: 0; repo.netease.topPlaylists(s.feed.removePrefix("cat:"), 50, off).let { (l, more) -> l to (if (more && off + 50 < 500) off + 50 else null) } }
        }
        "qq" -> if (s.feed == "rec") repo.qq.discoveryPlaylists(60) to null
            else { val pg = (cur as? Int) ?: 0; repo.qq.categoryPlaylists(s.feed.removePrefix("cat:").toInt(), pg).let { (l, more) -> l to (if (more) pg + 1 else null) } }
        "kugou" -> repo.kugou.sortedPlaylists(if (s.feed == "rec") 5 else s.feed.removePrefix("sort:").toInt()) to null
        "bodian" -> if (s.feed == "rec") repo.bodian.recommendPlaylists() to null
            else { val pg = (cur as? Int) ?: 1; repo.bodian.categoryPlaylists(s.feed.removePrefix("cat:").toInt(), pg).let { (l, more) -> l to (if (more) pg + 1 else null) } }
        else -> {
            @Suppress("UNCHECKED_CAST") val ex = (cur as? List<Long>).orEmpty()
            val (l, ids, more) = repo.qishui.discoveryPlaylists(ex)
            val fresh = ids.filter { it !in ex }
            l to (if (more && fresh.isNotEmpty()) ex + fresh else null)
        }
    }

    private val feeds = HashMap<String, Feed>()
    fun feed(c: Category): Feed = feeds.getOrPut(c.title + "|" + c.sources.joinToString { it.platform }) { Feed(c) }

    // ---------------- 热歌合榜 ----------------
    data class HotEntry(val song: Song, val platforms: List<String>, val ranks: List<Int>)
    val hot = mutableStateListOf<HotEntry>()
    var hotSources by mutableStateOf<Map<String, String>>(emptyMap()); private set
    var hotLoading by mutableStateOf(false); private set
    var hotError by mutableStateOf<String?>(null); private set
    private var hotAt = 0L
    private var waitingCharts = false

    fun loadHot(force: Boolean = false) {
        if (hotLoading) return
        if (!force && hot.isNotEmpty() && System.currentTimeMillis() - hotAt < 1_800_000) return
        val blocks = platforms.mapNotNull { p -> shelves.blocks[p]?.let { p to it.charts } }
        if (blocks.size < platforms.size && platforms.any { shelves.loading[it] == true }) {   // 等各家榜单先到再合
            if (waitingCharts) return
            waitingCharts = true
            scope.launch {
                androidx.compose.runtime.snapshotFlow { platforms.none { shelves.loading[it] == true } }.first { it }
                waitingCharts = false; loadHot(force)
            }
            return
        }
        hotLoading = true; hotError = null
        scope.launch {
            val picked = blocks.mapNotNull { (p, cs) -> hotChartIndex(cs.map { it.name })?.let { p to cs[it] } }
            if (picked.isEmpty()) { hotError = if (blocks.isEmpty()) "榜单没拉到" else "各家都没有热歌榜"; hotLoading = false; return@launch }
            val got = picked.map { (p, c) -> p to scope.async { withTimeoutOrNull(15_000) { runCatching { shelves.songs(c, HOT_DEPTH) }.getOrNull() } } }
                .map { (p, d) -> p to d.await()?.takeIf { it.isNotEmpty() }?.take(HOT_DEPTH) }
            val ok = got.mapNotNull { (p, l) -> l?.let { p to it } }
            val merged = mergeHot(ok, HOT_DEPTH) { TodayState.songKey(it) }
            hot.clear(); hot.addAll(merged.map { HotEntry(it.first, it.second, it.third) })
            hotSources = picked.filter { (p, _) -> ok.any { it.first == p } }.associate { (p, c) -> p to c.name }
            val fail = got.filter { it.second == null }.map { PlatformBrand.coreName(it.first) }
            hotError = when { hot.isEmpty() -> "热歌榜没拉到"; fail.isNotEmpty() -> "${fail.joinToString("、")} 的热歌榜没拉到"; else -> null }
            if (hot.isNotEmpty()) hotAt = System.currentTimeMillis()
            hotLoading = false
            android.util.Log.i("YinDuo", "热歌合榜 来源=$hotSources 去重后=${hot.size} 三家都上=${hot.count { it.platforms.size >= 3 }}")
        }
    }

    companion object {
        const val HOT_DEPTH = 50
        val NETEASE_STYLES = listOf("华语", "流行", "摇滚", "民谣", "电子", "轻音乐", "说唱", "爵士", "古典",
            "影视原声", "ACG", "古风", "怀旧", "治愈", "放松", "伤感", "快乐", "学习", "工作", "运动", "驾车", "夜晚")
        val ALIASES = mapOf("国语" to "华语", "电音" to "电子", "嘻哈" to "说唱", "动漫" to "ACG", "老歌" to "怀旧", "官方歌单" to "官方")

        /** iOS orderChips：推荐 / 热门钉在前，其余按几家都有排，同数保持原顺序。 */
        fun orderChips(items: List<Pair<String, Int>>): List<String> {
            val pinned = listOf("推荐歌单", "热门歌单"); val seen = HashSet<String>()
            val u = items.filter { seen.add(it.first) }
            return pinned.filter { t -> u.any { it.first == t } } +
                u.withIndex().filter { it.value.first !in pinned }.sortedWith(compareByDescending<IndexedValue<Pair<String, Int>>> { it.value.second }.thenBy { it.index }).map { it.value.first }
        }

        /** iOS hotChartIndex：按关键字优先级挑总热歌榜，渠道 / 语种榜不算。 */
        fun hotChartIndex(names: List<String>): Int? {
            val keys = listOf("热歌", "top500", "热门", "巅峰", "热榜", "流行指数")
            val narrow = listOf("视频", "抖音", "快手", "k歌", "dj", "欧美", "韩", "日语", "日本", "粤语", "英文", "网络", "儿歌", "古典", "电音", "说唱")
            val wide = names.indices.filter { i -> narrow.none { names[i].lowercase().contains(it) } }
            for (k in keys) wide.firstOrNull { names[it].lowercase().contains(k) }?.let { return it }
            return null
        }

        /** iOS mergeHot：得分 = Σ(depth+1−名次)；同分最好名次靠前，再同按先出现。 */
        fun <T> mergeHot(lists: List<Pair<String, List<T>>>, depth: Int = 50, key: (T) -> String): List<Triple<T, List<String>, List<Int>>> {
            class Row(val item: T, val ps: MutableList<String>, val rs: MutableList<Int>, var score: Int, val first: Int)
            val rows = ArrayList<Row>(); val idx = HashMap<String, Int>()
            for ((p, items) in lists) items.take(depth).forEachIndexed { i, it ->
                val k = key(it); val r = i + 1
                val at = idx[k]
                if (at != null) { val row = rows[at]; if (p !in row.ps) { row.ps += p; row.rs += r; row.score += depth + 1 - r } }
                else { idx[k] = rows.size; rows += Row(it, mutableListOf(p), mutableListOf(r), depth + 1 - r, rows.size) }
            }
            return rows.sortedWith(compareByDescending<Row> { it.score }.thenBy { it.rs.min() }.thenBy { it.first }).map { Triple(it.item, it.ps.toList(), it.rs.toList()) }
        }

        fun playCountText(n: Long): String = when {
            n >= 100_000_000 -> "%.1f亿".format(n / 100_000_000.0).replace(".0亿", "亿")
            n >= 10_000 -> "%.1f万".format(n / 10_000.0).replace(".0万", "万")
            else -> "$n"
        }

        fun chinese(n: Int) = listOf("零", "一", "两", "三", "四", "五", "六")[n.coerceIn(0, 6)]
    }
}

// ============================ UI ============================

/** 今天页最下面一行小链接（iOS AggExploreEntries）。 */
@Composable
fun ExploreEntries(ex: ExploreState, go: (String) -> Unit) {
    LaunchedEffect(Unit) { ex.loadCategories() }
    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        EntryChip("歌单广场", "▦", Color(0xFF30B0C7), ex.categories.size.takeIf { it > 0 }?.let { "$it 个分类" }) { go("square") }
        EntryChip("排行榜", "▮", Color(0xFFFF9500), "各家官方榜") { go("charts") }
    }
}

@Composable
private fun EntryChip(title: String, icon: String, tint: Color, detail: String?, onTap: () -> Unit) {
    Row(Modifier.height(34.dp).glassIn(CircleShape, tint.copy(alpha = 0.14f)).tap(onTap).padding(horizontal = 14.dp)
        .semantics { contentDescription = "exploreEntry-$title" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(icon, fontSize = pt(12f), fontWeight = FontWeight.Bold, color = tint)
        Text(title, fontSize = pt(13f), fontWeight = FontWeight.Bold, color = Color.White)
        if (detail != null) Text(detail, fontSize = pt(11f), color = w(0.45f))
        Text("›", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = w(0.45f))
    }
}

/** iOS AggExplorePage：「‹ 标题」返回条 + 歌单广场 / 排行榜 / 热歌合榜全部。 */
@Composable
fun ExplorePage(ex: ExploreState, shelves: TodayShelves, route: String, ui: PlayerUi, platforms: List<String>,
                onPlayNamed: (List<Song>, Int, String) -> Unit, open: (TodayList) -> Unit, push: (String) -> Unit, back: () -> Unit) {
    val title = when (route) { "square" -> "歌单广场"; "charts" -> "排行榜"; else -> HOT_NAME }
    Column(Modifier.fillMaxSize()) {
        PushBackBar(title, back)
        when (route) {
            "square" -> SquarePage(ex, open)
            "charts" -> ChartsPage(ex, shelves, ui, platforms, onPlayNamed, open, push)
            else -> HotList(ex, ui, onPlayNamed)
        }
    }
}

const val HOT_NAME = "热歌合榜"

/** 推进来的一层：square / charts / hot，或从广场、榜单里点开的一张歌单（list 非空）。 */
data class ExploreRoute(val kind: String, val list: TodayList? = null)

/** iOS AggExploreNav：今天页的推进栈。栈非空时整层盖住底部 tab。 */
object ExploreNav {
    val stack = androidx.compose.runtime.mutableStateListOf<ExploreRoute>()
    fun push(r: ExploreRoute) { stack.add(r) }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
}

@Composable
private fun SquarePage(ex: ExploreState, open: (TodayList) -> Unit) {
    LaunchedEffect(Unit) { ex.loadCategories() }
    var selected by rememberSaveable { mutableStateOf("") }
    val cats = ex.categories
    val cur = cats.firstOrNull { it.title == selected } ?: cats.firstOrNull()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in cats) {
                val on = c.title == cur?.title
                Box(Modifier.height(34.dp).glassIn(CircleShape, if (on) CyanC.copy(alpha = 0.4f) else null).tap { selected = c.title }
                    .padding(horizontal = 14.dp).semantics { contentDescription = "squareCat ${c.title}" }, contentAlignment = Alignment.Center) {
                    Text(c.title, fontSize = pt(14f), fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) Color.White else w(0.7f))
                }
            }
        }
        if (cur == null) { ExploreEmpty("登录任一平台后，这里按分类混排各家歌单"); return@Column }
        val feed = ex.feed(cur)
        LaunchedEffect(feed) { feed.refresh() }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            val spacing = 12f
            val width = maxWidth.value
            val cols = maxOf(3, ((width + spacing) / 118f).toInt())
            val side = kotlin.math.floor((width - spacing * (cols - 1)) / cols)
            val rows = feed.items.chunked(cols)
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("来自", fontSize = pt(12f), color = w(0.5f))
                        for (s in cur.sources) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Box(Modifier.size(7.dp).background(PlatformBrand.color(s.platform), CircleShape))
                            Text(PlatformBrand.short(s.platform), fontSize = pt(11.5f), fontWeight = FontWeight.Medium, color = w(0.7f))
                        }
                        Spacer(Modifier.weight(1f))
                        if (feed.items.isNotEmpty()) Text("${feed.items.size} 个", fontSize = pt(11.5f), color = w(0.45f),
                            modifier = Modifier.semantics { contentDescription = "squareCount" })
                    }
                }
                itemsIndexed(rows, key = { i, r -> "r$i:" + r.first().platform.tag + r.first().id }) { i, r ->
                    if (i == rows.lastIndex) LaunchedEffect(feed.items.size) { feed.loadMore() }
                    Row(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(spacing.dp)) {
                        for (pl in r) SquareTile(pl, side) { open(TodayList(pl.platform.tag, pl.id, pl.name, pl.cover, desc = pl.creator)) }
                    }
                }
                item {
                    Box(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 16.dp), contentAlignment = Alignment.Center) {
                        val err = feed.error
                        when {
                            feed.loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(14.dp), Color.White, strokeWidth = 2.dp)
                                Text(if (feed.items.isEmpty()) "正在拉各家歌单…" else "加载更多…", fontSize = pt(13f), color = w(0.6f))
                            }
                            err != null -> Row(Modifier.fillMaxWidth().background(w(0.06f), RoundedCornerShape(14.dp)).padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("⚠", color = Color(0xFFFF9500)); Spacer(Modifier.width(10.dp))
                                Text(err, fontSize = pt(12f), color = w(0.7f), maxLines = 2, modifier = Modifier.weight(1f))
                                Text("重试", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = CyanC, modifier = Modifier.tap { feed.loadMore() })
                            }
                            feed.settled && feed.items.isEmpty() -> ExploreEmpty("这个分类暂时没有歌单")
                            feed.settled && !feed.hasMore -> Text("没有更多了", fontSize = pt(12f), color = w(0.35f))
                        }
                    }
                }
            }
        }
    }
}

/** iOS AggSquareCard：方形封面 + 左上色点 + 右下「▶ 播放量」+ 两行名字。 */
@Composable
private fun SquareTile(pl: PlaylistInfo, side: Float, onTap: () -> Unit) {
    Column(Modifier.width(side.dp).tap(onTap).semantics { contentDescription = "squareList ${pl.name}" }, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(side.dp).clip(RoundedCornerShape((side * 0.12f).dp)).background(w(0.08f))) {
            if (pl.cover != null) AsyncImage(pl.cover, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.padding(7.dp).size(9.dp).background(PlatformBrand.color(pl.platform.tag), CircleShape).border(1.dp, Color.Black.copy(alpha = 0.35f), CircleShape))
            val c = if (pl.playCount > 0) ExploreState.playCountText(pl.playCount) else ""
            if (c.isNotEmpty() && c.length <= 8) Row(Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(8.dp))
                Text(c, fontSize = pt(10f), fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }
        Text(pl.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** iOS AggChartsView：范围栏（音多 / 各家）→ 音多：热歌合榜大卡 + 每家前 6 张榜（全部 N 个榜 ›）；单家：全部榜。 */
@Composable
private fun ChartsPage(ex: ExploreState, shelves: TodayShelves, ui: PlayerUi, platforms: List<String>,
                       onPlayNamed: (List<Song>, Int, String) -> Unit, open: (TodayList) -> Unit, push: (String) -> Unit) {
    var scope by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(platforms) { if (scope.isNotEmpty() && scope !in platforms) scope = "" }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(34.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            for (id in listOf("") + platforms) {
                val on = scope == id
                Box(Modifier.tap { scope = id }.padding(vertical = 6.dp).semantics { contentDescription = "chartsTab ${id.ifEmpty { "agg" }}" }.drawWithContent {
                    drawContent()
                    if (on) { val h = 2.dp.toPx(); drawRoundRect(Color.White, Offset(0f, size.height + 4.dp.toPx() - h), Size(size.width, h), CornerRadius(h / 2)) }
                }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (id.isNotEmpty()) Box(Modifier.size(8.dp).background(PlatformBrand.color(id), CircleShape))
                        Text(if (id.isEmpty()) "音多" else PlatformBrand.short(id), fontSize = pt(14f),
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) Color.White else w(0.6f))
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        // 切 Tab 回到顶（各 Tab 自己一条滚动位置）
        androidx.compose.runtime.key(scope) { LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            if (platforms.isEmpty()) item { ExploreEmpty("登录任一平台后，这里列出各家官方榜") }
            else if (scope.isEmpty()) {
                item { HotCard(ex, ui, onPlayNamed, push) }
                for (p in platforms) chartGroup(shelves, p, 6, true, open) { scope = p }
            } else chartGroup(shelves, scope, null, false, open) {}
            item { Spacer(Modifier.height(16.dp)) }
        } }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.chartGroup(shelves: TodayShelves, p: String, limit: Int?, head: Boolean,
                                                                       open: (TodayList) -> Unit, more: () -> Unit) {
    val all = shelves.blocks[p]?.charts.orEmpty()
    if (head) item(key = "ch:$p") {
        Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).background(PlatformBrand.color(p), CircleShape))
            Text(PlatformBrand.coreName(p), fontSize = pt(18f), fontWeight = FontWeight.ExtraBold, color = Color.White)
            if (shelves.loading[p] == true) CircularProgressIndicator(Modifier.size(14.dp), Color.White, strokeWidth = 2.dp)
            Spacer(Modifier.weight(1f))
            if (limit != null && all.size > limit) Text("全部 ${all.size} 个榜 ›", fontSize = pt(12.5f), fontWeight = FontWeight.SemiBold, color = CyanC,
                modifier = Modifier.tap(more).semantics { contentDescription = "chartsMore $p" })
        }
    }
    if (all.isEmpty()) item(key = "chE:$p") {
        if (shelves.loading[p] == true || !head) Text("加载中…", fontSize = pt(13f), color = w(0.6f), modifier = Modifier.padding(vertical = 12.dp))
        else Row(Modifier.fillMaxWidth().background(w(0.06f), RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("⚠", color = Color(0xFFFF9500)); Spacer(Modifier.width(10.dp))
            Text("榜单没拉到", fontSize = pt(12f), color = w(0.7f), modifier = Modifier.weight(1f))
            Text("重试", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = CyanC, modifier = Modifier.tap { shelves.load(true) })
        }
    }
    val shown = if (limit != null) all.take(limit) else all
    for (c in shown) item(key = "c:" + c.key) { ChartRow(shelves, c) { open(c) } }
}

/** iOS AggChartRow：封面 84 + 榜名 15 bold + 更新频率 + 前 3 首（第一名平台色）+ ›。 */
@Composable
private fun ChartRow(shelves: TodayShelves, c: TodayList, onTap: () -> Unit) {
    LaunchedEffect(c.key) { shelves.loadTop(c) }
    val top = shelves.chartTop[c.key]
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).tap(onTap).semantics { contentDescription = "chart ${c.name}" }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CoverThumb(c.cover, 84f, round = false, corner = 14f)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (!c.desc.isNullOrEmpty()) Text(c.desc, fontSize = pt(10.5f), color = w(0.45f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            if (!top.isNullOrEmpty()) top.take(3).forEachIndexed { i, s ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", fontSize = pt(12f), fontWeight = FontWeight.Black, color = if (i == 0) PlatformBrand.color(c.platform) else w(0.5f), modifier = Modifier.width(12.dp))
                    Text(s.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    Text(s.artistText, fontSize = pt(11.5f), color = w(0.5f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else repeat(3) { Box(Modifier.padding(vertical = 3.dp).width(140.dp).height(10.dp).background(w(0.08f), CircleShape)) }
        }
        Text("›", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = w(0.3f), modifier = Modifier.padding(top = 30.dp))
    }
}

/** iOS AggHotCard：「三家热歌合榜」+ 来源副标题 + 橙色播放键 → 前 5 首（色点）→ 查看全部 N 首。 */
@Composable
fun HotCard(ex: ExploreState, ui: PlayerUi, onPlayNamed: (List<Song>, Int, String) -> Unit, push: (String) -> Unit) {
    LaunchedEffect(Unit) { ex.loadHot() }
    val n = ex.hotSources.size
    val orange = Color(0xFFFF9500)
    val playing = ui.sourceName == HOT_NAME && ui.queue.isNotEmpty()
    val play: (Int) -> Unit = { i -> val l = ex.hot.map { it.song }; if (i in l.indices) onPlayNamed(l, i, HOT_NAME) }
    Column(Modifier.padding(top = 4.dp).fillMaxWidth().glassIn(RoundedCornerShape(26.dp), orange.copy(alpha = 0.14f)).padding(18.dp)
        .semantics { contentDescription = "aggHotCard" }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (n >= 2) "${ExploreState.chinese(n)}家$HOT_NAME" else HOT_NAME, fontSize = pt(22f), fontWeight = FontWeight.Black, color = Color.White)
                Text(if (ex.hotSources.isEmpty()) "各家热歌榜合并，同一首只留一行，色点标出它在哪几家榜上"
                    else ex.hotSources.entries.joinToString(" · ") { "${PlatformBrand.short(it.key)}「${it.value}」" } + " · 去重后 ${ex.hot.size} 首",
                    fontSize = pt(12f), color = w(0.65f), maxLines = 2)
            }
            Box(Modifier.size(56.dp).glassIn(CircleShape, orange.copy(alpha = 0.45f)).tap { play(0) }.semantics { contentDescription = "hotPlay" },
                contentAlignment = Alignment.Center) {
                if (playing) Text("≋", fontSize = pt(22f), fontWeight = FontWeight.Bold, color = Color.White)
                else Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
        if (ex.hot.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(w(0.12f)))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ex.hot.take(5).forEachIndexed { i, e -> HotRow(e, i, ui.current?.key == e.song.key, true) { play(i) } }
            }
            Text("查看全部 ${ex.hot.size} 首 ›", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().tap { push("hot") }.semantics { contentDescription = "hotAll" })
        } else if (ex.hotLoading) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(14.dp), Color.White, strokeWidth = 2.dp)
            Text("正在合并各家热歌榜…", fontSize = pt(13f), color = w(0.6f))
        }
        ex.hotError?.let { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e, fontSize = pt(12f), color = orange.copy(alpha = 0.9f), maxLines = 2, modifier = Modifier.weight(1f))
                Text("重试", fontSize = pt(12.5f), fontWeight = FontWeight.Bold, color = CyanC, modifier = Modifier.tap { ex.loadHot(true) })
            }
        }
    }
}

/** iOS AggHotList：说明 + 全部播放 → 全部行（色点旁写名次）。 */
@Composable
private fun HotList(ex: ExploreState, ui: PlayerUi, onPlayNamed: (List<Song>, Int, String) -> Unit) {
    LaunchedEffect(Unit) { ex.loadHot() }
    val play: (Int) -> Unit = { i -> val l = ex.hot.map { it.song }; if (i in l.indices) onPlayNamed(l, i, HOT_NAME) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("上榜家数越多、名次越靠前排越前。色点旁的数字是那家榜上的名次。", fontSize = pt(11.5f), color = w(0.5f), modifier = Modifier.weight(1f))
                Row(Modifier.height(34.dp).glassIn(CircleShape, CyanC.copy(alpha = 0.4f)).tap { play(0) }.padding(horizontal = 14.dp)
                    .semantics { contentDescription = "hotPlayAll" }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Text("全部播放", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }
        if (ex.hot.isEmpty()) item {
            if (ex.hotLoading) Text("正在合并各家热歌榜…", fontSize = pt(13f), color = w(0.6f), modifier = Modifier.padding(vertical = 12.dp))
            else ex.hotError?.let { Text(it, fontSize = pt(13f), color = Color(0xFFFF9500), modifier = Modifier.padding(vertical = 12.dp)) }
        }
        itemsIndexed(ex.hot, key = { _, e -> e.song.key }) { i, e -> HotRow(e, i, ui.current?.key == e.song.key, false) { play(i) } }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun HotRow(e: ExploreState.HotEntry, i: Int, playing: Boolean, compact: Boolean, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().tap(onTap).padding(vertical = if (compact) 2.dp else 5.dp).semantics { contentDescription = "hotRow ${e.song.name}" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${i + 1}", fontSize = pt(14f), fontWeight = FontWeight.Black, color = if (i < 3) Color(0xFFFF9500) else w(0.45f), modifier = Modifier.width(24.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        CoverThumb(e.song.cover, if (compact) 34f else 44f, round = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(e.song.name, fontSize = pt(if (compact) 14f else 15f), fontWeight = FontWeight.SemiBold, color = if (playing) CyanC else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(e.song.artistText, fontSize = pt(11.5f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            e.platforms.zip(e.ranks).forEach { (p, r) ->
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(PlatformBrand.color(p), CircleShape))
                    if (!compact) Text("$r", fontSize = pt(10f), fontWeight = FontWeight.SemiBold, color = w(0.6f))
                }
            }
        }
    }
}

@Composable
private fun ExploreEmpty(text: String) {
    Text(text, fontSize = pt(13f), color = w(0.55f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp))
}
