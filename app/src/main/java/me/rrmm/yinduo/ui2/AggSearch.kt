package me.rrmm.yinduo.ui2

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rrmm.yinduo.model.Song

/** iOS AggSearchPage：范围栏 → 搜索框 → 空态（历史 / 热搜 / 各家热歌榜）| 联想 | 结果 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AggSearchPage(agg: AggState, playingKey: String?, onPlay: (List<Song>, Int, String) -> Unit, goMine: () -> Unit) {
    val columns = LocalPanelColumns.current
    var scope by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf(agg.query) }
    var editingHistory by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val typing = keyword.trim().let { it.isNotEmpty() && it != agg.query }

    LaunchedEffect(scope, agg.platforms) { agg.loadEmptyState(scope) }
    LaunchedEffect(keyword, scope) {
        agg.suggest(keyword, scope)
        if (keyword.isBlank()) agg.clearResults()
    }
    LaunchedEffect(agg.platforms) { if (scope.isNotEmpty() && scope !in agg.platforms) scope = "" }

    fun run(t: String) {
        val k = t.trim(); if (k.isEmpty()) return
        focus.clearFocus(); editingHistory = false
        if (keyword != k) keyword = k
        agg.search(k, scope)
    }
    fun play(list: List<AggSong>, i: Int, name: String = "搜索 · ${agg.query}") = onPlay(list.map { it.song }, i, name)

    Column(Modifier.fillMaxSize()) {
        AggScopeTabs(scope, agg.platforms) { id -> scope = id; if (agg.query.isNotEmpty()) agg.search(agg.query, id) }
        GlassField(keyword, { keyword = it },
            if (scope.isEmpty()) "搜歌名 / 歌手（${agg.platforms.size} 个平台一起搜）" else "只搜${agg.name(scope)}",
            onSubmit = { run(keyword) }, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp))
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            when {
                // 一家都没登录：和 iOS 一样只给登录提示
                agg.guest -> item { AggLoginHint(goMine) }
                typing -> {
                    val k = keyword.trim()
                    item { Spacer(Modifier.height(6.dp)) }
                    item { SuggestRow(k, emptyList(), true) { run(k) } }
                    for (wd in agg.suggestions.filter { it.text != k })
                        item { SuggestRow(wd.text, if (scope.isEmpty()) wd.platforms else emptyList(), false) { run(wd.text) } }
                }
                agg.query.isNotEmpty() -> {
                    if (agg.status.isNotEmpty()) item { Footnote(agg.status, Modifier.padding(top = 8.dp)) }
                    if (agg.results.isNotEmpty()) item {
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (scope.isEmpty()) Text("色点 = 哪几家有 · 小标 = 已知最高音质", fontSize = pt(11f), color = w(0.45f))
                            Spacer(Modifier.weight(1f))
                            Text("全部播放", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC,
                                modifier = Modifier.tap { play(agg.results, 0) })
                        }
                    }
                    item { Spacer(Modifier.height(4.dp)) }
                    val rows = agg.results.chunked(columns)   // 内屏两列（iOS LazyVGrid count: columns）
                    itemsIndexed(rows, key = { _, r -> r.first().song.key }) { n, r ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            r.forEachIndexed { k, s -> Box(Modifier.weight(1f)) {
                                AggSongRow(s.song, null, s.song.key == playingKey, s.platforms, scope.isEmpty(), s.tier, s.tierPlatform) { play(agg.results, n * columns + k) }
                            } }
                            repeat(columns - r.size) { Spacer(Modifier.weight(1f)) }
                        }
                        if (n == rows.size - 1) LaunchedEffect(agg.results.size) { agg.loadMore() }
                    }
                    if (agg.searching) item { Spinner() }
                }
                else -> {
                    // 搜索历史
                    if (agg.history.items.isNotEmpty()) {
                        item {
                            Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("搜索历史", fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
                                Spacer(Modifier.weight(1f))
                                if (editingHistory) {
                                    Text("全部清空", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = RedC.copy(alpha = 0.9f),
                                        modifier = Modifier.tap { agg.history.clear(); editingHistory = false })
                                    Text("完成", fontSize = pt(13f), fontWeight = FontWeight.SemiBold, color = CyanC,
                                        modifier = Modifier.padding(start = 12.dp).tap { editingHistory = false })
                                } else Icon(Icons.Outlined.Delete, null, tint = w(0.6f), modifier = Modifier.size(18.dp).tap { editingHistory = true })
                            }
                        }
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (h in agg.history.items) HistoryChip(h, editingHistory) { if (editingHistory) agg.history.remove(h) else run(h) }
                            }
                        }
                    }
                    // 热门搜索：两列
                    item { SectionHeader(if (scope.isEmpty()) "热门搜索 · 各家合并" else "热门搜索") }
                    val words = agg.hotWords[scope]
                    if (words.isNullOrEmpty()) item { Text(if (words == null) "加载中…" else "这家暂时没给热搜词", fontSize = pt(13f), color = w(0.5f)) }
                    else for (r in words.indices step 2) item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (i in r until minOf(r + 2, words.size)) HotWord(i, words[i], scope.isEmpty(), Modifier.weight(1f)) { run(words[i].text) }
                            if (r + 1 >= words.size) Spacer(Modifier.weight(1f))
                        }
                    }
                    // 各家热歌榜
                    val ps = if (scope.isEmpty()) agg.searchPlatforms else listOf(scope)
                    for (p in ps) {
                        item {
                            Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (scope.isEmpty()) Box(Modifier.size(8.dp).background(PlatformBrand.color(p), CircleShape))
                                Text(if (scope.isEmpty()) "${agg.name(p)} · 热歌榜" else "热歌榜", fontSize = pt(17f), fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                        item { ChartBody(agg, p, scope.isEmpty(), playingKey) { l, i, n -> play(l, i, n) } }
                    }
                    item { Spacer(Modifier.height(12.dp)) }
                }
            }
        }
    }
}

@Composable
private fun ChartBody(agg: AggState, p: String, all: Boolean, playingKey: String?, play: (List<AggSong>, Int, String) -> Unit) {
    val err = agg.chartError[p]; val list = agg.charts[p]
    when {
        err != null -> Row(Modifier.tap { agg.loadCharts(p, force = true) }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(Icons.Filled.Refresh, null, tint = w(0.6f), modifier = Modifier.size(14.dp))
            Text("$err，点这里重试", fontSize = pt(13f), color = w(0.6f))
        }
        !list.isNullOrEmpty() -> Column {
            val pick = minOf(agg.chartPick[p] ?: 0, list.size - 1)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                list.forEachIndexed { i, c -> GlassChip(c.name, i == pick, PlatformBrand.color(p).copy(alpha = 0.45f)) { agg.chartPick[p] = i } }
            }
            val chart = list[pick]
            val songs = agg.chartSongs[agg.chartKey(chart)]
            LaunchedEffect(chart.id) { agg.loadChartSongs(chart) }
            if (songs != null) {
                val shown = songs.take(if (all) 5 else 10)
                Column(Modifier.padding(top = 6.dp)) {
                    shown.forEachIndexed { i, s -> AggSongRow(s.song, i, s.song.key == playingKey) { play(shown, i, "${agg.name(p)} · ${chart.name}") } }
                }
                if (songs.isEmpty()) Footnote("这个榜暂时没拉到歌", Modifier.padding(top = 8.dp))
            } else Spinner()
        }
        list != null -> Text("这家没有榜单", fontSize = pt(13f), color = w(0.5f))
        else -> Spinner()
    }
}

@Composable
private fun SuggestRow(text: String, platforms: List<String>, bold: Boolean, onTap: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().height(44.dp).tap(onTap), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Search, null, tint = w(0.45f), modifier = Modifier.size(15.dp))
            Text(text, fontSize = pt(15f), fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
                color = if (bold) CyanC else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            AggDots(platforms, 6f)
            Icon(Icons.AutoMirrored.Filled.CallMade, null, tint = w(0.35f), modifier = Modifier.size(14.dp).rotate(-90f))
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(w(0.08f)))
    }
}

@Composable
private fun HotWord(i: Int, wd: me.rrmm.yinduo.data.AggMerge.Word, dots: Boolean, modifier: Modifier, onTap: () -> Unit) {
    Row(modifier.height(32.dp).tap(onTap), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${i + 1}", fontSize = pt(14f), fontWeight = FontWeight.ExtraBold, color = if (i < 3) OrangeC else w(0.4f), modifier = Modifier.width(20.dp))
        Text(wd.text, fontSize = pt(14f), fontWeight = if (i < 3) FontWeight.SemiBold else FontWeight.Normal, color = Color.White,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (dots) AggDots(wd.platforms, 6f)
    }
}

@Composable
private fun HistoryChip(text: String, deletable: Boolean, onTap: () -> Unit) {
    Row(Modifier.height(30.dp).glassIn(CircleShape).tap(onTap).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(text, fontSize = pt(13f), fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (deletable) Icon(Icons.Filled.Close, null, tint = w(0.6f), modifier = Modifier.size(11.dp))
    }
}
