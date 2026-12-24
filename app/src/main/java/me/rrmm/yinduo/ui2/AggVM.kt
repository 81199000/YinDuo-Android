package me.rrmm.yinduo.ui2

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rrmm.yinduo.data.AggMerge
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.data.MusicRepository.ArtistItem
import me.rrmm.yinduo.data.MusicRepository.Chart
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Song

/** 一首聚合歌：显示的版本 + 哪几家有 */
data class AggSong(val song: Song, val platforms: List<String>, val tier: Int = 0, val tierPlatform: String? = null)

/** 搜索历史（iOS YDSearchHistory：最多 20，新的在前，去重） */
class SearchHistory(ctx: Context) {
    private val sp = ctx.getSharedPreferences("yd_agg", Context.MODE_PRIVATE)
    val items = mutableStateListOf<String>().apply { addAll(sp.getString("history", "")!!.split('\n').filter { it.isNotBlank() }) }
    private fun save() = sp.edit().putString("history", items.joinToString("\n")).apply()
    fun add(k: String) { items.remove(k); items.add(0, k); while (items.size > 20) items.removeAt(items.size - 1); save() }
    fun remove(k: String) { items.remove(k); save() }
    fun clear() { items.clear(); save() }
}

/**
 * 聚合页状态（iOS YDAggCore / YDAggSearch 的安卓对应）。
 * 默认平台顺序 = iOS MusicProvider.allCases：网易云、QQ、酷狗、汽水、波点。
 */
class AggState(ctx: Context, private val repo: MusicRepository, private val scope: CoroutineScope) {
    var platforms by mutableStateOf<List<String>>(emptyList())
        private set

