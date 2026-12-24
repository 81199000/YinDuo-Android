package me.rrmm.yinduo.netease

import me.rrmm.yinduo.model.Account
import me.rrmm.yinduo.model.Artist
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.model.StreamInfo
import me.rrmm.yinduo.net.ApiException
import me.rrmm.yinduo.net.arr
import me.rrmm.yinduo.net.mapObjects
import me.rrmm.yinduo.net.obj
import me.rrmm.yinduo.net.str
import org.json.JSONObject

/** 网易云业务接口。路径和参数照 iOS 版 NeteaseAPI。 */
class NeteaseApi(val client: NeteaseClient) {

    // ---- 扫码登录 ----

    suspend fun qrKey(): String =
        client.requireOk(client.eapi("/login/qrcode/unikey", mapOf("type" to 3))).getString("unikey")

    fun qrUrl(unikey: String) = "https://music.163.com/login?codekey=$unikey"

    /** 800 过期 · 801 等待扫码 · 802 已扫待确认 · 803 成功（Cookie 已经在 Set-Cookie 里收下）。 */
    /** 在隔离客户端上扫码（iOS startQRLogin 用 ephemeral NeteaseClient）：成功后只把 MUSIC_U / __csrf 拷进正式账号。 */
    suspend fun qrCheckFull(unikey: String): JSONObject =
        client.eapi("/login/qrcode/client/login", mapOf("key" to unikey, "type" to 3))

    fun authenticationCookies(): Map<String, String> =
        listOf("MUSIC_U", "__csrf").mapNotNull { k -> client.cookie(k)?.let { k to it } }.toMap()

    suspend fun qrCheck(unikey: String): Int =
        client.eapi("/login/qrcode/client/login", mapOf("key" to unikey, "type" to 3)).optInt("code")

    suspend fun account(): Account? {
        val json = client.requireOk(client.eapi("/nuser/account/get"))
        val p = json.obj("profile") ?: return null
        return Account(Platform.NETEASE, p.optLong("userId").toString(),
            p.str("nickname") ?: "网易云用户", p.str("avatarUrl"))
    }

    /** 核对登录（iOS refreshStatus）：true 有效 · false 已失效 · null 说不准。 */
    suspend fun validity(): Boolean? = try {
        val json = client.eapi("/nuser/account/get")
        when (json.optInt("code", 200)) { 200 -> json.obj("profile") != null; 301 -> false; else -> null }
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (e: me.rrmm.yinduo.net.NeedLoginException) { false } catch (e: Exception) { null }

    /** 续登录 Cookie（iOS NeteaseAPI.refreshLogin，一天最多一次，由调用方控制）。 */
    suspend fun refreshLogin() { runCatching { client.eapi("/login/token/refresh") } }

    suspend fun logout() {
        runCatching { client.eapi("/logout") }
        client.clearAuth()
    }

    // ---- 内容 ----

    suspend fun search(keywords: String, limit: Int = 30, offset: Int = 0): List<Song> {
        val json = client.requireOk(client.eapi("/cloudsearch/pc",
            mapOf("s" to keywords, "type" to 1, "limit" to limit, "offset" to offset, "total" to true)))
        return json.obj("result")?.arr("songs").mapObjects(::parseSong)
    }

    // ---- 聚合页用（路径照 iOS NeteaseAPI / SearchKeywords） ----

    /** 空搜索框：网易云上游只有一个默认搜索词（realkeyword 优先）。 */
    suspend fun searchDefaultKeyword(): String? {
        val d = client.eapi("/search/defaultkeyword/get").obj("data") ?: return null
        return listOf(d.str("realkeyword"), d.str("showKeyword")).firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }
    }

    /** 联想：歌名 + 歌手 + 专辑 + 歌单名（iOS SearchKeywords.neteaseNames） */
    suspend fun searchSuggest(keyword: String): List<String> {
        val r = client.eapi("/search/suggest/web", mapOf("s" to keyword)).obj("result") ?: return emptyList()
        val out = ArrayList<String>()
        for (k in listOf("songs", "artists", "albums", "playlists")) out += r.arr(k).mapObjects { it.str("name") }
        return out
    }

    data class Chart(val id: String, val name: String, val cover: String?)

    suspend fun toplists(): List<Chart> =
        client.requireOk(client.eapi("/toplist")).arr("list").mapObjects { o ->
            val id = o.optLong("id").takeIf { it > 0 } ?: return@mapObjects null
            Chart(id.toString(), o.str("name") ?: return@mapObjects null, o.str("coverImgUrl"))
        }

