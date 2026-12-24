package me.rrmm.yinduo.data

import me.rrmm.yinduo.model.Account
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.model.StreamInfo
import me.rrmm.yinduo.lyric.LyricLine
import me.rrmm.yinduo.lyric.LyricParser
import me.rrmm.yinduo.net.KeyValueStore
import me.rrmm.yinduo.netease.NeteaseApi
import me.rrmm.yinduo.netease.NeteaseClient
import me.rrmm.yinduo.qq.QQMusicApi
import me.rrmm.yinduo.qishui.QishuiApi
import kotlinx.coroutines.async

/** 各平台统一入口，界面只跟它说话。 */
class MusicRepository(store: KeyValueStore) {
    val netease = NeteaseApi(NeteaseClient(store))
    val qq = QQMusicApi(store)
    val qishui = QishuiApi(store)
    val kugou = me.rrmm.yinduo.kugou.KugouApi(store)
    val bodian = me.rrmm.yinduo.bodian.BodianApi(store)

    fun isLoggedIn(p: Platform) = when (p) {
        Platform.NETEASE -> netease.client.isLoggedIn
        Platform.QQ -> qq.isLoggedIn
        Platform.KUGOU -> kugou.isLoggedIn
        Platform.BODIAN -> bodian.isLoggedIn
        Platform.QISHUI -> qishui.isLoggedIn
    }

    suspend fun account(p: Platform): Account? = when (p) {
        Platform.NETEASE -> if (netease.client.isLoggedIn) netease.account() else null
        Platform.QQ -> if (qq.isLoggedIn) qq.account() else null
        Platform.KUGOU -> kugou.account()
        Platform.BODIAN -> bodian.account()
        Platform.QISHUI -> qishui.account()
    }

    suspend fun logout(p: Platform) = when (p) {
        Platform.NETEASE -> netease.logout()
        Platform.QQ -> qq.logout()
        Platform.KUGOU -> kugou.logout()
        Platform.BODIAN -> bodian.logout()
        Platform.QISHUI -> qishui.logout()
    }.also { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { me.rrmm.yinduo.player.WarmCache.purge(p) } }

    /** 搜歌；offset 翻页（iOS AggregateSearch offset）。汽水是游标翻页，多拉一截再切掉前面。 */
    suspend fun search(p: Platform, keyword: String, offset: Int = 0): List<Song> = when (p) {
        Platform.NETEASE -> netease.search(keyword, 30, offset)
        Platform.QQ -> qq.search(keyword, 30, offset / 30 + 1)
        Platform.KUGOU -> kugou.search(keyword, 30, offset)
        Platform.BODIAN -> bodian.search(keyword, 30, offset)
        Platform.QISHUI -> qishui.search(keyword, offset + 30).drop(offset)
    }

    /** 日推：网易云登录后是真日推，未登录退化成热歌；QQ 用榜单按天打散。 */
    suspend fun daily(p: Platform): List<Song> = when (p) {
        Platform.NETEASE -> if (netease.client.isLoggedIn) netease.dailySongs() else netease.playlistSongs("3778678").take(50)
        Platform.QQ -> qq.recommendSongs(40)
        Platform.KUGOU -> kugou.dailySongs()
        Platform.BODIAN -> bodian.dailySongs()
        Platform.QISHUI -> qishui.charts().firstOrNull()?.let { qishui.chartSongs(it.id) }.orEmpty().take(50)
    }

    suspend fun playlists(p: Platform): List<PlaylistInfo> = when (p) {
        Platform.NETEASE -> netease.account()?.let { netease.userPlaylists(it.uid) } ?: emptyList()
        Platform.QQ -> qq.userPlaylists()
        Platform.KUGOU -> if (kugou.isLoggedIn) kugou.userPlaylists() else emptyList()
        Platform.BODIAN -> if (bodian.isLoggedIn) bodian.userPlaylists() else emptyList()
        Platform.QISHUI -> qishui.userPlaylists()
    }

