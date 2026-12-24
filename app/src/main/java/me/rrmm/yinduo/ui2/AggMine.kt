package me.rrmm.yinduo.ui2

import kotlinx.coroutines.async
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.pointerInput
import me.rrmm.yinduo.data.AggMerge
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.ui.AppViewModel

private enum class MineRoute(val title: String) { LIKED("我喜欢"), RECENT("最近播放"), DOWNLOADS("已下载"), COLLECTIONS("收藏") }

/** iOS AggMinePage（单列）：音乐平台卡 → 四宫格 → 歌单墙（3 列，默认 8 个） */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun AggMinePage(vm: AppViewModel, agg: AggState, playingKey: String?, exporter: TasteExporter? = null, onPlay: (List<Song>, Int, String) -> Unit) {
    val accounts by vm.accounts.collectAsState()
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var route by rememberSaveable { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<MineList?>(null) }
    LaunchedEffect(SongMenuCenter.pendingAlbum) { SongMenuCenter.pendingAlbum?.let { detail = MineList.Album(it); SongMenuCenter.pendingAlbum = null } }
    var collectionTab by rememberSaveable { mutableStateOf(0) }
    var showOrder by rememberSaveable { mutableStateOf(false) }
    var login by rememberSaveable { mutableStateOf<String?>(null) }
    var accountsOpen by rememberSaveable { mutableStateOf(false) }
    var wallPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    var wallAll by rememberSaveable { mutableStateOf(false) }
    val lists = remember { mutableStateMapOf<String, List<PlaylistInfo>>() }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // iOS：.task(id: core.platforms) { refresh() } + .refreshable { refresh(force: true) }
    suspend fun reload(force: Boolean = false) {
        loading = true
        for (p in agg.platforms) lists[p] = runCatching { vm.repo.playlists(agg.platformOf(p)) }.getOrDefault(lists[p] ?: emptyList())
        lists.keys.toList().filter { it !in agg.platforms }.forEach { lists.remove(it) }
        loading = false
        agg.refreshCollections(force)
        if (agg.recent.isEmpty()) agg.loadCloudRecent()
    }
    LaunchedEffect(agg.platforms) {
        reload()
        // 开着的歌单属于刚退出的平台：收起回列表
        detail?.let { d -> if (d is MineList.Playlist && d.pl.platform.tag !in agg.platforms) detail = null }
        wallPlatform?.let { w -> if (w !in agg.platforms) wallPlatform = null }
    }
    // 收藏 / 加歌 / 建删歌单之后重新拉歌单，数量才对得上；连着改只拉最后一次
    val revision by vm.repo.libraryRevision.collectAsState()
    var seenRevision by remember { mutableStateOf(revision) }
    LaunchedEffect(revision) {
        if (revision == seenRevision) return@LaunchedEffect
        kotlinx.coroutines.delay(1200); seenRevision = revision; reload()
    }
    // 登录失效弹窗点「重新登录」：展开账号区和这家的登录块（iOS relogin.pending）
    val reloginP by vm.reloginPending.collectAsState()
    LaunchedEffect(reloginP) {
        val p = reloginP ?: return@LaunchedEffect
        detail = null; route = null; accountsOpen = true; login = p
        vm.reloginPending.value = null
    }
    var pulling by remember { mutableStateOf(false) }

    // iOS AggTasteExportRow 弹的 sheet：这里整页盖上，返回 / 关闭回我的页
    if (exportOpen && exporter != null) { AggTasteExportPage(exporter) { exportOpen = false }; return }
    PanelBack(detail != null || route != null) { if (detail != null) detail = null else route = null }
    detail?.let { d ->
        Column(Modifier.fillMaxSize()) {
            AggBackBar(d.title) { detail = null }
            MineListDetail(vm, d, playingKey, onPlay)
        }
        return
    }
    route?.let { r ->
        val mr = MineRoute.valueOf(r)
        Column(Modifier.fillMaxSize()) {
            AggBackBar(mr.title) { route = null }
            when (mr) {
                MineRoute.LIKED -> {
                    val liked = agg.platforms.mapNotNull { p -> lists[p]?.firstOrNull() }
                    MergedLiked(vm, liked, playingKey, onPlay)
                }
                MineRoute.RECENT -> {
                    val rec = agg.recentShown
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        if (rec.isEmpty()) item { Footnote("还没有播放记录", Modifier.padding(vertical = 14.dp)) }
                        else item {
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text(if (agg.recentIsLocal) "${rec.size} 首" else "${rec.size} 首 · 各平台记录", fontSize = pt(13f), color = w(0.6f)); Spacer(Modifier.weight(1f))
                                Text("全部播放", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC, modifier = Modifier.tap { onPlay(rec, 0, "最近播放") })
                            }
                        }
                        itemsIndexed(rec, key = { _, s -> s.key }) { i, s -> ListSongRow(s, null, s.key == playingKey) { onPlay(rec, i, "最近播放") } }
                    }
                }
                MineRoute.DOWNLOADS -> AggDownloadsPage(playingKey, onPlay)
                MineRoute.COLLECTIONS -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    // iOS collectionsPage：分段「专辑 N / 歌手 N」宽 200 + 右侧转圈 → 行（封面 44、色点、chevron）
                    item {
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Segmented(listOf("专辑 ${agg.albums.size}", "歌手 ${agg.artists.size}"), collectionTab, Modifier.width(200.dp)) { collectionTab = it }
                            Spacer(Modifier.weight(1f))
                            if (agg.collectionsLoading) androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 1.5.dp)
                        }
                    }
                    val failures = agg.platforms.mapNotNull { p -> agg.libraries[p]?.error?.let { "${PlatformBrand.name(p)}：$it" } }
                    if (failures.isNotEmpty()) item { Footnote(failures.joinToString("\n"), Modifier.padding(bottom = 6.dp)) }
                    if (collectionTab == 0) {
                        itemsIndexed(agg.albums, key = { _, c -> "a:" + c.members[0].first + c.members[0].second.id }) { _, c ->
                            CollectionRow(c.shown.name, c.shown.artist, c.shown.cover, false, c.platforms) { detail = MineList.Album(c) }
                        }
                        if (agg.albums.isEmpty() && !agg.collectionsLoading) item { Footnote("还没收藏专辑", Modifier.padding(vertical = 14.dp)) }
                    } else {
                        itemsIndexed(agg.artists, key = { _, c -> "r:" + c.members[0].first + c.members[0].second.id }) { _, c ->
                            CollectionRow(c.shown.name, "", c.shown.cover, true, c.platforms) { detail = MineList.Artist(c) }
                        }
                        if (agg.artists.isEmpty() && !agg.collectionsLoading) item { Footnote("还没关注歌手", Modifier.padding(vertical = 14.dp)) }
                    }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
        }
        return
    }

    val all = agg.order
    val logged = all.filter { t -> accounts[agg.platformOf(t)] != null }
    val shown = accountsOpen || logged.isEmpty()
    if (showOrder) PlatformOrderSheet(agg, logged, accounts.mapKeys { it.key.tag }.mapValues { it.value?.nickname }) { showOrder = false }
    val columns = LocalPanelColumns.current
    val accountsBlock: @Composable () -> Unit = {
        // ---- 音乐平台（iOS accountsCard：折叠一行；展开后每家登录 / 开关 / 按住 ≡ 拖动排序）----
        SectionHeader("音乐平台", "排序", onAction = { showOrder = true })
        run {
            Column(Modifier.fillMaxWidth().glassIn(RoundedCornerShape(22.dp))) {
                Row(Modifier.fillMaxWidth().height(48.dp).tap { accountsOpen = !accountsOpen }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        for (p in all) Box(Modifier.size(9.dp).background(PlatformBrand.color(p).copy(alpha = when { p in agg.platforms -> 1f; p in logged -> 0.5f; else -> 0.2f }), CircleShape))
                    }
                    Text(if (logged.isEmpty()) "还没登录平台" else "已登录 ${logged.size} / ${all.size} 家", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Text(agg.platforms.joinToString(" › ") { PlatformBrand.short(it) }, fontSize = pt(12f), color = w(0.55f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Icon(Icons.Filled.ExpandMore, null, tint = w(0.5f), modifier = Modifier.size(16.dp).rotate(if (shown) 180f else 0f))
                }
                Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(w(0.1f)))
                Row(Modifier.fillMaxWidth().height(48.dp).tap { LanLoginNav.open = true }.semantics { contentDescription = "lanLoginEntry" }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Filled.Language, null, tint = CyanC, modifier = Modifier.size(18.dp).width(22.dp))
                    Text("浏览器登录", fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text("电脑浏览器打开地址扫码", fontSize = pt(12f), color = w(0.5f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.ChevronRight, null, tint = w(0.4f), modifier = Modifier.size(14.dp))
                }
                if (shown) {
                    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(w(0.1f)))
                    all.forEachIndexed { i, p ->
                        val acc = accounts[agg.platformOf(p)]
                        Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("${agg.rank(p) + 1}", fontSize = pt(12f), fontWeight = FontWeight.Bold, color = w(0.4f), modifier = Modifier.width(14.dp))
                            Box(Modifier.size(10.dp).background(PlatformBrand.color(p), CircleShape))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(PlatformBrand.name(p), fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
                                if (acc != null) Text(acc.nickname, fontSize = pt(12f), color = w(0.6f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            if (acc != null) {
                                IosSwitch(agg.isEnabled(p), Modifier.scale(0.8f), PlatformBrand.color(p)) { agg.setEnabled(p, it) }
                                var menu by remember { mutableStateOf(false) }
                                Box {
                                    Icon(Icons.Filled.MoreHoriz, null, tint = w(0.7f), modifier = Modifier.size(22.dp)
                                        .border(1.2.dp, w(0.7f), CircleShape).padding(2.dp).tap { menu = true })
                                    androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                                        androidx.compose.material3.DropdownMenuItem({ Text("退出登录", color = Color(0xFFFF453A)) }, { menu = false; vm.logout(agg.platformOf(p)) })
                                    }
                                }
                            } else Text(if (login == p) "收起" else if (p == "qq") "登录" else "扫码登录", fontSize = pt(13f), fontWeight = FontWeight.SemiBold,
                                color = PlatformBrand.color(p), modifier = Modifier.tap { login = if (login == p) null else p })
                            // ≡ 按住上下拖：越过半行就和邻居换位（iOS draggable / dropDestination）
                            var dragY by remember { mutableStateOf(0f) }
                            Icon(Icons.Filled.Menu, null, tint = w(0.45f), modifier = Modifier.width(28.dp).height(40.dp).padding(horizontal = 5.dp, vertical = 11.dp)
                                .pointerInput(p, all) {
                                    detectDragGesturesAfterLongPress(onDragEnd = { dragY = 0f }, onDragCancel = { dragY = 0f }) { ch, d ->
                                        ch.consume(); dragY += d.y
                                        val step = 52.dp.toPx() / 2
                                        val k = agg.order.indexOf(p)
                                        if (dragY < -step && k > 0) { agg.move(p, agg.order[k - 1]); dragY = 0f }
                                        else if (dragY > step && k < agg.order.size - 1) { agg.move(p, agg.order[k + 1]); dragY = 0f }
                                    }
                                })
                        }
                        if (login == p && acc == null) Box(Modifier.fillMaxWidth().revealOnGrow().padding(bottom = 14.dp)) {
                            val done = { login = null; vm.loggedIn(agg.platformOf(p)) }
                            when (p) {
                                "qq" -> QQLoginPane(vm, done)
                                "qishui" -> QishuiQRPane(vm, done)
                                "kugou" -> KugouQRPane(vm, done)
                                "bodian" -> BodianQRPane(vm, done)
                                else -> NeteaseQRPane(vm, done)
                            }
                        }
                        if (i < all.size - 1) Box(Modifier.fillMaxWidth().padding(start = 38.dp).height(0.5.dp).background(w(0.1f)))
                    }
                }
            }
        }
    }
    val tilesBlock: @Composable () -> Unit = {
        // ---- 四宫格 ----
        run {
            val likedCount = agg.platforms.sumOf { lists[it]?.firstOrNull()?.trackCount ?: 0 }
            Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(MineRoute.LIKED, Icons.Filled.Favorite, PinkC, if (likedCount > 0) "$likedCount 首" else "", Modifier.weight(1f)) { route = it }
                    Tile(MineRoute.RECENT, Icons.Filled.AccessTime, OrangeC, if (agg.recentShown.isEmpty()) "" else "${agg.recentShown.size} 首", Modifier.weight(1f)) { route = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val dlTasks = me.rrmm.yinduo.player.Downloads.tasks.size; val dlN = me.rrmm.yinduo.player.Downloads.downloadedCount.also { me.rrmm.yinduo.player.Downloads.version }
                    Tile(MineRoute.DOWNLOADS, Icons.Filled.ArrowCircleDown, CyanC, if (dlTasks > 0) "下载中 $dlTasks" else if (dlN > 0) "$dlN 首" else "", Modifier.weight(1f)) { route = it }
                    Tile(MineRoute.COLLECTIONS, Icons.Filled.Layers, PurpleC, (agg.albums.size + agg.artists.size).let { if (it > 0) "$it 个" else "" }, Modifier.weight(1f)) { route = it }
                }
            }
        }
    }
    val wallHead: @Composable () -> Unit = {
        // ---- 歌单墙 ----
        run {
            Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("歌单", fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
                if (loading) androidx.compose.material3.CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 1.5.dp)
            }
        }
        if (agg.platforms.size > 1) run {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassChip("全部", wallPlatform == null, CyanC.copy(alpha = 0.4f)) { wallPlatform = null; wallAll = false }
                for (p in agg.platforms) GlassChip(PlatformBrand.name(p), wallPlatform == p, CyanC.copy(alpha = 0.4f), PlatformBrand.color(p)) { wallPlatform = p; wallAll = false }
            }
        }
    }
    val wall = agg.platforms.filter { wallPlatform == null || it == wallPlatform }.flatMap { lists[it].orEmpty() }
    val limit = if (wallAll) wall.size else 8
    val cells = wall.take(limit).map<PlaylistInfo, PlaylistInfo?> { it } + (if (wall.size > 8) listOf(null) else emptyList())
    val wallRow: @Composable (Int) -> Unit = { r ->
            Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (i in r until r + 3) Box(Modifier.weight(1f)) {
                    if (i < cells.size) {
                        val pl = cells[i]
                        if (pl != null) WallCell(pl) { detail = MineList.Playlist(pl) }
                        else WallMore(wallAll, wall.size) { wallAll = !wallAll }
                    }
                }
            }
    }
    val export: @Composable () -> Unit = { if (exporter != null) AggTasteExportRow { exporter.resetIfDone(); exportOpen = true } }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(isRefreshing = pulling, onRefresh = {
        scope.launch { pulling = true; vm.refreshAccounts().join(); reload(force = true); pulling = false }
    }, modifier = Modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize().avoidKeyboard().padding(horizontal = 16.dp)) {
        if (columns >= 2) item {
            // 内屏两列（iOS PanelColumns）：左 = 账号 + 四方块，右 = 歌单墙
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PANEL_GAP.dp)) {
                Column(Modifier.weight(1f).semantics { contentDescription = "mineLeft" }) {
                    accountsBlock()
                    if (agg.platforms.isEmpty()) AggLoginHint { accountsOpen = true } else { tilesBlock(); export() }
                }
                Column(Modifier.weight(1f).semantics { contentDescription = "mineRight" }) {
                    if (agg.platforms.isNotEmpty()) {
                        wallHead()
                        for (r in cells.indices step 3) wallRow(r)
                        if (wall.isEmpty() && !loading) Footnote("还没有歌单", Modifier.padding(vertical = 10.dp))
                    }
                }
            }
        } else {
            item { accountsBlock() }
            if (agg.platforms.isEmpty()) item { AggLoginHint { accountsOpen = true } }
            else {
                item { tilesBlock() }
                item { export() }
                item { wallHead() }
                for (r in cells.indices step 3) item { wallRow(r) }
                if (wall.isEmpty() && !loading) item { Footnote("还没有歌单", Modifier.padding(vertical = 10.dp)) }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
    }
}