    /** 榜单预览：/v6/playlist/detail n=10 s=0 */
    suspend fun toplistPreview(id: String): List<Song> {
        val pl = client.requireOk(client.eapi("/v6/playlist/detail", mapOf("id" to id, "n" to 10, "s" to 0))).obj("playlist")
        val inline = pl?.arr("tracks").mapObjects(::parseSong)
        if (inline.isNotEmpty()) return inline.take(10)
        val ids = pl?.arr("trackIds").mapObjects { it.optLong("id").takeIf { v -> v > 0 } }.take(10)
        return songDetails(ids)
    }

    data class ArtistBrief(val id: String, val name: String, val cover: String?)

    suspend fun topArtists(limit: Int = 100): List<ArtistBrief> =
        client.requireOk(client.eapi("/toplist/artist", mapOf("type" to 1, "limit" to limit, "offset" to 0, "total" to true)))
            .obj("list")?.arr("artists").mapObjects(::parseArtist)

    suspend fun searchArtists(keyword: String, limit: Int = 30): List<ArtistBrief> =
        client.requireOk(client.eapi("/cloudsearch/pc", mapOf("s" to keyword, "type" to 100, "limit" to limit, "offset" to 0, "total" to true)))
            .obj("result")?.arr("artists").mapObjects(::parseArtist)

    /** /v1/artist/{id}：hotSongs + 歌手信息 */
    suspend fun artistSongs(id: String): Pair<ArtistBrief?, List<Song>> {
        val j = client.requireOk(client.eapi("/v1/artist/$id"))
        return j.obj("artist")?.let(::parseArtist) to j.arr("hotSongs").mapObjects(::parseSong)
    }

    // ---- 歌单广场（iOS ExploreCategoryModel.request：推荐 / 精品 / 分类） ----

    suspend fun personalizedPlaylists(limit: Int = 100): List<PlaylistInfo> =
        client.requireOk(client.eapi("/personalized/playlist", mapOf("limit" to limit, "total" to true, "n" to 1000))).arr("result").mapObjects(::parsePlaylist)

    /** 分类歌单（/playlist/list）：返回 (歌单, 还有下一页)。 */
    suspend fun topPlaylists(cat: String, limit: Int, offset: Int): Pair<List<PlaylistInfo>, Boolean> {
        val o = client.requireOk(client.eapi("/playlist/list", mapOf("cat" to cat, "order" to "hot", "limit" to limit, "offset" to offset, "total" to true)))
        return o.arr("playlists").mapObjects(::parsePlaylist) to o.optBoolean("more")
    }

    /** 精品歌单（/playlist/highquality/list，lasttime 游标）：返回 (歌单, 下一页游标或 null)。 */
    suspend fun highQualityPlaylists(before: Long): Pair<List<PlaylistInfo>, Long?> {
        val o = client.requireOk(client.eapi("/playlist/highquality/list", mapOf("cat" to "全部", "limit" to 50, "lasttime" to before, "total" to true)))
        val last = o.optLong("lasttime")
        return o.arr("playlists").mapObjects(::parsePlaylist) to (if (o.optBoolean("more") && last != before && last > 0) last else null)
    }

    // ---- 歌手详情：简介 / 专辑 / 相似歌手 / 关注（iOS YDAggArtist.detail / albums / similar / setFollowed） ----

    data class ArtistAlbum(val id: String, val name: String, val cover: String?, val year: String, val size: Int)

    suspend fun artistBrief(id: String): String =
        client.requireOk(client.eapi("/v1/artist/$id")).obj("artist")?.str("briefDesc").orEmpty()
            .replace("&#10;", "\n").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace(Regex("\\s*\\[\\d+]"), "").trim()

    suspend fun artistAlbums(id: String, limit: Int = 30): List<ArtistAlbum> =
        client.requireOk(client.eapi("/artist/albums/$id", mapOf("limit" to limit, "offset" to 0, "total" to true)))
            .arr("hotAlbums").mapObjects { o ->
                val aid = o.optLong("id").takeIf { it > 0 } ?: return@mapObjects null
                val t = o.optLong("publishTime")
                ArtistAlbum(aid.toString(), o.str("name") ?: return@mapObjects null, o.str("picUrl"),
                    if (t > 0) java.util.Calendar.getInstance().apply { timeInMillis = t }.get(java.util.Calendar.YEAR).toString() else "", o.optInt("size"))
            }

