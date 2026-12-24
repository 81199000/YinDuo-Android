package me.rrmm.yinduo.ui2

import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.ui.graphics.Brush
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
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Song
import kotlinx.coroutines.flow.first
import me.rrmm.yinduo.player.PlayerUi
import me.rrmm.yinduo.qishui.QishuiApi

/**
 * 今天页里能点开的一张「单」（iOS YDAggList）：歌单 / 榜单 / 电台都走这一个，点开进 TodayListDetail。
 * kind：playlist 歌单、chart 榜单、qqradio QQ 电台、qsradio 汽水电台。
 */
data class TodayList(
    val platform: String, val id: String, val name: String, val cover: String?,
    val kind: String = "playlist", val desc: String? = null, val tint: String? = null,
    val radio: QishuiApi.Radio? = null,
) { val key get() = "$platform:$kind:$id" }

/** 各家货架（iOS YDAggTodayBlock 的 radars / shelves / charts）+ 聚合 Tab 的混排货架（iOS YDAggFusion）。 */
class TodayShelves(private val repo: MusicRepository, private val scope: CoroutineScope) {
    class Shelf(val title: String, val lists: List<TodayList> = emptyList(), val songs: List<Song> = emptyList())
    class Block(val radars: List<TodayList> = emptyList(), val shelves: List<Shelf> = emptyList(), val charts: List<TodayList> = emptyList())

    val blocks = mutableStateMapOf<String, Block>()
    val loading = mutableStateMapOf<String, Boolean>()
    /** 每张榜单的前 3 首（各家榜单速览）。 */
    val chartTop = mutableStateMapOf<String, List<Song>>()
    private val loadedAt = HashMap<String, Long>()
    private var platforms: List<String> = emptyList()

    fun sync(next: List<String>) {
        platforms = next
        blocks.keys.filter { it !in next }.forEach { blocks.remove(it); loadedAt.remove(it) }
        load(false)
    }

    fun load(force: Boolean) {
        for (p in platforms) {
            if (loading[p] == true) continue
            if (!force && blocks[p] != null && System.currentTimeMillis() - (loadedAt[p] ?: 0) < 1_800_000) continue
            loading[p] = true
            scope.launch {
                try {
                    val b = fetch(p)
                    if (p in platforms) { blocks[p] = b; loadedAt[p] = System.currentTimeMillis() }
                    b.charts.take(4).forEach { loadTop(it) }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    android.util.Log.w("YinDuo", "今天货架 $p 没拉到：${e.message}")
                } finally { loading[p] = false }
            }
        }
    }

    private suspend fun <T> soft(what: String, f: suspend () -> T): T? = try { f() } catch (e: CancellationException) { throw e } catch (e: Exception) {
        android.util.Log.w("YinDuo", "今天货架 $what：${e.message}"); null
    }

    private fun pl(l: PlaylistInfo) = TodayList(l.platform.tag, l.id, l.name, l.cover, desc = l.creator)

