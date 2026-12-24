package me.rrmm.yinduo.ui2

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.ui2.AggState.AggArtist

/** 歌手页里的一层：歌手详情 / 专辑详情（iOS AggArtistPage 的 path） */
sealed class ArtistRoute { class Artist(val a: AggArtist) : ArtistRoute(); class Album(val a: MusicRepository.AlbumItem, val year: String) : ArtistRoute() }

/** iOS AggArtistPage：范围栏（白线 2pt）→ 搜歌手 → 主页（我关注的 → 常听[聚合] → 热门歌手：聚合 3 列 9 个 / 单家筛选 + 翻页）| 搜索网格 | 详情栈 */
@Composable
fun AggArtistPage(agg: AggState, playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit, goMine: () -> Unit) {
    var scope by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    val stack = remember { mutableStateListOf<ArtistRoute>() }
    val co = rememberCoroutineScope()
    var opening by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(SongMenuCenter.pendingArtist) { SongMenuCenter.pendingArtist?.let { stack.clear(); stack.add(ArtistRoute.Artist(it)); SongMenuCenter.pendingArtist = null } }
    LaunchedEffect(agg.platforms) { if (scope.isNotEmpty() && scope !in agg.platforms) scope = "" }
    LaunchedEffect(Unit) { if (agg.recent.isEmpty()) agg.loadCloudRecent(); agg.refreshCollections() }
    val open: (AggArtist) -> Unit = { stack.add(ArtistRoute.Artist(it)) }
    PanelBack(stack.isNotEmpty()) { stack.removeAt(stack.size - 1) }

    Column(Modifier.fillMaxSize()) {
        when (val top = stack.lastOrNull()) {
            is ArtistRoute.Artist -> {
                AggBackBar(top.a.name) { stack.removeAt(stack.size - 1) }
                ArtistDetail(agg, top.a, playingKey, onPlay, open = open, openAlbum = { a, y -> stack.add(ArtistRoute.Album(a, y)) })
                return@Column
            }
            is ArtistRoute.Album -> {
                AggBackBar(top.a.name) { stack.removeAt(stack.size - 1) }
                ArtistAlbum(agg, top.a, top.year, playingKey, onPlay)
                return@Column
            }
            null -> {}
        }
        ArtistTabs(scope, agg.platforms) { scope = it; if (keyword.isNotBlank()) agg.searchArtists(keyword, it) }
        GlassField(keyword, { keyword = it; if (it.isEmpty()) agg.searchArtists("", scope) },
            if (scope.isEmpty()) "搜歌手（全部平台）" else "在${agg.name(scope)}搜歌手",
            onSubmit = { agg.searchArtists(keyword, scope) }, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp))
        val isAgg = scope.isEmpty()
        LaunchedEffect(scope, agg.order, agg.disabled) { if (isAgg) agg.loadHotArtists() }
        var all by rememberSaveable { mutableStateOf(false) }
        var area by rememberSaveable(scope) { mutableStateOf<Int?>(null) }
        var sex by rememberSaveable(scope) { mutableStateOf<Int?>(null) }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            val res = agg.artistResults
            if (res != null && agg.artistQuery.isNotEmpty()) {
                val st = when { agg.artistSearching -> "搜索中…"; res.isEmpty() -> "没搜到这位歌手"; else -> "" }
                if (st.isNotEmpty()) item { Text(st, fontSize = pt(13f), color = w(0.6f), modifier = Modifier.padding(top = 10.dp)) }
                item { Spacer(Modifier.height(12.dp)) }
                grid(res, 4, isAgg, open)
            } else {
                // 我关注的
                val followed = agg.followedArtists(scope)
                val errors = agg.followErrors(scope)
                item { SectionHeader(if (followed.isEmpty()) "我关注的" else "我关注的 · ${followed.size}") }
                item {
                    if (followed.isEmpty()) Text(if (errors.isNotEmpty()) "关注列表没拉到" else if (agg.libraries.isEmpty() || agg.collectionsLoading) "加载中…" else "还没关注歌手",
                        fontSize = pt(13f), color = w(0.6f), modifier = Modifier.semantics { contentDescription = "followedEmpty" })
                    else Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 2.dp).semantics { contentDescription = "followedRow" },
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (a in followed) Box(Modifier.tap { open(a) }) { ArtistBubble(a, 64f, if (isAgg) a.platforms else emptyList()) }
                    }
                    for ((p, e) in errors) Text("${agg.name(p)}：$e", fontSize = pt(12f), color = Color.Red.copy(alpha = 0.85f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                // 常听（只在聚合页）
                if (isAgg) {
                    val often = agg.artistOften()
                    if (often.isNotEmpty()) {
                        item { SectionHeader("常听") }
                        item {
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 2.dp).semantics { contentDescription = "oftenRow" },
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (o in often) Column(Modifier.tap {
                                    if (opening == null) { opening = o.name; co.launch { agg.findArtist(o.name)?.let(open); opening = null } }
                                }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(contentAlignment = Alignment.Center) {
                                        CoverThumb(o.cover, 64f, round = true)
                                        if (opening == o.name) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                                    }
                                    Text(o.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.width(74.dp))
                                    Text("${o.count} 首", fontSize = pt(11f), color = w(0.5f))
                                }
                            }
                        }
                    }
                }
                // 热门歌手
                if (isAgg) {
                    val hot = agg.hotArtists[""]
                    item {
                        SectionHeader("热门歌手", action = if ((hot?.size ?: 0) > 9) (if (all) "收起" else "全部 ${hot!!.size}") else null, onAction = { all = !all })
                    }
                    when {
                        hot == null -> item { Text("加载中…", fontSize = pt(13f), color = w(0.6f)) }
                        hot.isEmpty() -> item { Text("热门歌手没拉到", fontSize = pt(13f), color = w(0.6f)) }
                        else -> {
                            if (agg.hotFailed.isNotEmpty()) item {
                                Text("没拉到：" + agg.hotFailed.joinToString("、") { agg.name(it) }, fontSize = pt(12f),
                                    color = Color(0xFFFF453A).copy(alpha = 0.85f), modifier = Modifier.padding(bottom = 6.dp))
                            }
                            grid(if (!all) hot.take(9) else hot, 3, true, open)
                        }
                    }
                } else {
                    val f = agg.artistFilters(scope)
                    item { SectionHeader("热门歌手") }
                    if (f.areas.isEmpty()) item {
                        Text("${agg.name(scope)}没有热门歌手榜接口，在上面搜歌手，或看你关注的。", fontSize = pt(13f), color = w(0.6f))
                    } else {
                        val a0 = area ?: f.areas[0].first; val s0 = sex ?: f.sexes.firstOrNull()?.first
                        item {
                            Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChips(f.areas, a0) { area = it }
                                if (f.sexes.isNotEmpty()) FilterChips(f.sexes, s0!!) { sex = it }
                            }
                        }
                        item { LaunchedEffect(scope, a0, s0) { agg.loadHotFiltered(scope, a0, s0) } }
                        val pg = agg.hotFiltered["$scope|$a0|$s0"]
                        when {
                            pg == null -> item { Text("加载中…", fontSize = pt(13f), color = w(0.6f)) }
                            pg.list.isEmpty() -> item { Text(pg.error ?: "这个筛选下没有歌手", fontSize = pt(13f), color = w(0.6f)) }
                            else -> {
                                grid(pg.list, 4, false, open) { agg.loadHotFiltered(scope, a0, s0, more = true) }
                                if (agg.hotLoadingMore) item {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

/** iOS chips：13pt，选中 bold 白 + 白 0.22 底，其余白 0.65 + 0.07 底，高 30 */
@Composable
private fun FilterChips(options: List<Pair<Int, String>>, selected: Int, pick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, name) in options) {
            val on = id == selected
            Box(Modifier.height(30.dp).background(w(if (on) 0.22f else 0.07f), CircleShape).tap { pick(id) }.padding(horizontal = 13.dp)
                .semantics { contentDescription = "filter $name" }, contentAlignment = Alignment.Center) {
                Text(name, fontSize = pt(13f), fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) Color.White else w(0.65f))
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.grid(items: List<AggArtist>, cols: Int, dots: Boolean, open: (AggArtist) -> Unit, onLast: (() -> Unit)? = null) {
    for (r in items.indices step cols) item {
        if (onLast != null && r + cols >= items.size) LaunchedEffect(items.size) { onLast() }
        Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (i in r until r + cols) Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                items.getOrNull(i)?.let { a -> Box(Modifier.tap { open(a) }) { ArtistBubble(a, 72f, if (dots) a.platforms else emptyList()) } }
            }
        }
    }
}

/** iOS AggArtistBubble：圆头像 + 右下黑 0.55 胶囊色点 + 12.5 medium 名字（宽 size+10） */
@Composable
fun ArtistBubble(a: AggArtist, size: Float, dots: List<String>) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.semantics { contentDescription = "artist ${a.name}" }) {
        Box(contentAlignment = Alignment.BottomEnd) {
            CoverThumb(a.cover, size, round = true)
            if (dots.isNotEmpty()) Row(Modifier.background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(horizontal = 4.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (p in dots) Box(Modifier.size(7.dp).background(PlatformBrand.color(p), CircleShape))
            }
        }
        Text(a.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.width((size + 10).dp))
    }
}

@Composable
private fun ArtistTabs(scope: String, platforms: List<String>, select: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().height(34.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        for (id in listOf("") + platforms) {
            val on = scope == id
            Box(Modifier.tap { select(id) }.padding(vertical = 6.dp).drawWithContent {
                drawContent()
                if (on) { val h = 2.dp.toPx(); drawRoundRect(Color.White, Offset(0f, size.height + 6.dp.toPx() + 4.dp.toPx() - h), Size(size.width, h), CornerRadius(h / 2)) }
            }) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (id.isNotEmpty()) Box(Modifier.size(8.dp).background(PlatformBrand.color(id), CircleShape))
                    Text(if (id.isEmpty()) "音多" else PlatformBrand.short(id), fontSize = pt(14f),
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, color = if (on) Color.White else w(0.6f))
                }
            }
        }
    }
}