    suspend fun similarArtists(id: String): List<ArtistBrief> =
        client.requireOk(client.eapi("/discovery/simiArtist", mapOf("artistid" to id))).arr("artists").mapObjects(::parseArtist)

    /** 关注 / 取关：网页表单参数都是字符串（iOS artistSubscriptionParameters），cookie 的 os 换成 web。 */
    suspend fun setArtistFollowed(id: String, follow: Boolean) {
        if (!client.isLoggedIn) throw ApiException("网易云未登录")
        client.requireOk(client.api("/artist/${if (follow) "sub" else "unsub"}", mapOf("artistId" to id, "artistIds" to "[$id]"), mapOf("os" to "web")))
    }

    /** 热门歌手榜按地区（iOS filters：1 华语 2 欧美 3 韩国 4 日本），榜单固定 100 位。 */
    suspend fun topArtists(type: Int, limit: Int): List<ArtistBrief> =
        client.requireOk(client.eapi("/toplist/artist", mapOf("type" to type, "limit" to limit, "offset" to 0, "total" to true)))
            .obj("list")?.arr("artists").mapObjects(::parseArtist)

    // ---- 收藏专辑 / 关注歌手 / 云端最近播放（iOS NeteaseAPI.likedAlbums / likedArtists / recentSongs） ----

    data class AlbumBrief(val id: String, val name: String, val artist: String, val cover: String?, val size: Int)
    data class ArtistFollow(val id: String, val name: String, val cover: String?, val musicSize: Int)

    /** 收藏列表每一页；某页全是见过的就停（同 iOS sublist）。 */
    private suspend fun <T> sublist(path: String, idOf: (T) -> String, parse: (JSONObject) -> T?): List<T> {
        val out = ArrayList<T>(); val seen = HashSet<String>(); var next = 0
        repeat(40) {
            val page = client.requireOk(client.eapi(path, mapOf("limit" to 500, "offset" to next, "total" to true)))
            val rows = page.arr("data")
            val items = rows.mapObjects(parse)
            val fresh = items.filter { seen.add(idOf(it)) }
            out += fresh; next += rows?.length() ?: 0
            val more = if (page.has("hasMore")) page.optBoolean("hasMore") else next < page.optInt("count")
            if (fresh.isEmpty() || !more) return out
        }
        return out
    }

    suspend fun likedAlbums(): List<AlbumBrief> = sublist("/album/sublist", { it.id }) { o ->
        val id = o.optLong("id").takeIf { it > 0 } ?: return@sublist null
        val artist = (o.arr("artists").mapObjects { it.str("name") }.takeIf { it.isNotEmpty() } ?: listOfNotNull(o.obj("artist")?.str("name"))).joinToString(" / ")
        AlbumBrief(id.toString(), o.str("name") ?: return@sublist null, artist, o.str("picUrl") ?: o.str("cover"), o.optInt("size"))
    }

    suspend fun likedArtists(): List<ArtistFollow> = sublist("/artist/sublist", { it.id }) { o ->
        val id = o.optLong("id").takeIf { it > 0 } ?: return@sublist null
        ArtistFollow(id.toString(), o.str("name") ?: return@sublist null, o.str("picUrl") ?: o.str("img1v1Url"), o.optInt("musicSize"))
    }

    /** 云端最近播放：(播放时间毫秒, 歌)。 */
    suspend fun recentSongs(limit: Int = 50): List<Pair<Long, Song>> {
        val j = client.requireOk(client.eapi("/play-record/song/list", mapOf("limit" to limit)))
        return j.obj("data")?.arr("list").mapObjects { r ->
            val s = r.obj("data")?.let(::parseSong) ?: return@mapObjects null
            val t = r.optString("playTime").toDoubleOrNull() ?: 0.0
            (if (t > 10_000_000_000) t.toLong() else (t * 1000).toLong()) to s
        }.sortedByDescending { it.first }
    }

    suspend fun albumSongs(id: String): List<Song> {
        val j = client.requireOk(client.eapi("/v1/album/$id"))
        val cover = j.obj("album")?.str("picUrl")
        return j.arr("songs").mapObjects(::parseSong).map { if (it.cover == null) it.copy(cover = cover) else it }
    }

    suspend fun dailySongs(): List<Song> {
        val json = client.requireOk(client.eapi("/v3/discovery/recommend/songs"))
        return json.obj("data")?.arr("dailySongs").mapObjects(::parseSong)
    }

    suspend fun recommendPlaylists(): List<PlaylistInfo> {
        val json = client.requireOk(client.eapi("/v1/discovery/recommend/resource"))
        return json.arr("recommend").mapObjects(::parsePlaylist)
    }