    private suspend fun fetch(p: String): Block = coroutineScope {
        val charts = async { soft("$p 榜单") { repo.charts(Platform.entries.first { it.tag == p }) }.orEmpty()
            .map { TodayList(p, it.id, it.name, it.cover, "chart") } }
        when (p) {
            "netease" -> {
                val radars = async { if (repo.netease.client.isLoggedIn) soft("网易云雷达") { repo.netease.radarPlaylists() }.orEmpty() else emptyList() }
                val home = async { soft("网易云首页") { repo.netease.homeShelves() } }
                val (lists, songs) = home.await() ?: (emptyList<PlaylistInfo>() to emptyList())
                Block(radars.await().map(::pl), listOfNotNull(
                    Shelf("推荐歌单", lists.map(::pl)).takeIf { lists.isNotEmpty() },
                    Shelf("近期热播", songs = songs).takeIf { songs.isNotEmpty() },
                ), charts.await())
            }
            "qq" -> {
                val lists = async { soft("QQ 推荐歌单") { repo.qq.discoveryPlaylists() }.orEmpty() }
                val songs = async { soft("QQ 新歌") { repo.qq.newSongs() }.orEmpty() }
                val radios = async { if (repo.qq.isLoggedIn) soft("QQ 电台") { repo.qq.radios() }.orEmpty() else emptyList() }
                Block(emptyList(), listOfNotNull(
                    Shelf("推荐歌单", lists.await().map(::pl)).takeIf { it.lists.isNotEmpty() },
                    Shelf("新歌速递", songs = songs.await()).takeIf { it.songs.isNotEmpty() },
                    Shelf("电台", radios.await().map { TodayList("qq", it.id.removePrefix("radio:"), it.name, it.cover, "qqradio") }).takeIf { it.lists.isNotEmpty() },
                ), charts.await())
            }
            "kugou" -> {
                val k = repo.kugou
                val lists = async { soft("酷狗推荐歌单") { k.recommendPlaylists() }.orEmpty() }
                val rows = listOf("近期热播" to async { soft("酷狗近期热播") { k.cardSongs(3) }.orEmpty() }, "专属好歌" to async { soft("酷狗专属好歌") { k.cardSongs(1) }.orEmpty() },
                    "新歌速递" to async { soft("酷狗新歌速递") { k.newSongs() }.orEmpty() }, "小众宝藏" to async { soft("酷狗小众宝藏") { k.cardSongs(4) }.orEmpty() })
                Block(emptyList(), listOfNotNull(Shelf("推荐歌单", lists.await().map(::pl)).takeIf { it.lists.isNotEmpty() }) +
                    rows.map { (t, s) -> Shelf(t, songs = s.await()) }.filter { it.songs.isNotEmpty() }, charts.await())
            }
            "bodian" -> {
                val rows = soft("波点首页") { repo.bodian.homeRows() }.orEmpty().associateBy { it.type }
                Block(emptyList(), listOf(4 to "个性化歌单", 3 to "偶遇心动单曲", 5 to "宝藏歌单库", 10 to "心动收藏相似推荐", 11 to "你的主题歌单")
                    .mapNotNull { (t, n) -> rows[t]?.let { Shelf(n, it.lists.map(::pl), it.songs.take(30)) } }, charts.await())
            }
            else -> {
                val radios = soft("汽水电台") { repo.qishui.discoveryRadios() }.orEmpty()
                Block(emptyList(), listOfNotNull(
                    Shelf("电台", radios.map { TodayList("qishui", it.id, it.name, it.cover, "qsradio", it.desc, it.tint, it) }).takeIf { it.lists.isNotEmpty() },
                ), charts.await())
            }
        }
    }

    fun loadTop(c: TodayList) {
        if (chartTop[c.key] != null) return
        chartTop[c.key] = emptyList()
        scope.launch { chartTop[c.key] = soft("榜单 ${c.name}") { songs(c, 3) }.orEmpty() }
    }

    /** 点开一张单拿歌（详情页 / 播放全部）。 */
    suspend fun songs(l: TodayList, limit: Int = 200): List<Song> {
        val p = Platform.entries.first { it.tag == l.platform }
        return when (l.kind) {
            "chart" -> repo.chartSongs(MusicRepository.Chart(p, l.id, l.name, l.cover), limit)
            "qqradio" -> repo.qq.radioSongs(l.id.toInt())
            "qsradio" -> repo.qishui.radioSongs(l.radio ?: throw IllegalStateException("电台信息丢了"))
            else -> repo.playlistSongs(PlaylistInfo(p, l.id, l.name, l.cover, 0))
        }
    }

