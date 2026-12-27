package me.rrmm.yinduo.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.ui.AppViewModel
import me.rrmm.yinduo.ui2.AggState
import me.rrmm.yinduo.ui2.BodianQRPane
import me.rrmm.yinduo.ui2.CoverThumb
import me.rrmm.yinduo.ui2.CyanC
import me.rrmm.yinduo.ui2.KugouQRPane
import me.rrmm.yinduo.ui2.NeteaseQRPane
import me.rrmm.yinduo.ui2.PlatformBrand
import me.rrmm.yinduo.ui2.QQLoginPane
import me.rrmm.yinduo.ui2.QishuiQRPane
import me.rrmm.yinduo.ui2.TodayCard
import me.rrmm.yinduo.ui2.pt
import me.rrmm.yinduo.ui2.w

enum class TvTab(val title: String) { TODAY("今天"), SEARCH("搜索"), MINE("我的") }

/** 打开的一份歌单。songs 为空且 error 为空 = 还在拉。 */
class TvList(val title: String, val songs: List<Song>? = null, val error: String? = null)

/** 选歌页的状态放在根界面，关掉再开还停在上次的位置。 */
class TvPickerState(private val vm: AppViewModel, private val scope: CoroutineScope) {
    var tab by mutableStateOf(TvTab.TODAY)
    val focus = mutableStateMapOf<String, String>()
    val todayGrid = LazyGridState(); val mineGrid = LazyGridState(); val searchList = LazyListState()
    var editing by mutableStateOf(false)
    /** 刚搜完：结果一到，选中框落到第一条。 */
    var toResults by mutableStateOf(false)
    var login by mutableStateOf<Platform?>(null)
    var list by mutableStateOf<TvList?>(null)
    var playlists by mutableStateOf<List<PlaylistInfo>>(emptyList())
    var loading by mutableStateOf(false)
    private var listJob: Job? = null
    private var mineJob: Job? = null

    /** 返回键先退选歌页里打开的那层；没有就交回去关掉整页。 */
    fun back(): Boolean = when {
        editing -> { editing = false; true }
        login != null -> { login = null; true }
        list != null -> { listJob?.cancel(); list = null; true }
        else -> false
    }

    fun open(p: PlaylistInfo) {
        list = TvList(p.name); focus.remove("list")
        listJob?.cancel()
        listJob = scope.launch {
            list = try { TvList(p.name, vm.repo.playlistSongs(p)) } catch (e: CancellationException) { throw e } catch (e: Exception) { TvList(p.name, emptyList(), e.message ?: "没拉到，按返回再试") }
        }
    }