    /** 私人雷达（iOS radarPlaylists：/pc/customize/block/page 的 CUSTOMIZE_PLAYLIST_MGC 块）。 */
    suspend fun radarPlaylists(): List<PlaylistInfo> {
        val json = client.requireOk(client.eapi("/pc/customize/block/page", mapOf("newStyle" to true)))
        val blocks = json.obj("data")?.arr("blocks").mapObjects { it.takeIf { b -> b.str("code") == "CUSTOMIZE_PLAYLIST_MGC" } }
        if (blocks.isEmpty()) throw IllegalStateException("没有雷达模块")
        val seen = HashSet<Long>()
        return blocks.flatMap { b -> b.arr("creatives").mapObjects { c ->
            val res = c.arr("resources").mapObjects { r -> r.takeIf { (it.str("resourceType") == "playlist" || it.str("resourceType") == "list") && it.optBoolean("valid", true) } }.firstOrNull()
            val id = res?.optLong("resourceId")?.takeIf { it > 0 } ?: res?.str("resourceId")?.toLongOrNull() ?: return@mapObjects null
            if (!seen.add(id)) return@mapObjects null
            val ui = c.obj("uiElement")
            PlaylistInfo(Platform.NETEASE, id.toString(), ui?.obj("mainTitle")?.str("title") ?: return@mapObjects null,
                ui.arr("images")?.optJSONObject(0)?.str("imageUrl"), 0, "专属雷达")
        } }
    }

    /** 首页货架（iOS homeDiscovery：/homepage/block/page）→ 推荐歌单 + 近期热播；缺哪块用老接口补（推荐资源 / 新歌速递）。 */
    suspend fun homeShelves(): Pair<List<PlaylistInfo>, List<Song>> {
        var lists = emptyList<PlaylistInfo>(); var songs = emptyList<Song>()
        runCatching {
            val json = client.requireOk(client.eapi("/homepage/block/page", mapOf("refresh" to false)))
            json.obj("data")?.arr("blocks").mapObjects { it }.forEach { b ->
                fun title(o: JSONObject?, k: String) = o?.obj(k)?.str("title")
                val creatives = b.arr("creatives").mapObjects { it }
                val label = (title(b.obj("uiElement"), "subTitle") ?: title(b.obj("uiElement"), "mainTitle")
                    ?: title(creatives.firstOrNull()?.obj("uiElement"), "mainTitle") ?: "").filterNot { it.isWhitespace() }
                val code = b.str("blockCode").orEmpty().uppercase()
                val isPl = code == "HOMEPAGE_BLOCK_PLAYLIST_RCMD" || label == "推荐歌单"
                val isHot = label.contains("近期云村热播") || label.contains("近期热播") || code == "HOMEPAGE_BLOCK_STYLE_RCMD"
                if (!isPl && !isHot) return@forEach
                val res = creatives.flatMap { c -> c.arr("resources").mapObjects { it } }.filter { it.optBoolean("valid", true) }
                if (isPl && lists.isEmpty()) lists = res.mapNotNull { r ->
                    val id = r.optLong("resourceId").takeIf { it > 0 } ?: r.str("resourceId")?.toLongOrNull() ?: return@mapNotNull null
                    if (r.str("resourceType")?.lowercase() !in setOf("list", "playlist")) return@mapNotNull null
                    val ui = r.obj("uiElement")
                    PlaylistInfo(Platform.NETEASE, id.toString(), title(ui, "mainTitle")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                        ui?.obj("image")?.str("imageUrl"), 0, title(ui, "subTitle"))
                }.distinctBy { it.id }
                if (isHot && songs.isEmpty()) songs = res.filter { it.str("resourceType")?.lowercase() == "song" }.mapNotNull { r ->
                    val ext = r.obj("resourceExtInfo"); (ext?.obj("songData") ?: ext?.obj("song"))?.let(::parseSong)
                }.distinctBy { it.id }
            }
        }
        if (lists.isEmpty()) lists = runCatching { recommendPlaylists() }.getOrDefault(emptyList())
        if (songs.isEmpty()) songs = runCatching {
            client.requireOk(client.eapi("/v1/discovery/new/songs", mapOf("areaId" to 0, "total" to true))).arr("data").mapObjects(::parseSong)
        }.getOrDefault(emptyList())
        if (lists.isEmpty() && songs.isEmpty()) throw IllegalStateException("首页推荐没拉到")
        return lists to songs
    }