    /** 融合推荐第 turn 批（iOS feedFiller）：0 = 融合日推 + 新歌热播，之后每批一张：推荐歌单 → 电台 → 榜单；null = 没有了。 */
    suspend fun fusionBatch(today: TodayState, ps: List<String>, turn: Int): List<Song>? {
        if (today.platforms != ps) today.sync(ps) else today.load(false)
        if (platforms != ps) sync(ps) else load(false)
        kotlinx.coroutines.withTimeoutOrNull(15_000) {
            androidx.compose.runtime.snapshotFlow { ps.none { today.loading[it] == true || loading[it] == true } }.first { it }
        }
        if (turn == 0) return today.merged + fusionSongs(ps, today.merged)
        val lists = fusionPlaylists(ps) + ps.flatMap { p -> blocks[p]?.shelves.orEmpty().filter { it.title == "电台" }.flatMap { it.lists } } +
            ps.flatMap { blocks[it]?.charts.orEmpty() }
        val l = lists.getOrNull(turn - 1) ?: return null
        return soft("续歌 ${l.name}") { songs(l) }.orEmpty()
    }

    // ---------------- 聚合 Tab 混排（iOS YDAggFusion） ----------------

    private fun <T> interleave(pools: List<List<T>>, key: (T) -> String): List<T> {
        val seen = HashSet<String>(); val out = ArrayList<T>(); val n = pools.maxOfOrNull { it.size } ?: 0
        for (i in 0 until n) for (l in pools) if (i < l.size && seen.add(key(l[i]))) out += l[i]
        return out
    }

    /** 为你推荐歌单（iOS fusionPlaylists）：各家歌单货架（不含电台）按名次交错，同名去重，最多 30。 */
    fun fusionPlaylists(ps: List<String>): List<TodayList> =
        interleave(ps.mapNotNull { p -> blocks[p]?.shelves?.filter { it.lists.isNotEmpty() && it.title != "电台" }?.flatMap { it.lists } }) { it.name.trim().lowercase() }.take(30)

    /** 模式探索（iOS fusionModes）：各家雷达 + 电台；汽水整排在前，其余两家交错跟在后面。 */
    fun fusionModes(ps: List<String>): List<TodayList> {
        val pools = ps.mapNotNull { p -> blocks[p]?.let { b -> (b.radars + b.shelves.filter { it.title == "电台" }.flatMap { it.lists }).takeIf { it.isNotEmpty() } } }
        val qs = pools.firstOrNull { it.first().platform == "qishui" }.orEmpty()
        return qs + interleave(pools.filter { it.first().platform != "qishui" }) { it.name.lowercase() }
    }

    /** 新歌热播：各家歌曲货架交错去重，跟融合日推不重复。 */
    fun fusionSongs(ps: List<String>, daily: List<Song>): List<Song> {
        val daySet = daily.map { TodayState.songKey(it) }.toHashSet()
        // 每家先放新歌，再放其余歌曲货架（iOS fusionSongs）
        val pools = ps.mapNotNull { p -> blocks[p]?.shelves?.filter { it.songs.isNotEmpty() }?.sortedBy { if (it.title.contains("新歌")) 0 else 1 }?.flatMap { it.songs } }
        return interleave(pools) { TodayState.songKey(it) }.filter { TodayState.songKey(it) !in daySet }.take(40)
    }

    /** 各家榜单：每家挑热歌榜 + 另一张（iOS hotChartIndex）。 */
    fun fusionCharts(ps: List<String>): List<TodayList> = ps.flatMap { p ->
        val all = blocks[p]?.charts.orEmpty(); if (all.isEmpty()) return@flatMap emptyList()
        val hot = all.indexOfFirst { it.name.contains("热歌") }.takeIf { it >= 0 } ?: 0
        listOfNotNull(all[hot], all.indices.firstOrNull { it != hot }?.let { all[it] })
    }
}

internal fun hexColor(hex: String?): Color? = hex?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

@Composable
fun TodaySubhead(title: String, detail: String? = null, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
        if (!detail.isNullOrEmpty()) Text("  $detail", fontSize = pt(12f), color = w(0.45f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f)); trailing()
    }
}