    // ---------------- 平台顺序 / 开关（iOS AggregateMode.order / disabledProviders，同键名） ----------------
    private val modeSp = ctx.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)
    var order by mutableStateOf(normalizedOrder(modeSp.getString("music.aggregate.providerOrder", "")!!.split(',')))
        private set
    var disabled by mutableStateOf(modeSp.getString("music.aggregate.disabledProviders", "")!!.split(',').filter { it.isNotEmpty() }.toSet())
        private set
    private var loggedIn: Set<String> = emptySet()
    private fun normalizedOrder(saved: List<String>) = saved.filter { it in ALL } .distinct() + ALL.filter { it !in saved }
    fun isEnabled(p: String) = p !in disabled
    fun isLoggedIn(p: String) = p in loggedIn
    fun rank(p: String) = order.indexOf(p)
    /** 已登录 + 开着的平台，按用户顺序（iOS YDAggCore.platforms）。 */
    fun setLoggedIn(tags: Set<String>) { loggedIn = tags; rebuild() }
    fun reorder(next: List<String>) {
        order = normalizedOrder(next); modeSp.edit().putString("music.aggregate.providerOrder", order.joinToString(",")).apply(); rebuild()
    }
    fun move(from: String, onto: String) {
        if (from == onto) return
        val l = order.toMutableList(); val to = l.indexOf(onto); l.remove(from); l.add(to, from); reorder(l)
    }
    fun setEnabled(p: String, on: Boolean) {
        disabled = if (on) disabled - p else disabled + p
        modeSp.edit().putString("music.aggregate.disabledProviders", disabled.sorted().joinToString(",")).apply(); rebuild()
    }
    private fun rebuild() { val next = order.filter { it in loggedIn && isEnabled(it) }; if (next != platforms) platforms = next }

    // ---------------- 收藏专辑 / 关注歌手（iOS AggregateCollections：各家并排加载，5 分钟内不重复拉，force 例外） ----------------
    data class Library(val albums: List<MusicRepository.AlbumItem> = emptyList(), val artists: List<ArtistItem> = emptyList(), val error: String? = null)
    val libraries = mutableStateMapOf<String, Library>()
    var albums by mutableStateOf<List<AggMerge.Collected<MusicRepository.AlbumItem>>>(emptyList())
        private set
    var artists by mutableStateOf<List<AggMerge.Collected<ArtistItem>>>(emptyList())
        private set
    var collectionsLoading by mutableStateOf(false)
        private set
    private val gateAt = HashMap<String, Long>()

    suspend fun refreshCollections(force: Boolean = false) {
        libraries.keys.filter { it !in platforms }.forEach { libraries.remove(it); gateAt.remove(it) }
        rebuildCollections()
        val due = platforms.filter { force || System.currentTimeMillis() - (gateAt[it] ?: 0) > 300_000 }
        if (due.isEmpty()) return
        collectionsLoading = true
        due.map { p -> scope.async {
            val pl = platformOf(p)
            val a = runCatching { repo.likedAlbums(pl) }; val r = runCatching { repo.likedArtists(pl) }
            val err = (a.exceptionOrNull() ?: r.exceptionOrNull())?.let { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if ((e as? me.rrmm.yinduo.net.ApiException)?.code in setOf(1000, 4000, 104400, 104401)) "QQ 音乐登录已过期，请重新扫码登录" else "收藏加载失败，请重试"
            }
            if (p !in platforms) return@async
            val old = libraries[p] ?: Library()
            libraries[p] = Library(a.getOrNull() ?: old.albums, r.getOrNull() ?: old.artists, err)
            if (err == null) gateAt[p] = System.currentTimeMillis()
            rebuildCollections()
        } }.awaitAll()
        collectionsLoading = false
    }

    private fun rebuildCollections() {
        val src = platforms.mapNotNull { p -> libraries[p]?.let { p to it } }
        albums = AggMerge.mergeCollected(src.map { it.first to it.second.albums }, { AggMerge.albumIdentity(it.name, it.artist, it.size) },
            { it.id }, { !it.cover.isNullOrEmpty() })
        artists = AggMerge.mergeCollected(src.map { it.first to it.second.artists }, { AggMerge.artistIdentity(it.name) },
            { it.id }, { !it.cover.isNullOrEmpty() })
    }

    // ---------------- 云端最近播放：本机没记录时用各平台的（iOS loadCloudRecent） ----------------
    var cloudRecent by mutableStateOf<List<Song>>(emptyList())
        private set
    val recentShown: List<Song> get() = recent.ifEmpty { cloudRecent }
    val recentIsLocal: Boolean get() = recent.isNotEmpty() || cloudRecent.isEmpty()
    suspend fun loadCloudRecent() {
        val all = platforms.map { p -> scope.async { runCatching { repo.cloudRecent(platformOf(p)) }.getOrDefault(emptyList()) } }.awaitAll().flatten()
        val seen = HashSet<String>()
        cloudRecent = all.sortedByDescending { it.first }.map { it.second }.filter { seen.add(it.key) }.take(100)
    }
    /** 搜索 / 歌手用：没登录时网易云游客接口也能搜能放，退到网易云（安卓保留旧版能力） */
    val searchPlatforms: List<String> get() = platforms.ifEmpty { listOf("netease") }
    val guest: Boolean get() = platforms.isEmpty()
    val history = SearchHistory(ctx)
    /** 最近播放（iOS YDAggMine.recordPlay：本机记录，新的在前，最多 200） */
    var recent by mutableStateOf<List<Song>>(emptyList())
    fun recordPlay(s: Song) { recent = (listOf(s) + recent.filter { it.key != s.key }).take(200) }

    companion object { val ALL = listOf("netease", "qq", "kugou", "qishui", "bodian") }

    fun platformOf(tag: String) = Platform.entries.first { it.tag == tag }
    fun name(tag: String) = PlatformBrand.coreName(tag)
    private fun order(tag: String) = searchPlatforms.indexOf(tag).let { if (it < 0) 99 else it }

    // ---------------- 搜索 ----------------
    val hotWords = mutableStateMapOf<String, List<AggMerge.Word>>()
    val charts = mutableStateMapOf<String, List<Chart>>()
    val chartPick = mutableStateMapOf<String, Int>()
    val chartSongs = mutableStateMapOf<String, List<AggSong>>()
    val chartError = mutableStateMapOf<String, String>()
    var suggestions by mutableStateOf<List<AggMerge.Word>>(emptyList())
    var query by mutableStateOf("")
    var results by mutableStateOf<List<AggSong>>(emptyList())
    var searching by mutableStateOf(false)
    var status by mutableStateOf("")
    private var searchJob: Job? = null
    private var suggestJob: Job? = null

    private suspend fun <T> each(ps: List<String>, f: suspend (Platform) -> T): List<Pair<String, T?>> =
        ps.map { p -> scope.async { p to withTimeoutOrNull(12_000) { runCatching { f(platformOf(p)) }.getOrNull() } } }.awaitAll()

    fun loadEmptyState(sc: String) {
        val ps = if (sc.isEmpty()) searchPlatforms else listOf(sc)
        if (hotWords[sc] == null) scope.launch {
            val lists = each(ps) { repo.hotWords(it) }.map { it.first to (it.second ?: emptyList()) }
            hotWords[sc] = AggMerge.interleave(lists).take(if (sc.isEmpty()) 20 else 10)
        }
        for (p in ps) if (charts[p] == null) loadCharts(p)
    }

    fun loadCharts(p: String, force: Boolean = false) {
        if (force) { charts.remove(p); chartError.remove(p) }
        scope.launch {
            val r = runCatching { repo.charts(platformOf(p)) }
            r.onSuccess { list -> charts[p] = list; chartError.remove(p); list.firstOrNull()?.let { loadChartSongs(it) } }
                .onFailure { chartError[p] = "榜单没拉到" }
        }
    }

    fun chartKey(c: Chart) = "${c.platform.tag}:${c.id}"
    fun loadChartSongs(c: Chart) {
        val k = chartKey(c); if (chartSongs[k] != null) return
        scope.launch { chartSongs[k] = runCatching { repo.chartSongs(c) }.getOrDefault(emptyList()).map { AggSong(it, listOf(c.platform.tag)) } }
    }

    fun suggest(keyword: String, sc: String) {
        suggestJob?.cancel()
        val k = keyword.trim()
        if (k.isEmpty() || k == query) { suggestions = emptyList(); return }
        suggestJob = scope.launch {
            delay(280)
            val ps = if (sc.isEmpty()) searchPlatforms else listOf(sc)
            val lists = each(ps) { repo.suggest(it, k, 6) }.map { it.first to (it.second ?: emptyList()) }
            suggestions = AggMerge.interleave(lists).take(12)
        }
    }

    fun search(keyword: String, sc: String) {
        val k = keyword.trim(); if (k.isEmpty()) return
        history.add(k)
        query = k; results = emptyList(); searching = true
        status = if (sc.isEmpty()) "${searchPlatforms.size} 个平台一起搜…" else "搜${name(sc)}…"
        searchJob?.cancel()
        searchJob = scope.launch {
            val ps = if (sc.isEmpty()) searchPlatforms else listOf(sc)
            val got = each(ps) { repo.search(it, k) }
            val failed = got.filter { it.second.isNullOrEmpty() }.map { it.first }
            val hits = got.flatMap { (p, songs) -> songs.orEmpty().mapIndexed { i, s -> AggMerge.Hit(s, i, order(p)) } }
            results = AggMerge.merge(hits).map { AggSong(it.shown, it.platforms, it.best?.maxTier ?: 0, it.best?.platform?.tag) }
            pageOffset = 0; searchScope = sc
            hasMore = results.isNotEmpty() && got.any { (it.second?.size ?: 0) >= 30 }
            searching = false
            val tail = if (failed.isEmpty()) "" else "（${failed.joinToString("、") { name(it) }}没给结果或超时）"
            status = when {
                results.isEmpty() -> "没搜到$tail"
                sc.isEmpty() -> "${searchPlatforms.size} 家合并去重 · ${results.size} 首$tail"
                else -> "${name(sc)} · ${results.size} 首"
            }
        }
    }

    /** 还有下一页（iOS hasMore）：上一页至少有一家给满 30 首。 */
    var hasMore by mutableStateOf(false); private set
    private var pageOffset = 0
    private var searchScope = ""

    /** 滑到底加载下一页（iOS aggLoadMore）：各家拿下一页再合并，已有的不重复。 */
    fun loadMore() {
        if (searching || !hasMore || query.isEmpty()) return
        val k = query; val sc = searchScope; val off = pageOffset + 30
        searching = true
        searchJob = scope.launch {
            val ps = if (sc.isEmpty()) searchPlatforms else listOf(sc)
            val got = each(ps) { repo.search(it, k, off) }
            val hits = got.flatMap { (p, songs) -> songs.orEmpty().mapIndexed { i, s -> AggMerge.Hit(s, i, order(p)) } }
            val have = results.map { it.song.key }.toHashSet()
            val page = AggMerge.merge(hits).map { AggSong(it.shown, it.platforms, it.best?.maxTier ?: 0, it.best?.platform?.tag) }.filter { it.song.key !in have }
            results = results + page
            android.util.Log.i("YinDuo", "搜索翻页 offset=$off 新增=${page.size} 共=${results.size} 各家=${got.joinToString { "${it.first}:${it.second?.size}" }}")
            pageOffset = off
            hasMore = page.isNotEmpty() && got.any { (it.second?.size ?: 0) >= 30 }
            searching = false
            val failed = got.filter { it.second == null }.map { it.first }
            val tail = if (failed.isEmpty()) "" else "（${failed.joinToString("、") { name(it) }}没给结果或超时）"
            status = if (sc.isEmpty()) "${searchPlatforms.size} 家合并去重 · ${results.size} 首$tail" else "${name(sc)} · ${results.size} 首"
        }
    }

    fun clearResults() { searchJob?.cancel(); query = ""; results = emptyList(); status = ""; searching = false; hasMore = false }

    // ---------------- 歌手 ----------------
    val hotArtists = mutableStateMapOf<String, List<AggArtist>>()
    var artistQuery by mutableStateOf("")
    var artistResults by mutableStateOf<List<AggArtist>?>(null)
    var artistSearching by mutableStateOf(false)
    val artistSongs = mutableStateMapOf<String, List<AggSong>>()

    /** 同名歌手合成一个（iOS SearchIdentity.artist：名字拼写相交，装饰名不合并） */
    data class AggArtist(val name: String, val cover: String?, val members: List<ArtistItem>) {
        val id get() = members.joinToString("|") { "${it.platform.tag}:${it.id}" }
        val platforms get() = members.map { it.platform.tag }
    }

    private fun mergeArtists(lists: List<Pair<String, List<ArtistItem>>>): List<AggArtist> {
        val decorated = Regex("[\\p{So}]|[\\p{IsHan}][.。·,，'~_\\-]+\\s*$")
        val out = ArrayList<Pair<Set<String>?, MutableList<ArtistItem>>>()
        val longest = lists.maxOfOrNull { it.second.size } ?: 0
        for (i in 0 until longest) for ((_, l) in lists) {
            val a = l.getOrNull(i) ?: continue
            val keys = if (decorated.containsMatchIn(a.name)) null else AggMerge.artistKeys(a.name)
            val g = if (keys == null) null else out.firstOrNull { g -> g.first != null && g.first!!.intersect(keys).isNotEmpty() && g.second.none { it.platform == a.platform } }
            if (g != null) g.second += a else out += keys to mutableListOf(a)
        }
        return out.map { (_, m) -> val s = m.sortedBy { order(it.platform.tag) }; AggArtist(s[0].name, s.firstNotNullOfOrNull { it.cover }, s) }
    }

    /** 聚合热门里没拉到的那几家（iOS mergedHotArtists.failed） */
    var hotFailed by mutableStateOf<List<String>>(emptyList())
        private set
    private var hotFor: List<String>? = null
    private var hotJob: kotlinx.coroutines.Job? = null

    /** 聚合热门：各家默认榜按名次交错合并，全留不截断。开关 / 换顺序、或上次有哪家没拉到，就重新拉。 */
    fun loadHotArtists() {
        // 有热门榜的只有这三家；榜单不用登录，所以按开关取、不看登录（iOS order.filter supports(.topArtists) && isEnabled）
        val ps = order.filter { isEnabled(it) && it in setOf("netease", "qq", "kugou") }
        if (hotFor == ps && (hotJob?.isActive == true || (hotFailed.isEmpty() && !hotArtists[""].isNullOrEmpty()))) return
        hotFor = ps; hotJob?.cancel()
        hotJob = scope.launch {
            val got = each(ps) { repo.hotArtists(it) }
            hotFailed = got.filter { it.second == null }.map { it.first }
            hotArtists[""] = mergeArtists(got.map { it.first to (it.second ?: emptyList()) })
            android.util.Log.i("YinDuo", "热门歌手 合并=${hotArtists[""]?.size} 各家=${got.joinToString { "${it.first}:${it.second?.size}" }}")
        }
    }

    fun searchArtists(k: String, sc: String) {
        val q = k.trim(); if (q.isEmpty()) { artistResults = null; artistQuery = ""; return }
        artistQuery = q; artistSearching = true
        scope.launch {
            val ps = if (sc.isEmpty()) searchPlatforms else listOf(sc)
            artistResults = mergeArtists(each(ps) { repo.searchArtists(it, q) }.map { it.first to (it.second ?: emptyList()) })
            artistSearching = false
        }
    }

    /** 歌曲菜单「去歌手页」：各家搜这个名字，同名的合成一个。 */
    suspend fun findArtist(name: String): AggArtist? {
        val all = mergeArtists(each(searchPlatforms) { repo.searchArtists(it, name) }.map { it.first to (it.second ?: emptyList()) })
        return all.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: all.firstOrNull()
    }

    // ---- 关注 / 常听 / 单家筛选热门（iOS AggArtistPage followedBlock / oftenBlock / filterBar） ----

    /** 我关注的：聚合 = 各家关注合并；单家 = 这家原样。 */
    fun followedArtists(sc: String): List<AggArtist> =
        if (sc.isEmpty()) artists.map { c -> val m = c.members.map { it.second }.sortedBy { order(it.platform.tag) }; AggArtist(c.shown.name, m.firstNotNullOfOrNull { it.cover }, m) }
        else libraries[sc]?.artists.orEmpty().map { AggArtist(it.name, it.cover, listOf(it)) }

    fun followErrors(sc: String): List<Pair<String, String>> =
        (if (sc.isEmpty()) platforms else listOf(sc)).mapNotNull { p -> libraries[p]?.error?.let { p to it } }

    /** 常听：最近播放里出现最多的歌手（合唱拆开算，一样多时最近的在前），前 10。 */
    data class Often(val name: String, val count: Int, val cover: String?)
    fun artistOften(): List<Often> {
        val count = LinkedHashMap<String, Int>(); val cover = HashMap<String, String>()
        for (s in recentShown) {
            val names = s.artists.flatMap { it.name.split('/', '、', ',', '，', '&') }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            for (n in names) { count[n] = (count[n] ?: 0) + 1; if (cover[n] == null) s.cover?.let { cover[n] = it } }
        }
        return count.entries.withIndex().sortedWith(compareByDescending<IndexedValue<Map.Entry<String, Int>>> { it.value.value }.thenBy { it.index })
            .take(10).map { Often(it.value.key, it.value.value, cover[it.value.key]) }
    }

    data class HotPage(val list: List<AggArtist>, val more: Boolean, val page: Int, val error: String? = null)
    val hotFiltered = mutableStateMapOf<String, HotPage>()
    var hotLoadingMore by mutableStateOf(false)
        private set
    fun artistFilters(p: String) = Platform.entries.firstOrNull { it.tag == p }?.let { repo.artistFilters(it) } ?: MusicRepository.Filters(emptyList(), emptyList())

    /** 单家热门歌手一页（iOS hotArtists(area:sex:page:)，滑到底 more=true 翻下一页）。 */
    fun loadHotFiltered(p: String, area: Int?, sex: Int?, more: Boolean = false) {
        if (Platform.entries.none { it.tag == p }) return
        val k = "$p|$area|$sex"; val cur = hotFiltered[k]
        if (!more && cur != null) return
        if (more && (cur == null || !cur.more || hotLoadingMore)) return
        val page = if (more) cur!!.page + 1 else 1
        hotLoadingMore = more
        scope.launch {
            val got = withTimeoutOrNull(12_000) { runCatching { repo.hotArtistsPage(platformOf(p), area, sex, page) }.getOrNull() }
            val have = cur?.list.orEmpty(); val ids = have.map { it.id }.toHashSet()
            hotFiltered[k] = if (got == null) (cur?.copy(more = false) ?: HotPage(emptyList(), false, 1, "热门歌手没拉到，下拉或换个筛选再试"))
                else HotPage(have + got.first.map { AggArtist(it.name, it.cover, listOf(it)) }.filter { it.id !in ids }, got.second, page)
            hotLoadingMore = false
        }
    }

    // ---- 歌手详情（iOS AggArtistDetailView）：简介 / 专辑 / 相似 / 别家版本 / 关注 ----
    data class ArtistInfo(val brief: String, val albums: List<MusicRepository.ArtistAlbumItem>, val similar: List<AggArtist>)
    val artistInfo = mutableStateMapOf<String, ArtistInfo>()

    fun loadArtistInfo(m: ArtistItem) {
        val k = "${m.platform.tag}:${m.id}"; if (artistInfo[k] != null) return
        scope.launch {
            val b = scope.async { withTimeoutOrNull(12_000) { runCatching { repo.artistBrief(m) }.getOrNull() }.orEmpty() }
            val al = scope.async { withTimeoutOrNull(12_000) { runCatching { repo.artistAlbums(m) }.getOrNull() }.orEmpty() }
            val si = scope.async { withTimeoutOrNull(12_000) { runCatching { repo.similarArtists(m) }.getOrNull() }.orEmpty() }
            artistInfo[k] = ArtistInfo(b.await(), al.await(), si.await().map { AggArtist(it.name, it.cover, listOf(it)) })
        }
    }

    /** 这位歌手在别家的版本（iOS availablePlatforms / version(on:)）：按名字搜，同名优先。 */
    suspend fun artistVersions(a: AggArtist): AggArtist {
        val missing = searchPlatforms.filter { p -> a.members.none { it.platform.tag == p } }
        if (missing.isEmpty()) return a
        val keys = AggMerge.artistKeys(a.name)
        val found = each(missing) { repo.searchArtists(it, a.name) }.mapNotNull { (_, l) ->
            l?.firstOrNull { it.name.equals(a.name, true) } ?: l?.firstOrNull { keys.isNotEmpty() && AggMerge.artistKeys(it.name).intersect(keys).isNotEmpty() }
        }
        return a.copy(members = (a.members + found).sortedBy { order(it.platform.tag) })
    }

    /** 在哪几家已关注（按 ID 或同名判断）。 */
    fun followedOn(a: AggArtist): List<String> = platforms.filter { p ->
        val lib = libraries[p]?.artists ?: return@filter false
        val mine = a.members.firstOrNull { it.platform.tag == p }
        lib.any { (mine != null && it.id == mine.id) || it.name.equals(a.name, true) }
    }

    /** 关注同步到给定的各家；返回 平台 → 失败原因（成功为空串）。成功的先改本地，再后台强刷关注列表。 */
    suspend fun setFollowedEverywhere(a: AggArtist, follow: Boolean, targets: List<String>): Map<String, String> {
        val res = LinkedHashMap<String, String>()
        val found = HashMap<String, MusicRepository.ArtistItem>()
        for (p in targets) {
            var m = a.members.firstOrNull { it.platform.tag == p }
            if (m == null) {
                // 进详情时没补到这家版本——当场再按名字搜一次；搜索本身失败要如实说原因（汽水搜索依赖签名服务），别一律说没找到
                val keys = AggMerge.artistKeys(a.name)
                val got = try {
                    withTimeoutOrNull(12_000) { repo.searchArtists(platformOf(p), a.name) } ?: throw Exception("搜索超时")
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    res[p] = "这家搜不到歌手：${e.message ?: "搜索失败"}"; continue
                }
                m = got.firstOrNull { it.name.equals(a.name, true) }
                    ?: got.firstOrNull { keys.isNotEmpty() && AggMerge.artistKeys(it.name).intersect(keys).isNotEmpty() }
                if (m == null) { res[p] = "没在这家找到这位歌手"; continue }
                found[p] = m
            }
            res[p] = try {
                withTimeoutOrNull(15_000) { repo.setArtistFollowed(m, follow); true } ?: throw Exception("请求超时")
                ""
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e.message ?: "失败" }
        }
        for ((p, why) in res) if (why.isEmpty()) {
            val m = found[p] ?: a.members.first { it.platform.tag == p }; val old = libraries[p] ?: Library()
            libraries[p] = old.copy(artists = if (follow) listOf(m) + old.artists.filter { it.id != m.id }
                else old.artists.filter { it.id != m.id && !it.name.equals(a.name, true) })
        }
        rebuildCollections()
        scope.launch { delay(1500); refreshCollections(force = true) }
        return res
    }

    suspend fun albumSongs(a: MusicRepository.AlbumItem): Result<List<Song>> =
        withTimeoutOrNull(15_000) { runCatching { repo.albumSongs(a) } } ?: Result.failure(Exception("请求超时"))

    fun loadArtistSongs(a: AggArtist) {
        if (artistSongs[a.id] != null) return
        scope.launch {
            val got = a.members.map { m -> scope.async { m.platform.tag to runCatching { repo.artistSongs(m) }.getOrDefault(emptyList()) } }.awaitAll()
            val hits = got.flatMap { (p, l) -> l.mapIndexed { i, s -> AggMerge.Hit(s, i, order(p)) } }
            artistSongs[a.id] = AggMerge.merge(hits).map { AggSong(it.shown, it.platforms, it.best?.maxTier ?: 0, it.best?.platform?.tag) }
        }
    }
}