    suspend fun userPlaylists(uid: String): List<PlaylistInfo> {
        val json = client.requireOk(client.eapi("/user/playlist",
            mapOf("uid" to uid, "limit" to 1000, "offset" to 0, "includeVideo" to true)))
        return json.arr("playlist").mapObjects(::parsePlaylist)
    }

    /** 歌单详情：先拿全部 trackIds，再按 500 一批补全歌曲信息。 */
    suspend fun playlistSongs(id: String): List<Song> {
        val json = client.requireOk(client.eapi("/v6/playlist/detail",
            mapOf("id" to id, "n" to 100000, "s" to 8)))
        val pl = json.obj("playlist") ?: return emptyList()
        val ids = pl.arr("trackIds").mapObjects { it.optLong("id").takeIf { v -> v > 0 } }
        val inline = pl.arr("tracks").mapObjects(::parseSong)
        if (ids.isEmpty() || inline.size >= ids.size) return inline
        val out = ArrayList<Song>(ids.size)
        for (chunk in ids.chunked(500)) out += songDetails(chunk)
        return out
    }

    suspend fun songDetails(ids: List<Long>): List<Song> {
        if (ids.isEmpty()) return emptyList()
        val c = ids.joinToString(",", "[", "]") { "{\"id\":$it}" }
        val json = client.requireOk(client.eapi("/v3/song/detail", mapOf("c" to c)))
        return json.arr("songs").mapObjects(::parseSong)
    }

    /** 从要的音质往下找，取第一个能播的完整版本；全是试听就返回试听。 */
    suspend fun streamUrl(id: String, preferred: Quality): StreamInfo? {
        val tiers = Quality.entries.filter { it.ordinal <= preferred.ordinal }.reversed()
        var trial: StreamInfo? = null
        var lastError: Exception? = null
        for (q in tiers) {
            val item = try { songUrl(id, q.value) } catch (e: Exception) { lastError = e; null } ?: continue
            val url = item.str("url") ?: continue
            val isTrial = item.obj("freeTrialInfo") != null
            val info = StreamInfo(url, item.str("level") ?: q.value, isTrial)
            if (!isTrial) return info
            if (trial == null) trial = info
        }
        if (trial == null && lastError != null) throw lastError
        return trial
    }

    private suspend fun songUrl(id: String, level: String): JSONObject? {
        val payload = mapOf<String, Any?>("ids" to "[$id]", "level" to level, "encodeType" to "flac")
        // 桌面身份偶尔返回 -460，先用 iOS 身份，失败再退回桌面身份（同 iOS 版）
        val json = try {
            client.requireOk(client.eapi("/song/enhance/player/url/v1", payload,
                mapOf("os" to "ios", "appver" to "9.0.90", "osver" to "16.2", "channel" to "distribution")))
        } catch (e: ApiException) {
            if (e.code != -460) throw e
            client.requireOk(client.eapi("/song/enhance/player/url/v1", payload))
        }
        return json.arr("data").mapObjects { it }.firstOrNull()
    }

    /** 返回 (lrc, 逐字 yrc, 翻译)。没有歌词时都为空串。 */
    suspend fun lyric(id: String): Triple<String, String, String> {
        val json = try {
            client.requireOk(client.lyricsEapi("/song/lyric/v1", mapOf(
                "id" to id, "cp" to false, "tv" to 0, "lv" to 0, "rv" to 0,
                "kv" to 0, "yv" to 0, "ytv" to 0, "yrv" to 0)))
        } catch (e: Exception) {
            client.requireOk(client.lyricsEapi("/song/lyric", mapOf(
                "id" to id, "tv" to -1, "lv" to -1, "rv" to -1, "kv" to -1, "_nmclfl" to 1)))
        }
        fun body(k: String) = json.obj(k)?.str("lyric").orEmpty()
        return Triple(body("lrc"), body("yrc"), body("tlyric"))
    }

    // ---- 评论 / 收藏 / 歌单写入（iOS YDPlatforms.comments / setLiked、NeteaseAPI.playlistTracks / createPlaylist） ----