    suspend fun playlistSongs(pl: PlaylistInfo): List<Song> = when (pl.platform) {
        Platform.NETEASE -> netease.playlistSongs(pl.id)
        Platform.QQ -> if (pl.id == QQMusicApi.LIKED_ID) qq.likedSongs() else qq.playlistSongs(pl.id)
        Platform.KUGOU -> kugou.playlistSongs(pl.id)
        Platform.BODIAN -> bodian.playlistSongs(pl.id)
        Platform.QISHUI -> qishui.playlistSongs(pl.id)
    }

    /**
     * 取流（iOS autoBorrow）：本家给完整版就用本家；本家只给试听 / 放不了，
     * 依次去其他已登录平台找同一首，拿到完整版才算数；都没有再退回本家试听。
     */
    /** 一家平台能给这首歌的版本（iOS YDSourceVersion）。tier：1 标准 2 高品质 3 无损 4 Hi-Res。 */
    data class SourceVersion(val platform: Platform, val song: Song?, val tier: Int, val playable: Boolean, val reason: String? = null)
    /** 一次取流的结果：音频 + 实际出自哪家、哪一首。 */
    data class Played(val stream: StreamInfo, val platform: Platform, val song: Song)

    /** 手动换源（iOS AggPlayback.manual，只对这一首生效）：歌 key → 指定平台。 */
    val manualSource = java.util.concurrent.ConcurrentHashMap<String, Platform>()
    /** 默认平台顺序（iOS allPlatforms）。 */
    private val SOURCE_ORDER = listOf(Platform.QISHUI, Platform.NETEASE, Platform.QQ, Platform.KUGOU, Platform.BODIAN)
    /** 设置 › 播放 ›「自动切换其他平台播放」。 */
    @Volatile var autoSwitch = true

    suspend fun stream(song: Song, q: Quality): StreamInfo? = resolve(song, q)?.stream