    fun loadMine(platforms: List<String>) {
        mineJob?.cancel()
        mineJob = scope.launch {
            loading = true
            val out = ArrayList<PlaylistInfo>()
            for (p in platforms.mapNotNull { Platform.fromTag(it) }) {
                out += try { vm.repo.playlists(p) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
                playlists = out.toList()
            }
            if (platforms.isEmpty()) playlists = emptyList()
            loading = false
        }
    }
}

/** 选歌页：今天 / 搜索 / 我的。移动和点选走 Compose 自己的焦点。 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvPicker(vm: AppViewModel, agg: AggState, st: TvPickerState, cards: List<TodayCard>, play: (suspend () -> Unit) -> Unit) {
    val content = remember { FocusRequester() }
    val tabs = remember { TvTab.entries.map { FocusRequester() } }
    KeepFocus(content, tabs[st.tab.ordinal])
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))) {
        Column(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 28.dp).background(Color(0xF0182022), RoundedCornerShape(28.dp))) {
            val inner = st.login != null || st.list != null
            if (!inner) Row(Modifier.padding(start = 28.dp, top = 20.dp, bottom = 4.dp).focusProperties { enter = { tabs[st.tab.ordinal] } }.focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (t in TvTab.entries) TvItem("tvTab.${t.name}", Modifier.height(42.dp), tabs[t.ordinal], corner = 21.dp, fill = if (st.tab == t) w(0.2f) else Color.Transparent,
                    onFocus = { if (st.tab != t) st.tab = t }, onClick = {}) {
                    Text(t.title, fontSize = pt(19f), fontWeight = FontWeight.SemiBold, color = w(if (st.tab == t) 1f else 0.65f), modifier = Modifier.align(Alignment.Center).padding(horizontal = 22.dp))
                }
            }
            val lg = st.login; val ls = st.list
            when {
                lg != null -> LoginPage(vm, lg, content) { st.login = null }
                ls != null -> SongPage(st, ls, content) { i -> ls.songs?.let { s -> play { vm.player.playQueue(s, i, ls.title) } } }
                st.tab == TvTab.TODAY -> TodayPage(st, cards, content) { c -> if (c.id == "login") st.tab = TvTab.MINE else play(c.play) }
                st.tab == TvTab.SEARCH -> SearchPage(vm, agg, st, content, play)
                else -> MinePage(vm, agg, st, content)
            }
        }
    }
}

@Composable
private fun TodayPage(st: TvPickerState, cards: List<TodayCard>, first: FocusRequester, pick: (TodayCard) -> Unit) {
    val want = st.focus["today"]?.takeIf { k -> cards.any { it.id == k } } ?: cards.firstOrNull()?.id
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), st.todayGrid, PaddingValues(start = 28.dp, end = 28.dp, top = 14.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        itemsIndexed(cards, key = { _, c -> c.id }) { _, c ->
            TvItem("tvCard.${c.id}", Modifier.height(150.dp), if (c.id == want) first else null, 20.dp, c.tint.copy(alpha = 0.32f), 1.05f,
                onFocus = { st.focus["today"] = c.id }, onClick = { pick(c) }) {
                Column(Modifier.padding(18.dp)) {
                    Text(c.title, fontSize = pt(22f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(c.caption, fontSize = pt(14f), color = w(0.75f), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, end = 60.dp))
                }
                Box(Modifier.align(Alignment.BottomEnd).padding(14.dp)) { CoverThumb(c.cover, 66f, round = false, corner = 12f) }
            }
        }
    }
}

@Composable
private fun SongPage(st: TvPickerState, l: TvList, first: FocusRequester, pick: (Int) -> Unit) {
    val songs = l.songs
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
        Text(l.title, fontSize = pt(24f), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 22.dp, bottom = 4.dp))
        Text(when { songs == null -> "正在读取…"; l.error != null -> l.error; songs.isEmpty() -> "这个歌单是空的"; else -> "${songs.size} 首 · 按确定从这首开始放" }, fontSize = pt(14f), color = w(0.6f))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp, horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(songs.orEmpty()) { i, s ->
                SongRow("tvSong.$i", s, null, if (i.toString() == (st.focus["list"] ?: "0")) first else null, { st.focus["list"] = i.toString() }) { pick(i) }
            }
        }
    }
}

@Composable
private fun SongRow(name: String, s: Song, platforms: List<String>?, focus: FocusRequester?, onFocus: () -> Unit, onClick: () -> Unit) {
    TvItem(name, Modifier.fillMaxWidth().height(58.dp), focus, grow = 1.015f, onFocus = onFocus, onClick = onClick) {
        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CoverThumb(s.cover, 42f, round = false, corner = 7f)
            Column(Modifier.weight(1f)) {
                Text(s.name, fontSize = pt(18f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.artistText, fontSize = pt(13f), color = w(0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text((platforms ?: listOf(s.platform.tag)).joinToString(" ") { PlatformBrand.short(it) }, fontSize = pt(13f), color = w(0.5f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchPage(vm: AppViewModel, agg: AggState, st: TvPickerState, first: FocusRequester, play: (suspend () -> Unit) -> Unit) {
    LaunchedEffect(agg.platforms) { agg.loadEmptyState("") }
    val keyboard = LocalSoftwareKeyboardController.current
    fun go(k: String) { st.editing = false; st.focus.remove("search"); if (k.isNotBlank()) { agg.search(k, ""); st.toResults = true } }
    LaunchedEffect(st.toResults, agg.results.isNotEmpty()) {
        if (!st.toResults || agg.results.isEmpty()) return@LaunchedEffect
        st.searchList.scrollToItem(0); st.focus["search"] = "0"
        delay(80); runCatching { first.requestFocus() }; st.toResults = false
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
        if (st.editing) {
            var text by remember { mutableStateOf(agg.query) }
            val field = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { field.requestFocus() }; keyboard?.show() }
            Box(Modifier.padding(top = 14.dp).fillMaxWidth().height(52.dp).background(w(0.16f), RoundedCornerShape(16.dp)).padding(horizontal = 20.dp), Alignment.CenterStart) {
                BasicTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(field).tvTrack(), singleLine = true, textStyle = TextStyle(Color.White, pt(20f)),
                    cursorBrush = SolidColor(CyanC), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { keyboard?.hide(); go(text) })
            }
        } else TvItem("tvSearchBox", Modifier.padding(top = 14.dp).fillMaxWidth().height(52.dp), if (st.focus["search"] == null || agg.results.isEmpty()) first else null, 16.dp, grow = 1.01f,
            onFocus = { st.focus.remove("search") }, onClick = { st.editing = true }) {
            Text(agg.query.ifEmpty { "按确定，输入歌名或歌手" }, fontSize = pt(19f), color = w(if (agg.query.isEmpty()) 0.55f else 1f), modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 20.dp))
        }
        if (agg.query.isEmpty()) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 14.dp, horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((title, words) in listOf("搜过的" to agg.history.items.take(8), "热搜" to agg.hotWords[""].orEmpty().map { it.text })) if (words.isNotEmpty()) {
                Text(title, fontSize = pt(15f), color = w(0.55f))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (k in words) TvItem("tvWord.$k", Modifier.height(42.dp), corner = 21.dp, onClick = { go(k) }) {
                        Text(k, fontSize = pt(16f), color = Color.White, maxLines = 1, modifier = Modifier.align(Alignment.Center).padding(horizontal = 18.dp))
                    }
                }
            }
        } else {
            Text(agg.status, fontSize = pt(14f), color = w(0.6f), modifier = Modifier.padding(top = 10.dp))
            LazyColumn(Modifier.fillMaxSize(), st.searchList, PaddingValues(vertical = 10.dp, horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(agg.results) { i, r ->
                    if (i >= agg.results.size - 5) LaunchedEffect(agg.results.size) { agg.loadMore() }
                    SongRow("tvResult.$i", r.song, r.platforms, if (st.focus["search"] == i.toString()) first else null, { st.focus["search"] = i.toString() }) {
                        val all = agg.results.map { it.song }; val name = "搜索「${agg.query}」"
                        play { vm.player.playQueue(all, i, name) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MinePage(vm: AppViewModel, agg: AggState, st: TvPickerState, first: FocusRequester) {
    val accounts by vm.accounts.collectAsState()
    LaunchedEffect(agg.platforms) { st.loadMine(agg.platforms) }
    val recent = agg.recentShown
    val keys = st.playlists.map { "${it.platform.tag}:${it.id}" }
    val want = st.focus["mine"]?.takeIf { it.startsWith("acc.") || it == "update" || it == "recent" && recent.isNotEmpty() || it in keys } ?: "acc.${agg.order.first()}"
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), st.mineGrid, PaddingValues(start = 28.dp, end = 28.dp, top = 14.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(span = { GridItemSpan(3) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (p in agg.order) {
                    val pl = Platform.fromTag(p) ?: continue; val acc = accounts[pl]; val id = "acc.$p"
                    TvItem("tvAccount.$p", Modifier.weight(1f).height(72.dp), if (want == id) first else null, fill = PlatformBrand.color(p).copy(alpha = 0.2f),
                        onFocus = { st.focus["mine"] = id }, onClick = { st.login = pl }) {
                        Column(Modifier.align(Alignment.CenterStart).padding(horizontal = 14.dp)) {
                            Text(PlatformBrand.name(p), fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                            Text(acc?.nickname ?: "扫码登录", fontSize = pt(13f), color = if (acc == null) CyanC else w(0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (recent.isNotEmpty()) item { Tile("tvRecent", "最近播放", "${recent.size} 首", recent.first().cover, if (want == "recent") first else null, { st.focus["mine"] = "recent" }) {
            st.focus.remove("list"); st.list = TvList("最近播放", recent) } }
        itemsIndexed(st.playlists) { i, p ->
            Tile("tvPlaylist.$i", p.name, "${PlatformBrand.short(p.platform.tag)} · ${p.trackCount} 首", p.cover, if (want == keys[i]) first else null, { st.focus["mine"] = keys[i] }) { st.open(p) }
        }
        if (st.loading) item(span = { GridItemSpan(3) }) { Text("正在读取歌单…", fontSize = pt(15f), color = w(0.6f)) }
        item(span = { GridItemSpan(3) }) { UpdateRow(if (want == "update") first else null) { st.focus["mine"] = "update" } }
    }
}

/** 版本更新：按确定检查，有新版接着下载、安装。 */
@Composable
private fun UpdateRow(focus: FocusRequester?, onFocus: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    TvItem("tvUpdate", Modifier.fillMaxWidth().height(60.dp), focus, grow = 1.01f, onFocus = onFocus, onClick = { me.rrmm.yinduo.service.ApkUpdate.start(ctx) }) {
        Row(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("版本更新", fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White)
            Text("当前 ${me.rrmm.yinduo.BuildConfig.VERSION_NAME}", fontSize = pt(13f), color = w(0.6f), modifier = Modifier.weight(1f))
            Text(me.rrmm.yinduo.service.ApkUpdate.status, fontSize = pt(14f), color = if (me.rrmm.yinduo.service.YinDuoUpdate.hasUpdate) CyanC else w(0.6f), maxLines = 1)
        }
    }
}

@Composable
private fun Tile(name: String, title: String, note: String, cover: String?, focus: FocusRequester?, onFocus: () -> Unit, onClick: () -> Unit) {
    TvItem(name, Modifier.height(84.dp), focus, onFocus = onFocus, onClick = onClick) {
        Row(Modifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CoverThumb(cover, 60f, round = false, corner = 9f)
            Column {
                Text(title, fontSize = pt(17f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(note, fontSize = pt(13f), color = w(0.6f), maxLines = 1)
            }
        }
    }
}

/** 登录：直接用手机版那几个扫码面板；已登录就给一个退出登录。 */
@Composable
private fun LoginPage(vm: AppViewModel, p: Platform, first: FocusRequester, close: () -> Unit) {
    val accounts by vm.accounts.collectAsState()
    val done = { vm.loggedIn(p); close() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(PlatformBrand.name(p.tag), fontSize = pt(24f), fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(bottom = 14.dp))
        val acc = accounts[p]
        if (acc != null) {
            Text("已登录：${acc.nickname}", fontSize = pt(18f), color = w(0.75f), modifier = Modifier.padding(top = 60.dp, bottom = 24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TvItem("tvLogin.back", Modifier.size(180.dp, 52.dp), first, onClick = close) { Text("返回", fontSize = pt(18f), color = Color.White, modifier = Modifier.align(Alignment.Center)) }
                // 遥控器容易误按：要按两次才真退
                var sure by remember { mutableStateOf(false) }
                TvItem("tvLogin.out", Modifier.size(220.dp, 52.dp), onClick = { if (sure) { vm.logout(p); close() } else sure = true }) { Text(if (sure) "再按一次确定退出" else "退出登录", fontSize = pt(18f), color = Color.White, modifier = Modifier.align(Alignment.Center)) }
            }
        } else Box(Modifier.width(460.dp).focusRequester(first).focusGroup()) {
            when (p) {
                Platform.QQ -> QQLoginPane(vm, done)
                Platform.QISHUI -> QishuiQRPane(vm, done)
                Platform.KUGOU -> KugouQRPane(vm, done)
                Platform.BODIAN -> BodianQRPane(vm, done)
                Platform.NETEASE -> NeteaseQRPane(vm, done)
            }
        }
    }
}