    suspend fun comments(id: String, latest: Boolean, offset: Int, limit: Int = 20): me.rrmm.yinduo.model.CommentPage {
        val rid = "R_SO_4_$id"
        val json = client.requireOk(client.weapi(if (latest) "/v1/resource/comments/$rid" else "/v1/resource/hotcomments/$rid",
            mapOf("rid" to (id.toLongOrNull() ?: 0L), "offset" to offset, "limit" to limit, "beforeTime" to 0)))
        fun list(k: String) = json.arr(k).mapObjects { o ->
            val u = o.obj("user")
            val text = o.str("content") ?: return@mapObjects null
            me.rrmm.yinduo.model.Comment(o.optLong("commentId").toString(), u?.str("nickname").orEmpty(), u?.str("avatarUrl"), text, o.optInt("likedCount"), o.optLong("time"))
        }
        val hot = list("hotComments"); val normal = list("comments")
        val items = if (latest || hot.isEmpty()) normal else hot
        return me.rrmm.yinduo.model.CommentPage(items, json.optInt("total", items.size), json.optBoolean("more", json.optBoolean("hasMore", false)))
    }

    /** 「我喜欢的音乐」里全部歌曲 ID。 */
    suspend fun likedIds(uid: String): Set<String> {
        val a = client.requireOk(client.eapi("/song/like/get", mapOf("uid" to (uid.toLongOrNull() ?: 0L)))).optJSONArray("ids") ?: return emptySet()
        return (0 until a.length()).map { a.optLong(it).toString() }.toSet()
    }

    suspend fun setLiked(id: String, liked: Boolean) {
        client.requireOk(client.eapi("/radio/like", mapOf("alg" to "itembased", "trackId" to id, "like" to (if (liked) "true" else "false"), "time" to "3")))
    }

    suspend fun createPlaylist(name: String): String {
        val json = client.requireOk(client.eapi("/playlist/create", mapOf("name" to name, "privacy" to 0, "type" to "NORMAL")))
        return json.optLong("id").takeIf { it > 0 }?.toString() ?: json.obj("playlist")?.optLong("id")?.takeIf { it > 0 }?.toString()
            ?: throw me.rrmm.yinduo.net.ApiException("网易云没返回新歌单")
    }

    /** 往自建歌单加一首；512 = 已在歌单里的怪码，照 iOS 用双份 id 重发一次。 */
    suspend fun addToPlaylist(pid: String, trackId: String) {
        suspend fun send(ids: String) = client.eapi("/playlist/manipulate/tracks",
            mapOf("op" to "add", "pid" to (pid.toLongOrNull() ?: 0L), "trackIds" to ids, "imme" to "true"))
        val json = send("[$trackId]")
        val code = json.optInt("code", 200)
        if (code == 512) { send("[$trackId,$trackId]"); return }
        if (code != 200) throw me.rrmm.yinduo.net.ApiException(json.str("message") ?: "网易云加歌失败 ($code)", code)
    }

    suspend fun deletePlaylist(pid: String) {
        client.requireOk(client.eapi("/playlist/remove", mapOf("ids" to "[$pid]")))
    }

    companion object {
        fun parseSong(o: JSONObject): Song? {
            val id = o.optLong("id").takeIf { it > 0 } ?: return null
            val al = o.obj("al") ?: o.obj("album")
            val ar = o.arr("ar") ?: o.arr("artists")
            return Song(
                platform = Platform.NETEASE,
                id = id.toString(),
                name = o.str("name") ?: return null,
                artists = ar.mapObjects { a -> Artist(a.optLong("id").toString(), a.str("name") ?: return@mapObjects null) },
                album = al?.str("name").orEmpty(),
                albumId = al?.optLong("id")?.takeIf { it > 0 }?.toString(),
                cover = al?.str("picUrl"),
                durationMs = o.optLong("dt", o.optLong("duration")),
                vip = o.optInt("fee") == 1,
                maxTier = (o.obj("privilege")?.optInt("maxbr") ?: 0).let { br -> when { br >= 1_999_000 -> 3; br >= 999_000 -> 2; br >= 320_000 -> 1; else -> 0 } },
            )
        }

        fun parseArtist(o: JSONObject): ArtistBrief? {
            val id = o.optLong("id").takeIf { it > 0 } ?: return null
            return ArtistBrief(id.toString(), o.str("name") ?: return null, o.str("picUrl") ?: o.str("img1v1Url") ?: o.str("cover"))
        }

        fun parsePlaylist(o: JSONObject): PlaylistInfo? {
            val id = o.optLong("id").takeIf { it > 0 } ?: return null
            return PlaylistInfo(
                Platform.NETEASE, id.toString(), o.str("name") ?: return null,
                o.str("coverImgUrl") ?: o.str("picUrl"),
                o.optInt("trackCount"), o.obj("creator")?.str("nickname"), o.optLong("playCount"),
            )
        }
    }
}