/** iOS AggArtistDetailView：头像 112 + 名字 24 heavy + 简介 11.5 两行 + 播放（cyan 0.4）/ 关注（粉 0.35 · 已关注白 0.12）
 *  → 平台胶囊（点了切这家的版本，已关注的带小红心，关注失败描红）→ 热门歌曲（前 50）→ 专辑 · N → 相似歌手 */
@Composable
private fun ArtistDetail(agg: AggState, a: AggArtist, playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit,
                         open: (AggArtist) -> Unit, openAlbum: (MusicRepository.AlbumItem, String) -> Unit) {
    var full by remember(a.id) { mutableStateOf(a) }
    var cur by remember(a.id) { mutableStateOf(a.members.first().platform.tag) }
    var switching by remember { mutableStateOf<String?>(null) }
    var following by remember { mutableStateOf(false) }
    var result by remember(a.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    val co = rememberCoroutineScope()
    LaunchedEffect(a.id) { full = agg.artistVersions(a) }
    val m = full.members.firstOrNull { it.platform.tag == cur } ?: a.members.first()
    val one = AggArtist(m.name, m.cover, listOf(m))
    LaunchedEffect(one.id) { agg.loadArtistSongs(one); agg.loadArtistInfo(m) }
    val songs = agg.artistSongs[one.id]
    val list = songs.orEmpty().map { it.song }
    val info = agg.artistInfo["${m.platform.tag}:${m.id}"]
    val followedOn = agg.followedOn(full)
    val on = followedOn.isNotEmpty()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CoverThumb(m.cover ?: a.cover, 112f, round = true)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.name, fontSize = pt(24f), fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2)
                    if (!info?.brief.isNullOrEmpty()) Text(info!!.brief, fontSize = pt(11.5f), color = w(0.6f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { contentDescription = "artistBrief" })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.height(36.dp).glassIn(CircleShape, CyanC.copy(alpha = 0.4f)).tap { if (list.isNotEmpty()) onPlay(list, 0, m.name) }
                            .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Text("播放", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Row(Modifier.height(36.dp).glassIn(CircleShape, if (on) w(0.12f) else Color(0xFFFF2D55).copy(alpha = 0.35f)).tap {
                            if (following || agg.platforms.isEmpty()) return@tap
                            following = true
                            co.launch {
                                val f = agg.artistVersions(full); full = f
                                val just = result.filter { it.value.isEmpty() }.keys
                                val targets = if (!on) agg.platforms.filter { it !in followedOn } else agg.platforms.filter { it in followedOn || it in just }
                                result = if (targets.isEmpty()) emptyMap() else agg.setFollowedEverywhere(f, !on, targets)
                                following = false
                            }
                        }.padding(horizontal = 14.dp).semantics { contentDescription = if (on) "已关注" else "关注" },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            if (following) CircularProgressIndicator(Modifier.size(12.dp), color = Color.White, strokeWidth = 1.5.dp)
                            else Icon(if (on) Icons.Filled.Check else Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Text(if (on) "已关注" else "关注", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (x in full.members) {
                    val p = x.platform.tag; val sel = p == cur
                    val bad = result[p]?.isNotEmpty() == true
                    Row(Modifier.height(30.dp).background(w(if (sel) 0.22f else 0.07f), CircleShape)
                        .then(if (bad) Modifier.border(1.5.dp, Color.Red, CircleShape) else Modifier)
                        .tap { if (!sel && switching == null) { switching = p; cur = p; switching = null } }
                        .padding(horizontal = 12.dp).semantics { contentDescription = "artistPlatform $p" },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(8.dp).background(PlatformBrand.color(p), CircleShape))
                        Text(PlatformBrand.short(p), fontSize = pt(13f), fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                            color = if (sel) Color.White else w(0.65f))
                        if (p in followedOn) Icon(Icons.Filled.Favorite, null, tint = Color(0xFFFF2D55), modifier = Modifier.size(9.dp))
                    }
                }
            }
            for ((p, why) in result.filter { it.value.isNotEmpty() }) Text("${agg.name(p)}关注失败：$why", fontSize = pt(12f), color = Color.Red,
                maxLines = 2, modifier = Modifier.padding(top = 4.dp))
        }
        item { SectionHeader(if (list.isEmpty()) "热门歌曲" else "热门歌曲 · ${list.size}") }
        if (songs == null) item { Text("加载中…", fontSize = pt(13f), color = w(0.6f)) }
        else if (list.isEmpty()) item { Text("这位歌手在${agg.name(cur)}没有可播的歌", fontSize = pt(13f), color = w(0.6f)) }
        itemsIndexed(songs.orEmpty().take(50), key = { _, s -> s.song.key }) { i, s ->
            ListSongRow(s.song, i, s.song.key == playingKey) { onPlay(list, i, m.name) }
        }
        val albums = info?.albums.orEmpty()
        if (albums.isNotEmpty()) {
            item { SectionHeader("专辑 · ${albums.size}") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).semantics { contentDescription = "artistAlbums" }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (al in albums) Column(Modifier.width(104.dp).tap { openAlbum(al.album, al.year) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CoverThumb(al.album.cover, 104f, round = false)
                        Text(al.album.name, fontSize = pt(12.5f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOf(al.year, if (al.album.size > 0) "${al.album.size} 首" else "").filter { it.isNotEmpty() }.joinToString(" · "),
                            fontSize = pt(11f), color = w(0.5f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
        }
        val similar = info?.similar.orEmpty()
        if (similar.isNotEmpty()) {
            item { SectionHeader("相似歌手") }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).semantics { contentDescription = "similarArtists" }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (x in similar) Box(Modifier.tap { open(x) }) { ArtistBubble(x, 64f, emptyList()) }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

/** iOS AggArtistAlbumView：封面 104 + 名字 20 heavy + 色点「平台 · 年份」+ 播放 → 曲目 */
@Composable
private fun ArtistAlbum(agg: AggState, al: MusicRepository.AlbumItem, year: String, playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit) {
    var songs by remember(al.id) { mutableStateOf<List<Song>?>(null) }
    var status by remember(al.id) { mutableStateOf("加载中…") }
    LaunchedEffect(al.id) {
        agg.albumSongs(al).fold({ songs = it; status = if (it.isEmpty()) "没有可播的歌" else "" }, { status = "加载失败：${it.message}"; songs = emptyList() })
    }
    val list = songs.orEmpty()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CoverThumb(al.cover, 104f, round = false)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(al.name, fontSize = pt(20f), fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(7.dp).background(PlatformBrand.color(al.platform.tag), CircleShape))
                        Text(listOf(PlatformBrand.short(al.platform.tag), year).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = pt(12f), color = w(0.6f))
                    }
                    Row(Modifier.height(36.dp).glassIn(CircleShape, CyanC.copy(alpha = 0.4f)).tap { if (list.isNotEmpty()) onPlay(list, 0, al.name) }
                        .padding(horizontal = 14.dp).semantics { contentDescription = "albumPlay" }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text("播放", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
        item { SectionHeader("曲目") }
        if (list.isEmpty()) item { Text(status, fontSize = pt(13f), color = w(0.6f)) }
        itemsIndexed(list, key = { _, s -> s.key }) { i, s -> ListSongRow(s, i, s.key == playingKey) { onPlay(list, i, al.name) } }
        item { Spacer(Modifier.height(12.dp)) }
    }
}