@Composable
private fun Tile(r: MineRoute, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, value: String, modifier: Modifier, go: (String) -> Unit) {
    Column(modifier.glassIn(RoundedCornerShape(20.dp)).tap { go(r.name) }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(r.title, fontSize = pt(16f), fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.weight(1f).width(4.dp))
            Text(value, fontSize = pt(12f), color = w(0.55f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun WallCell(pl: PlaylistInfo, onTap: () -> Unit) {
    Column(Modifier.tap(onTap), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f)) { CoverThumb(pl.cover, maxWidth.value, round = false, corner = 14f) }
        Text(pl.name, fontSize = pt(12f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun WallMore(open: Boolean, n: Int, onTap: () -> Unit) {
    Column(Modifier.tap(onTap), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).glassIn(RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.Apps, null, tint = CyanC, modifier = Modifier.size(26.dp))
        }
        Text(if (open) "收起" else "全部 $n 个", fontSize = pt(12f), fontWeight = FontWeight.SemiBold, color = CyanC)
    }
}

/** 「我的」里能点开播放的一条（iOS YDAggMineList）：歌单 / 收藏专辑 / 关注歌手。 */
sealed class MineList(val title: String) {
    class Playlist(val pl: PlaylistInfo) : MineList(pl.name)
    class Album(val c: AggMerge.Collected<MusicRepository.AlbumItem>) : MineList(c.shown.name)
    class Artist(val c: AggMerge.Collected<MusicRepository.ArtistItem>) : MineList(c.shown.name)
}

@Composable
private fun CollectionRow(name: String, subtitle: String, cover: String?, round: Boolean, platforms: List<String>, onTap: () -> Unit) {
    Row(Modifier.fillMaxWidth().tap(onTap).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CoverThumb(cover, 44f, round = round)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, fontSize = pt(12f), color = w(0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AggDots(platforms)
        Icon(Icons.Filled.ChevronRight, null, tint = w(0.35f), modifier = Modifier.size(14.dp))
    }
}

/** iOS AggPlatformOrder（sheet）：排序 + 开关；顶上「当前顺序」，底下说明。安卓用上下箭头代替 List 拖动。 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun PlatformOrderSheet(agg: AggState, logged: List<String>, nick: Map<String, String?>, dismiss: () -> Unit) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = dismiss, containerColor = Color(0xFF1C1C1E)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Box(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Text("平台顺序", fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.align(Alignment.Center))
                Text("完成", fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = CyanC, modifier = Modifier.align(Alignment.CenterEnd).tap(dismiss))
            }
            Text("当前顺序：" + agg.platforms.joinToString(" › ") { PlatformBrand.short(it) }, fontSize = pt(13f), color = w(0.55f), modifier = Modifier.padding(start = 16.dp, bottom = 6.dp))
            Column(Modifier.fillMaxWidth().background(Color(0xFF2C2C2E), RoundedCornerShape(10.dp))) {
                agg.order.forEachIndexed { i, p ->
                    val on = p in logged
                    Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("${i + 1}", fontSize = pt(13f), fontWeight = FontWeight.Bold, color = w(0.55f), modifier = Modifier.width(16.dp))
                        Box(Modifier.size(10.dp).background(PlatformBrand.color(p).copy(alpha = if (on && agg.isEnabled(p)) 1f else 0.35f), CircleShape))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(PlatformBrand.name(p), fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(if (on) (nick[p] ?: "") + (if (agg.isEnabled(p)) "" else " · 已关闭") else "未登录", fontSize = pt(12f), color = w(0.55f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        IosSwitch(on && agg.isEnabled(p), tint = PlatformBrand.color(p), enabled = on) { agg.setEnabled(p, it) }
                        Column {
                            Icon(Icons.Filled.KeyboardArrowUp, null, tint = w(if (i > 0) 0.6f else 0.15f), modifier = Modifier.size(22.dp).tap { if (i > 0) agg.move(p, agg.order[i - 1]) })
                            Icon(Icons.Filled.KeyboardArrowDown, null, tint = w(if (i < agg.order.size - 1) 0.6f else 0.15f), modifier = Modifier.size(22.dp).tap { if (i < agg.order.size - 1) agg.move(p, agg.order[i + 1]) })
                        }
                    }
                    if (i < agg.order.size - 1) Box(Modifier.fillMaxWidth().padding(start = 44.dp).height(0.5.dp).background(w(0.1f)))
                }
            }
            Text("拖动调整先后：同音质时先用排前面的平台放，今天 / 搜索 / 我的 各页分区也按这个顺序。关掉的平台不参与聚合，账号仍保留。",
                fontSize = pt(13f), color = w(0.55f), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
        }
    }
}

/** iOS AggMergedLiked：各家「我喜欢」合成一张，按平台顺序拼，同名同歌手只留排前面那家。 */
@Composable
private fun MergedLiked(vm: AppViewModel, liked: List<PlaylistInfo>, playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit) {
    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var status by remember { mutableStateOf("加载中…") }
    LaunchedEffect(liked.map { it.platform.tag + ":" + it.id }) {
        if (liked.isEmpty()) { songs = emptyList(); status = "还没登录平台"; return@LaunchedEffect }
        if (songs.isEmpty()) status = "加载中…"
        val parts = kotlinx.coroutines.coroutineScope {
            liked.map { pl ->
                async {
                    try { vm.repo.playlistSongs(pl) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { android.util.Log.w("YinDuo", "我喜欢 ${pl.platform.tag} 没拉到：${e.message}"); null }
                }
            }.map { it.await() }
        }
        songs = me.rrmm.yinduo.data.LikedMerge.songs(parts.map { it.orEmpty() })
        android.util.Log.i("YinDuo", "我喜欢合并 " + liked.mapIndexed { i, p -> "${p.platform.tag}=${parts[i]?.size ?: "失败"}" }.joinToString(" ") + " → ${songs.size} 首")
        status = if (songs.isNotEmpty()) "" else if (parts.any { it == null }) "加载失败，返回再进重试" else "这里是空的"
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AggDots(liked.map { it.platform.tag })
                Text(if (songs.isEmpty()) status else "${songs.size} 首", fontSize = pt(13f), color = w(0.6f))
                Spacer(Modifier.weight(1f))
                val on = if (songs.isEmpty()) 0.4f else 1f
                Row(Modifier.height(36.dp).glassIn(CircleShape, CyanC.copy(alpha = 0.4f * on)).semantics { contentDescription = "likedPlayAll" }
                    .tap { if (songs.isNotEmpty()) onPlay(songs, 0, "我喜欢") }.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Filled.PlayArrow, null, tint = w(on), modifier = Modifier.size(17.dp))
                    Text("全部播放", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = w(on), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
        itemsIndexed(songs, key = { i, s -> "$i:${s.key}" }) { i, s -> ListSongRow(s, i, s.key == playingKey) { onPlay(songs, i, "我喜欢") } }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

/** iOS AggMineListDetail：封面 + 名字 + 全部播放 → 歌曲列表 */
@Composable
private fun MineListDetail(vm: AppViewModel, l: MineList, playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit) {
    val listName = l.title
    var songs by remember(l) { mutableStateOf<List<Song>?>(null) }
    var err by remember(l) { mutableStateOf<String?>(null) }
    var selecting by remember(l) { mutableStateOf(false) }
    var picked by remember(l) { mutableStateOf<Set<String>?>(null) }
    var queued by remember(l) { mutableStateOf<Int?>(null) }
    LaunchedEffect(l) {
        runCatching {
            when (l) {
                is MineList.Playlist -> vm.repo.playlistSongs(l.pl)
                is MineList.Album -> vm.repo.albumSongs(l.c.members[0].second)
                is MineList.Artist -> vm.repo.artistSongs(l.c.members[0].second)
            }.let { r -> val seen = HashSet<String>(); r.filter { seen.add(it.key) } }
        }.onSuccess { songs = it }.onFailure { err = it.message ?: "加载失败" }
    }
    val pl = when (l) {
        is MineList.Playlist -> l.pl
        is MineList.Album -> l.c.shown.let { PlaylistInfo(it.platform, it.id, it.name, it.cover, 0) }
        is MineList.Artist -> l.c.shown.let { PlaylistInfo(it.platform, it.id, it.name, it.cover, 0) }
    }
    val dots = when (l) { is MineList.Album -> l.c.platforms; is MineList.Artist -> l.c.platforms; else -> listOf(pl.platform.tag) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CoverThumb(pl.cover ?: songs?.firstOrNull()?.cover, 100f, round = l is MineList.Artist, corner = 18f)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pl.name, fontSize = pt(20f), fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        AggDots(dots)
                        val n = songs?.size ?: pl.trackCount
                        Text(listOf(PlatformBrand.name(pl.platform.tag), if (n > 0) "$n 首" else "").filter { it.isNotEmpty() }.joinToString(" · "), fontSize = pt(12f), color = w(0.6f))
                    }
                    val l = songs.orEmpty()
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val on = if (l.isEmpty()) 0.4f else 1f
                        Row(Modifier.height(38.dp).glassIn(CircleShape, CyanC.copy(alpha = 0.4f * on)).tap { if (l.isNotEmpty()) onPlay(l, 0, listName) }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, null, tint = w(on), modifier = Modifier.size(17.dp))
                            Text("全部播放", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = w(on), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        // iOS listDownload：进入多选下载，再点收起
                        Row(Modifier.height(38.dp).glassIn(CircleShape).semantics { contentDescription = "listDownload" }
                            .tap { if (l.isNotEmpty()) { selecting = !selecting; queued = null } }.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.ArrowCircleDown, null, tint = w(on), modifier = Modifier.size(17.dp))
                            Text("下载", fontSize = pt(14f), fontWeight = FontWeight.Bold, color = w(on), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        queued?.let { n -> item { Text(if (n > 0) "已加入下载 $n 首，到「我的 › 已下载」看进度" else "没有能下载的歌", fontSize = pt(12f), color = CyanC, modifier = Modifier.padding(bottom = 6.dp)) } }
        if (selecting && !songs.isNullOrEmpty()) {
            val l = songs!!
            val cur = picked ?: l.filter { !me.rrmm.yinduo.player.Downloads.isDownloaded(it) }.map { it.key }.toSet()   // 默认全选还没下载的
            item { DownloadSelect(l, cur, { picked = it }, "${pl.platform.tag}:${pl.id}", pl.name) { n -> selecting = false; picked = null; queued = if (n > 0) n else null } }
            item { Spacer(Modifier.height(6.dp)) }
            itemsIndexed(l, key = { i, s -> "p$i:${s.key}" }) { _, s -> DownloadPickRow(s, s.key in cur) { picked = if (s.key in cur) cur - s.key else cur + s.key } }
            item { Spacer(Modifier.height(12.dp)) }
            return@LazyColumn
        }
        when {
            err != null -> item { Footnote("加载失败：$err") }
            songs == null -> item { Spinner() }
            songs!!.isEmpty() -> item { Footnote("这里是空的", Modifier.padding(top = 12.dp)) }
        }
        val l = songs.orEmpty()
        itemsIndexed(l, key = { i, s -> "$i:${s.key}" }) { i, s -> ListSongRow(s, i, s.key == playingKey) { onPlay(l, i, listName) } }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