    /**
     * 取流（iOS AggPlayback.load）：手动指定的那家优先；否则本家给完整版就用本家；本家只给试听 / 放不了，
     * 同时问 lit 里的其他平台，挑音质最高的完整版（同档按 lit 的顺序）；都没有再退回本家试听。
     * ownOff = 本家退出 / 关掉的原因：不再问本家，直接去别家找。
     */
    suspend fun resolve(song: Song, q: Quality, lit: List<Platform> = SOURCE_ORDER, ownOff: String? = null): Played? {
        val manual = manualSource[song.key]
        if (manual != null && manual != song.platform) {
            try {
                val t = matchOn(song, manual)
                val s = ownStream(t, q)
                if (s != null && !s.trial) {
                    android.util.Log.i("YinDuo", "换源 ${song.key} → ${t.key}（手动）")
                    return Played(s, manual, t)
                }
                android.util.Log.i("YinDuo", "手动换源 ${manual.tag} ${if (s == null) "取不到" else "只给试听"}，回到自动")
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                android.util.Log.i("YinDuo", "手动换源 ${manual.tag} 放不了：${e.message}")
            }
        }
        var ownError: Exception? = null
        val own = if (ownOff != null) null else try { ownStream(song, q) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { ownError = e; null }
        if (own != null && !own.trial) { qishuiSubstitutes.remove(song.key); return Played(own, song.platform, song) }
        val why = if (ownOff != null) ownOff else if (own?.trial == true) "只给试听" else (ownError?.message ?: "取不到")
        if (!autoSwitch && manual == null) {
            if (ownOff != null) throw OfflineUnavailable(ownOff, false)
            if (own != null) return Played(own, song.platform, song)
            throw ownError ?: QishuiApi.QishuiException("本家放不了这首")
        }
        val from = lit.filter { it != song.platform && isLoggedIn(it) }
        val answered = java.util.concurrent.ConcurrentHashMap.newKeySet<Platform>()
        val netError = java.util.concurrent.atomic.AtomicReference<java.io.IOException>()
        // 本家灭了没有兜底：多等别家一会儿
        val pick = SourcePick.best(from, SourceTier.of(q.value), { it: Played -> SourceTier.of(it.stream.quality) },
            waitMs = if (ownOff != null) SourcePick.HARD_MS else SourcePick.WAIT_MS) { p ->
            val t0 = System.nanoTime()
            var matched = 0L
            val r = runCatching {
                val alt = matchOn(song, p)
                matched = (System.nanoTime() - t0) / 1_000_000
                // 借汽水的音源只用不加密的流
                if (p == Platform.QISHUI && qishui.streams(alt.id).none { !it.encrypted }) null
                else ownStream(alt, q)?.takeIf { !it.trial }?.let { Played(it, p, alt) }
            }
            android.util.Log.i("YinDuo", "选源 ${song.key} ${p.tag} 找歌=${matched}ms 共=${(System.nanoTime() - t0) / 1_000_000}ms " +
                (r.getOrNull()?.let { "档=${it.stream.quality}" } ?: "没有：${r.exceptionOrNull()?.let { it.javaClass.simpleName + " " + it.message } ?: "只有试听或加密流"}"))
            r.exceptionOrNull().let { e ->
                if (e !is kotlinx.coroutines.CancellationException) answered.add(p)
                if (e is java.io.IOException) netError.set(e)
            }
            r.getOrThrow()
        }
        if (pick != null) {
            val hit = pick.second
            android.util.Log.i("YinDuo", "换源 ${song.key} → ${hit.song.key} 档=${hit.stream.quality}（本家$why，问了 ${from.joinToString(",") { it.tag }}）")
            qishuiSubstitutes[song.key] = hit.song
            return hit
        }
        if (ownOff != null) {
            // 没连上 / 没等到回应的不算「别家没有」
            netError.get()?.let { throw it }
            if (answered.size < from.size) throw java.net.SocketTimeoutException("别家没回应")
            val listed = from.any { matchCache["${song.key}>${it.name}"] != null }
            throw OfflineUnavailable(if (from.isEmpty()) ownOff else if (listed) "$ownOff，别家也放不了" else "$ownOff，别家没有这首", true)
        }
        if (own != null) return Played(own, song.platform, song)
        throw ownError ?: QishuiApi.QishuiException("这首歌各家都放不了")
    }

    /** 换源面板：问一家「这首你能放到哪一档」。汽水只看档位表（不下载解密）。 */
    suspend fun probeSource(song: Song, p: Platform): SourceVersion {
        val t = try { matchOn(song, p) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            return SourceVersion(p, null, 0, false, e.message ?: "没找到这首")
        }
        return try {
            if (p == Platform.QISHUI) {
                val ok = qishui.streams(t.id).filter { !it.encrypted || it.playAuth.isNotEmpty() }
                if (ok.isEmpty()) SourceVersion(p, t, 0, false, "放不了") else SourceVersion(p, t, ok.maxOf { it.rank }.coerceIn(1, 4), true)
            } else {
                val s = ownStream(t, Quality.HIRES)
                when {
                    s == null -> SourceVersion(p, t, 0, false, "放不了")
                    s.trial -> SourceVersion(p, t, 0, false, "只给试听")
                    else -> SourceVersion(p, t, SourceTier.of(s.quality), true)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { SourceVersion(p, t, 0, false, e.message ?: "放不了") }
    }

    /** 本家退出的歌，问一家能不能接着放；null = 没连上，不算结论。借汽水只认不加密的流。 */
    suspend fun probeBorrow(song: Song, p: Platform): Probed? {
        val t = try { matchOn(song, p) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: java.io.IOException) { return null } catch (e: Exception) { return Probed(p.tag, false, false) }
        return try {
            val ok = if (p == Platform.QISHUI) qishui.streams(t.id).any { !it.encrypted } else ownStream(t, Quality.STANDARD)?.trial == false
            Probed(p.tag, ok, true)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: java.io.IOException) { null } catch (e: Exception) { Probed(p.tag, false, true) }
    }

    private suspend fun ownStream(song: Song, q: Quality): StreamInfo? = when (song.platform) {
        Platform.NETEASE -> netease.streamUrl(song.id, q)
        Platform.QQ -> qq.streamUrl(song, q)
        Platform.KUGOU -> kugou.streamUrl(song, q)
        Platform.BODIAN -> bodian.streamUrl(song, q)
        Platform.QISHUI -> qishui.streamUrl(song.id, q)
    }

    suspend fun lyrics(song: Song): List<LyricLine> = when (song.platform) {
        Platform.NETEASE -> netease.lyric(song.id).let { (l, y, t) -> LyricParser.parse(l, y, t) }
        Platform.QQ -> qq.lyric(song.id).let { (l, t) -> LyricParser.parse(l, "", t) }
        Platform.KUGOU -> LyricParser.parse(kugou.lyric(song))
        Platform.BODIAN -> bodian.lyrics(song.id)
        Platform.QISHUI -> qishui.lyrics(song.id)
    }

    // ---- 聚合页（iOS YDAgg*）：只走已登录的平台；网易云未登录也能搜/看榜，按 iOS「登录哪家聚合哪家」只算已登录 ----

    data class Chart(val platform: Platform, val id: String, val name: String, val cover: String?)
    data class ArtistItem(val platform: Platform, val id: String, val name: String, val cover: String?)

    suspend fun hotWords(p: Platform, limit: Int = 10): List<String> = when (p) {
        Platform.NETEASE -> listOfNotNull(netease.searchDefaultKeyword())
        Platform.QQ -> qq.hotKeys(limit)
        Platform.KUGOU -> kugou.hotWords().take(limit)
        Platform.BODIAN -> bodian.hotWords().take(limit)
        Platform.QISHUI -> qishui.hotWords(limit)
    }

    suspend fun suggest(p: Platform, keyword: String, limit: Int = 8): List<String> {
        val raw = when (p) {
            Platform.NETEASE -> netease.searchSuggest(keyword)
            Platform.QQ -> qq.searchSuggestions(keyword)
            Platform.KUGOU -> kugou.suggest(keyword)
            Platform.BODIAN -> bodian.suggest(keyword)
            Platform.QISHUI -> qishui.suggest(keyword, limit)
        }
        val seen = HashSet<String>()
        return raw.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() && t != keyword && seen.add(t) } }.take(limit)
    }

    suspend fun charts(p: Platform): List<Chart> = when (p) {
        Platform.NETEASE -> netease.toplists().map { Chart(p, it.id, it.name, it.cover) }
        Platform.QQ -> qq.topLists().map { Chart(p, it.id.toString(), it.name, it.cover) }
        Platform.KUGOU -> kugou.charts().map { Chart(p, it.id, it.name, it.cover) }
        Platform.BODIAN -> bodian.charts().map { Chart(p, it.id, it.name, it.cover) }
        Platform.QISHUI -> qishui.charts().map { Chart(p, it.id, it.name, it.cover) }
    }.let { me.rrmm.yinduo.data.AggMerge.ranked(it) { c -> c.name } }

    suspend fun chartSongs(c: Chart, limit: Int = 10): List<Song> = when (c.platform) {
        Platform.NETEASE -> netease.toplistPreview(c.id)
        Platform.QQ -> qq.topListSongs(c.id.toInt(), limit)
        Platform.KUGOU -> kugou.chartSongs(c.id, limit)
        Platform.BODIAN -> bodian.chartSongs(c.id, limit)
        Platform.QISHUI -> qishui.chartSongs(c.id)
    }.take(limit)

    /** 聚合热门用的默认榜：网易云 100、QQ 80、酷狗 100（同 iOS hotArtists 默认第一页）。 */
    suspend fun hotArtists(p: Platform): List<ArtistItem> = when (p) {
        Platform.NETEASE -> netease.topArtists(100).map { ArtistItem(p, it.id, it.name, it.cover) }
        Platform.QQ -> qq.singers(80).map { ArtistItem(p, it.mid, it.name, it.cover) }
        Platform.KUGOU -> kugou.singers(limit = 100)
        Platform.BODIAN -> emptyList() // iOS 波点也没有热门歌手
        Platform.QISHUI -> emptyList() // iOS 汽水也没有热门歌手接口
    }

    /** 热门歌手筛选项（iOS YDAggArtist.filters）：id 到 name。汽水没有热门榜。 */
    data class Filters(val areas: List<Pair<Int, String>>, val sexes: List<Pair<Int, String>>)
    fun artistFilters(p: Platform): Filters = when (p) {
        Platform.NETEASE -> Filters(listOf(1 to "华语", 2 to "欧美", 3 to "韩国", 4 to "日本"), emptyList())
        Platform.QQ -> Filters(listOf(-100 to "全部", 200 to "内地", 2 to "港台", 5 to "欧美", 3 to "韩国", 4 to "日本"),
            listOf(-100 to "全部", 0 to "男", 1 to "女", 2 to "组合"))
        Platform.KUGOU -> Filters(listOf(0 to "全部", 1 to "华语", 2 to "欧美", 3 to "日本", 4 to "韩国"), listOf(0 to "全部", 1 to "男", 2 to "女", 3 to "组合"))
        Platform.BODIAN -> Filters(emptyList(), emptyList())
        Platform.QISHUI -> Filters(emptyList(), emptyList())
    }

    /** 单家热门歌手一页（iOS hotArtists(area:sex:page:)）：网易云 100 位一次拿完；QQ 每页 80 可翻。返回 (列表, 还有下一页)。 */
    suspend fun hotArtistsPage(p: Platform, area: Int?, sex: Int?, page: Int): Pair<List<ArtistItem>, Boolean> = when (p) {
        Platform.NETEASE -> if (page > 1) emptyList<ArtistItem>() to false
            else netease.topArtists(area ?: 1, 100).map { ArtistItem(p, it.id, it.name, it.cover) } to false
        Platform.QQ -> qq.singersPage(area ?: -100, sex ?: -100, page).map { ArtistItem(p, it.mid, it.name, it.cover) }.let { it to it.isNotEmpty() }
        Platform.KUGOU -> if (page > 1) emptyList<ArtistItem>() to false else kugou.singers(area ?: 0, sex ?: 0) to false
        Platform.BODIAN -> emptyList<ArtistItem>() to false
        Platform.QISHUI -> emptyList<ArtistItem>() to false
    }

    data class ArtistAlbumItem(val album: AlbumItem, val year: String)

    suspend fun artistAlbums(a: ArtistItem): List<ArtistAlbumItem> = when (a.platform) {
        Platform.NETEASE -> netease.artistAlbums(a.id).map { ArtistAlbumItem(AlbumItem(a.platform, it.id, it.name, a.name, it.cover, it.size), it.year) }
        Platform.QQ -> qq.singerAlbums(a.id).map { ArtistAlbumItem(AlbumItem(a.platform, it.mid, it.name, a.name, it.cover, it.size), it.year) }
        Platform.KUGOU -> kugou.artistAlbums(a.name).map { ArtistAlbumItem(it, "") }
        Platform.BODIAN -> bodian.artistAlbums(a.id).map { (al, y) -> ArtistAlbumItem(al, y) }
        Platform.QISHUI -> qishui.artistAlbums(a.id).map { ArtistAlbumItem(AlbumItem(a.platform, it.id, it.name, it.artist.ifEmpty { a.name }, it.cover, it.size), qishui.lastAlbumYears[it.id].orEmpty()) }
    }

    /** 相似歌手：网易云、QQ 有（iOS .similarArtists），汽水没有。 */
    suspend fun similarArtists(a: ArtistItem): List<ArtistItem> = when (a.platform) {
        Platform.NETEASE -> netease.similarArtists(a.id).map { ArtistItem(a.platform, it.id, it.name, it.cover) }
        Platform.QQ -> qq.similarSingers(a.id).map { ArtistItem(a.platform, it.mid, it.name, it.cover) }
        Platform.KUGOU -> emptyList()
        Platform.BODIAN -> emptyList()
        Platform.QISHUI -> emptyList()
    }

    suspend fun artistBrief(a: ArtistItem): String = when (a.platform) {
        Platform.NETEASE -> netease.artistBrief(a.id)
        Platform.BODIAN -> bodian.artistBrief(a.id)
        else -> ""
    }

    suspend fun setArtistFollowed(a: ArtistItem, follow: Boolean) = when (a.platform) {
        Platform.NETEASE -> netease.setArtistFollowed(a.id, follow)
        Platform.QQ -> qq.setSingerFollowed(a.id, follow)
        Platform.KUGOU -> kugou.setArtistFollowed(a.id, follow)
        Platform.BODIAN -> bodian.setArtistFollowed(a.id, follow)
        Platform.QISHUI -> qishui.setArtistFollowed(a.id, follow)
    }

    suspend fun searchArtists(p: Platform, keyword: String): List<ArtistItem> = when (p) {
        Platform.NETEASE -> netease.searchArtists(keyword).map { ArtistItem(p, it.id, it.name, it.cover) }
        Platform.QQ -> qq.searchSingers(keyword).map { ArtistItem(p, it.mid, it.name, it.cover) }
        Platform.KUGOU -> kugou.searchArtists(keyword)
        Platform.BODIAN -> bodian.searchArtists(keyword)
        Platform.QISHUI -> qishui.searchArtists(keyword).map { ArtistItem(p, it.id, it.name, it.cover) }
    }

    // ---- 我的：收藏专辑 / 关注歌手 / 云端最近播放（iOS AggregateCollections / YDAggMine.loadCloudRecent） ----

    data class AlbumItem(val platform: Platform, val id: String, val name: String, val artist: String, val cover: String?, val size: Int)

    suspend fun likedAlbums(p: Platform): List<AlbumItem> = when (p) {
        Platform.NETEASE -> netease.likedAlbums().map { AlbumItem(p, it.id, it.name, it.artist, it.cover, it.size) }
        Platform.QQ -> qq.favoriteAlbums().map { AlbumItem(p, it.mid, it.name, it.artist, it.cover, it.size) }
        Platform.KUGOU -> emptyList() // iOS 酷狗也没有收藏专辑
        Platform.BODIAN -> bodian.likedAlbums()
        Platform.QISHUI -> qishui.likedAlbums().map { AlbumItem(p, it.id, it.name, it.artist, it.cover, it.size) }
    }

    suspend fun likedArtists(p: Platform): List<ArtistItem> = when (p) {
        Platform.NETEASE -> netease.likedArtists().map { ArtistItem(p, it.id, it.name, it.cover) }
        Platform.QQ -> qq.followedArtists().map { ArtistItem(p, it.mid, it.name, it.cover) }
        Platform.KUGOU -> kugou.followedArtists()
        Platform.BODIAN -> bodian.likedArtists()
        Platform.QISHUI -> qishui.likedArtists().map { ArtistItem(p, it.id, it.name, it.cover) }
    }

    /** 云端最近播放（网易云、汽水有这接口；QQ 在 iOS 也走 unsupported）。 */
    suspend fun cloudRecent(p: Platform): List<Pair<Long, Song>> = when (p) {
        Platform.NETEASE -> netease.recentSongs(50)
        Platform.KUGOU -> kugou.recentSongs(50)
        Platform.BODIAN -> bodian.recentSongs(50)
        Platform.QISHUI -> qishui.recentSongs(50)
        else -> emptyList()
    }

    suspend fun albumSongs(a: AlbumItem): List<Song> = when (a.platform) {
        Platform.NETEASE -> netease.albumSongs(a.id)
        Platform.QQ -> qq.albumSongs(a.id)
        Platform.KUGOU -> kugou.albumSongs(a.id)
        Platform.BODIAN -> bodian.albumSongs(a.id)
        Platform.QISHUI -> qishui.albumSongs(a.id)
    }

    suspend fun artistSongs(a: ArtistItem): List<Song> = when (a.platform) {
        Platform.NETEASE -> netease.artistSongs(a.id).second
        Platform.QQ -> qq.artistHotSongs(a.id)
        Platform.KUGOU -> kugou.artistSongs(a.id)
        Platform.BODIAN -> bodian.artistSongs(a.id)
        Platform.QISHUI -> qishui.artistSongs(a.id)
    }

    // ---- 汽水播放：普通流直接放；只有加密流时先下载解密成本地文件，失败才自动换源 ----

    /** 最近一次换源结果，给界面 / 日志用：key = 汽水歌 key，value = 实际出声的平台歌。 */
    val qishuiSubstitutes = java.util.concurrent.ConcurrentHashMap<String, Song>()


    // ---- 同一首歌在别的平台（iOS YDAggSource.match）：评论 TAB、收藏同步、加入歌单都靠它 ----

    private val matchCache = java.util.concurrent.ConcurrentHashMap<String, Song>()

    /** 平台 p 上的这一首；本家直接返回，别家按 SongMatcher 规则找，找不到抛「该平台没有这首」。 */
    suspend fun matchOn(song: Song, p: Platform): Song {
        if (song.platform == p) return song
        matchCache["${song.key}>${p.name}"]?.let { return it }
        qishuiSubstitutes[song.key]?.takeIf { it.platform == p }?.let { return it }
        val kw = "${song.name} ${song.artists.firstOrNull()?.name.orEmpty()}".trim()
        val hit = SongMatcher.best(song, search(p, kw)) ?: throw me.rrmm.yinduo.net.ApiException("该平台没有这首")
        matchCache["${song.key}>${p.name}"] = hit
        return hit
    }

    suspend fun comments(song: Song, p: Platform, latest: Boolean, offset: Int, limit: Int = 20): me.rrmm.yinduo.model.CommentPage {
        val t = matchOn(song, p)
        return when (p) {
            Platform.NETEASE -> netease.comments(t.id, latest, offset, limit)
            Platform.QQ -> qq.comments(t.id, offset, limit)
            Platform.KUGOU -> kugou.comments(t, offset, limit)
            Platform.BODIAN -> bodian.comments(t.id, latest, offset)
            Platform.QISHUI -> qishui.comments(t.id, latest, offset, limit)
        }
    }

    /** 一次收藏同步的结果（iOS YDLikeSync）。 */
    data class LikeSync(val liked: Boolean, val ok: List<Platform>, val failed: Map<Platform, String>, val missing: List<Platform>)

    /** 收藏 / 取消收藏：同步到 platforms 里每一家（已登录的），各家互不影响。 */
    suspend fun like(song: Song, liked: Boolean, platforms: List<Platform>): LikeSync = kotlinx.coroutines.coroutineScope {
        val jobs = platforms.filter(::isLoggedIn).map { p ->
            p to async {
                val t = try { matchOn(song, p) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    val why = e.message ?: "网络错误"
                    return@async if (why.contains("没有这首")) "missing" else why
                }
                try {
                    val before = runCatching { likedOn(p, t.id) }.getOrNull()
                    android.util.Log.i("YinDuo", "收藏前 ${p.tag}:${t.id} 已收藏=$before 目标=$liked")
                    when (p) {
                        Platform.NETEASE -> netease.setLiked(t.id, liked)
                        Platform.QQ -> qq.setLiked(t.id, liked)
                        Platform.KUGOU -> kugou.setLiked(t, liked)
                        Platform.BODIAN -> bodian.setLiked(t.id, liked)
                        Platform.QISHUI -> qishui.setLiked(t.id, liked)
                    }
                    likedCache[p]?.let { set -> if (liked) set.add(t.id) else set.remove(t.id) }
                    ""
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e.message ?: "失败" }
            }
        }
        val ok = ArrayList<Platform>(); val failed = HashMap<Platform, String>(); val missing = ArrayList<Platform>()
        for ((p, j) in jobs) when (val r = j.await()) { "" -> ok += p; "missing" -> missing += p; else -> failed[p] = r }
        if (ok.isNotEmpty()) libraryChanged()
        LikeSync(liked, ok, failed, missing)
    }

    private val likedCache = java.util.concurrent.ConcurrentHashMap<Platform, MutableSet<String>>()

    /** 歌单内容改过一次就加 1，「我的」看到变了就重新拉（iOS AccountStore.invalidateLibrary）。 */
    val libraryRevision = kotlinx.coroutines.flow.MutableStateFlow(0)
    private fun libraryChanged() { libraryRevision.value += 1 }

    /** 这首歌在它自己平台上是不是已收藏（爱心初始状态）。读不到一律当没收藏，不拦播放。 */
    suspend fun isLiked(song: Song): Boolean = runCatching { likedOn(song.platform, song.id) }.getOrDefault(false)

    /** 平台 p 上 id 这首现在是不是已收藏。 */
    private suspend fun likedOn(p: Platform, id: String): Boolean = when (p) {
        Platform.NETEASE -> {
            val set = likedCache[Platform.NETEASE] ?: netease.account()?.let { a -> java.util.Collections.synchronizedSet(HashSet(netease.likedIds(a.uid))).also { likedCache[Platform.NETEASE] = it } }
            set?.contains(id) ?: false
        }
        Platform.QQ -> qq.isLiked(id)
        Platform.KUGOU -> (likedCache[p] ?: java.util.Collections.synchronizedSet(HashSet(kugou.likedIds())).also { likedCache[p] = it }).contains(id)
        Platform.BODIAN -> (likedCache[p] ?: java.util.Collections.synchronizedSet(HashSet(bodian.likedIds())).also { likedCache[p] = it }).contains(id)
        Platform.QISHUI -> {
            // 汽水「我喜欢」= 歌单列表第一张（同「我的 › 我喜欢」）
            val set = likedCache[Platform.QISHUI] ?: qishui.userPlaylists().firstOrNull()?.let { pl ->
                java.util.Collections.synchronizedSet(HashSet(qishui.playlistSongs(pl.id).map { it.id })).also { likedCache[Platform.QISHUI] = it }
            }
            set?.contains(id) ?: false
        }
    }

    fun forgetLiked(p: Platform) { likedCache.remove(p) }

    /** 能往里加歌的歌单：自己建的（QQ「我的喜欢」、别人的收藏歌单不算）。 */
    suspend fun ownedPlaylists(p: Platform): List<PlaylistInfo> = when (p) {
        Platform.NETEASE -> netease.account()?.let { a -> netease.userPlaylists(a.uid).filter { it.creator == null || it.creator == a.nickname }.drop(1) } ?: emptyList()
        Platform.QQ -> qq.userPlaylists().filter { it.id != QQMusicApi.LIKED_ID }
        Platform.KUGOU -> kugou.ownedPlaylists()
        Platform.BODIAN -> bodian.ownedPlaylists()
        Platform.QISHUI -> emptyList()   // 汽水歌单写入要走签名服务，暂不开放
    }

    suspend fun addToPlaylist(song: Song, pl: PlaylistInfo) {
        val t = matchOn(song, pl.platform)
        when (pl.platform) {
            Platform.NETEASE -> netease.addToPlaylist(pl.id, t.id)
            Platform.QQ -> qq.addToPlaylist(pl.id, t.id)
            Platform.KUGOU -> kugou.addSong(pl.id, t)
            Platform.BODIAN -> bodian.edit(pl.id, t.id, true)
            Platform.QISHUI -> throw me.rrmm.yinduo.net.ApiException("汽水歌单暂不支持在这里添加")
        }
        libraryChanged()
    }

    suspend fun createPlaylist(p: Platform, name: String): PlaylistInfo = when (p) {
        Platform.NETEASE -> PlaylistInfo(p, netease.createPlaylist(name), name, null, 0)
        Platform.QQ -> PlaylistInfo(p, qq.createPlaylist(name), name, null, 0)
        Platform.KUGOU -> PlaylistInfo(p, kugou.createPlaylist(name), name, null, 0)
        Platform.BODIAN -> PlaylistInfo(p, bodian.createPlaylist(name), name, null, 0)
        Platform.QISHUI -> throw me.rrmm.yinduo.net.ApiException("汽水歌单暂不支持在这里新建")
    }.also { libraryChanged() }

    suspend fun deletePlaylist(pl: PlaylistInfo) = when (pl.platform) {
        Platform.NETEASE -> netease.deletePlaylist(pl.id)
        Platform.QQ -> qq.deletePlaylist(pl.id)
        Platform.KUGOU -> kugou.deletePlaylist(pl.id)
        Platform.BODIAN -> bodian.deletePlaylist(pl.id)
        Platform.QISHUI -> throw me.rrmm.yinduo.net.ApiException("汽水歌单暂不支持在这里删除")
    }.also { libraryChanged() }
}

/** 音质档（iOS YDAggSource.label）：1 标准 2 高品质 3 无损 4 Hi-Res。 */
object SourceTier {
    fun of(quality: String?): Int = when (quality?.lowercase()) {
        null, "" -> 0
        "standard", "higher" -> 1
        "exhigh" -> 2
        "lossless" -> 3
        "hires", "jyeffect", "sky", "jymaster", "dolby" -> 4
        else -> 2
    }
    fun label(t: Int) = when (t) { 4 -> "Hi-Res"; 3 -> "无损"; 2 -> "高品质"; 1 -> "标准"; else -> "—" }
}