/** iOS AggSquareCard：方形封面 + 左上平台色点 + 两行名字。 */
@Composable
fun SquareCard(l: TodayList, side: Float = 112f, onTap: () -> Unit) {
    Column(Modifier.width(side.dp).tap(onTap).semantics { contentDescription = "todayList ${l.name}" }) {
        Box(Modifier.size(side.dp).clip(RoundedCornerShape(14.dp)).background(w(0.08f))) {
            if (l.cover != null) AsyncImage(l.cover, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.padding(7.dp).size(8.dp).background(PlatformBrand.color(l.platform), CircleShape).border(1.dp, Color.Black.copy(alpha = 0.35f), CircleShape))
        }
        Text(l.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun SquareRow(lists: List<TodayList>, open: (TodayList) -> Unit, side: Float = 112f) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (l in lists) SquareCard(l, side) { open(l) }
    }
}

/** iOS AggModeGrid：大卡（外屏两列、内屏三列），主色铺底 + 封面渐隐 + 标题 / 副标题；超过三行可展开。 */
@Composable
fun ModeGrid(cards: List<TodayList>, open: (TodayList) -> Unit) {
    if (cards.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.semantics { contentDescription = "aggModeGrid" }) {
        TodaySubhead("模式探索", "${cards.size} 个电台 · 点开即听")
        val cols = if (LocalPanelColumns.current >= 2) 3 else 2
        val shown = if (expanded) cards else cards.take(cols * 3)
        for (row in shown.chunked(cols)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (c in row) ModeTile(c, Modifier.weight(1f)) { open(c) }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (cards.size > cols * 3) Text(if (expanded) "收起 ▴" else "展开全部 ${cards.size} 个 ▾", fontSize = pt(12.5f), fontWeight = FontWeight.SemiBold,
            color = CyanC, modifier = Modifier.fillMaxWidth().tap { expanded = !expanded }.padding(top = 2.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun ModeTile(c: TodayList, modifier: Modifier, onTap: () -> Unit) {
    val tint = hexColor(c.tint) ?: PlatformBrand.color(c.platform).copy(alpha = 0.6f)
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.aspectRatio(1.55f).clip(shape).background(tint).tap(onTap).semantics { contentDescription = "mode ${c.name}" }) {
        if (c.cover != null) AsyncImage(c.cover, null, contentScale = ContentScale.Crop, alpha = 0.55f, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, tint.copy(alpha = 0.95f)))))
        Column(Modifier.align(Alignment.BottomStart).padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(c.name, fontSize = pt(15f), fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1)
            if (!c.desc.isNullOrEmpty()) Text(c.desc, fontSize = pt(11f), color = w(0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.padding(8.dp).size(8.dp).background(PlatformBrand.color(c.platform), CircleShape).border(1.dp, Color.Black.copy(alpha = 0.35f), CircleShape))
    }
}

/** iOS AggChartRow：封面 + 榜名 + 前 3 首。 */
@Composable
fun ChartPreviewRow(c: TodayList, top: List<Song>, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).tap(onTap).semantics { contentDescription = "chart ${c.name}" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box {
            CoverThumb(c.cover, 66f, round = false, corner = 12f)
            Box(Modifier.padding(5.dp).size(9.dp).background(PlatformBrand.color(c.platform), CircleShape).border(1.dp, Color.Black.copy(alpha = 0.35f), CircleShape))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(c.name, fontSize = pt(15f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            top.take(3).forEachIndexed { i, s ->
                Text("${i + 1}  ${s.name} - ${s.artistText}", fontSize = pt(12f), color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 一列歌（新歌热播 / 近期热播）：默认 8 首，可再看到 40 首。 */
@Composable
fun SongShelf(title: String, detail: String?, songs: List<Song>, ui: PlayerUi, play: (List<Song>, Int) -> Unit) {
    if (songs.isEmpty()) return
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    Column(Modifier.semantics { contentDescription = "shelf $title" }) {
        TodaySubhead(title, detail) {
            Text("▶ 播放", fontSize = pt(12.5f), fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF30B0C7).copy(alpha = 0.3f)).tap { play(songs, 0) }
                    .padding(horizontal = 12.dp, vertical = 5.dp))
        }
        val shown = songs.take(if (expanded) 40 else 8)
        shown.forEachIndexed { i, s -> ListSongRow(s, null, ui.current?.key == s.key) { play(songs, i) } }
        if (songs.size > 8) Text(if (expanded) "收起" else "再看 ${minOf(songs.size, 40) - 8} 首", fontSize = pt(12.5f), fontWeight = FontWeight.SemiBold,
            color = CyanC, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().tap { expanded = !expanded }.padding(top = 6.dp))
    }
}

/** 单家日推横排（iOS dailyRow）：第一张「播放全部」，后面每首一张，最多 20。 */
@Composable
fun DailyCards(title: String, songs: List<Song>, ui: PlayerUi, play: (List<Song>, Int) -> Unit) {
    if (songs.isEmpty()) return
    TodaySubhead(title, "${songs.size} 首")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(112.dp).tap { play(songs, 0) }.semantics { contentDescription = "dailyPlayAll" }) {
            Box(Modifier.size(112.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(Color(0xFF30B0C7), Color(0xFF5856D6)))), Alignment.Center) {
                Text("▶", fontSize = pt(30f), color = Color.White)
            }
            Text("播放全部", fontSize = pt(12.5f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(top = 6.dp))
        }
        songs.take(20).forEachIndexed { i, s ->
            Column(Modifier.width(112.dp).tap { play(songs, i) }) {
                CoverThumb(s.cover, 112f, round = false, corner = 14f)
                Text(s.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (ui.current?.key == s.key) CyanC else Color.White, modifier = Modifier.padding(top = 6.dp))
                Text(s.artistText, fontSize = pt(11f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** 点开一张单（iOS AggTodayListDetail）：封面 100 + 名字 / 平台 · 首数 / 全部播放 → 歌曲列表。 */
@Composable
fun TodayListDetail(shelves: TodayShelves, l: TodayList, ui: PlayerUi, play: (List<Song>, Int, String) -> Unit, pushed: Boolean = false, back: () -> Unit) {
    var songs by remember(l.key) { mutableStateOf<List<Song>?>(null) }
    var err by remember(l.key) { mutableStateOf<String?>(null) }
    var tries by remember(l.key) { mutableStateOf(0) }
    LaunchedEffect(l.key, tries) {
        songs = null; err = null
        try { songs = shelves.songs(l) } catch (e: CancellationException) { throw e } catch (e: Exception) { err = e.message ?: "没拉到"; songs = emptyList() }
    }
    val name = l.name
    Column(Modifier.fillMaxSize()) {
        if (pushed) PushBackBar(l.name, back) else AggBackBar(l.name, back)
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            item {
                val got = songs.orEmpty()
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CoverThumb(l.cover, 100f, round = false, corner = 18f)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(l.name, fontSize = pt(20f), fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(8.dp).background(PlatformBrand.color(l.platform), CircleShape))
                            Text(PlatformBrand.short(l.platform), fontSize = pt(14f), fontWeight = FontWeight.Medium, color = w(0.6f))
                            if (got.isNotEmpty()) Text("· ${got.size} 首", fontSize = pt(12f), color = w(0.6f))
                        }
                        val on = if (got.isEmpty()) 0.4f else 1f
                        Row(Modifier.height(38.dp).glassIn(CircleShape, CyanC.copy(alpha = 0.4f * on)).tap { if (got.isNotEmpty()) play(got, 0, name) }
                            .padding(horizontal = 16.dp).semantics { contentDescription = "detailPlayAll" },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, null, tint = w(on), modifier = Modifier.size(17.dp))
                            Text("全部播放", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = w(on))
                        }
                    }
                }
            }
            if (songs.isNullOrEmpty()) item {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (songs == null) "加载中…" else err?.let { "加载失败：$it" } ?: "这个歌单是空的", fontSize = pt(13f), color = w(0.6f),
                        modifier = Modifier.weight(1f, fill = false))
                    if (err != null) Text("重试", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = CyanC, modifier = Modifier.tap { tries++ })
                }
            }
            val list = songs.orEmpty()
            itemsIndexed(list, key = { i, s -> "$i:${s.key}" }) { i, s -> ListSongRow(s, i, ui.current?.key == s.key) { play(list, i, name) } }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
