package me.rrmm.yinduo.qq

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.model.Account
import me.rrmm.yinduo.model.Artist
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.model.StreamInfo
import me.rrmm.yinduo.net.ApiException
import me.rrmm.yinduo.net.Http
import me.rrmm.yinduo.net.KeyValueStore
import me.rrmm.yinduo.net.arr
import me.rrmm.yinduo.net.mapObjects
import me.rrmm.yinduo.net.obj
import me.rrmm.yinduo.net.str
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * QQ 音乐。只用官方网页 / 客户端公开接口拿普通音频（mp3/m4a/flac），
 * 不碰任何加密格式（mflac/mgg），也不做解密。
 * 登录：App 内扫码（QQ / 微信 / QQ 音乐 App）或手机号，见 QQLogin；凭证只存本机。
 */
class QQMusicApi(
    internal val store: KeyValueStore,
    private val http: OkHttpClient = Http.client,
) {
    val uin: String? get() = store.get(KEY_UIN)?.takeIf { it.isNotEmpty() && it != "0" }
    private val musicKey: String? get() = store.get(KEY_KEY)?.takeIf { it.isNotEmpty() }
    val isLoggedIn: Boolean get() = uin != null && musicKey != null

    private val guid: String by lazy {
        store.get(KEY_GUID) ?: Random.nextLong(1_000_000_000L, 9_999_999_999L).toString().also { store.put(KEY_GUID, it) }
    }

    /** 从 WebView 的 Cookie 串里取登录凭证。成功返回 true。 */
    fun absorbWebCookies(cookie: String): Boolean {
        val map = cookie.split(";").mapNotNull {
            val i = it.indexOf('='); if (i <= 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
        }.toMap()
        val rawUin = map["uin"] ?: map["qqmusic_uin"] ?: map["wxuin"] ?: map["p_uin"]
        val key = map["qm_keyst"] ?: map["qqmusic_key"]
        val cleanUin = rawUin?.trimStart('o')?.trimStart('0')
        if (cleanUin.isNullOrEmpty() || key.isNullOrEmpty()) return false
        store.put(KEY_UIN, cleanUin); store.put(KEY_KEY, key)
        map["euin"]?.let { store.put(KEY_EUIN, it) }
        return true
    }

    /** 扫码 / 手机号登录拿到的凭证（见 QQLogin）。整份存下，续期要用 refresh_token 等字段。 */
    fun importCredentials(c: Map<String, String>, nickname: String) {
        store.put(KEY_UIN, c["uin"]); store.put(KEY_KEY, c["musickey"])
        store.put(KEY_EUIN, c["encryptUin"]); store.put(KEY_LT, c["music_login_type"])
        store.put(KEY_NICK, nickname.takeIf { it.isNotBlank() && it != "QQ 音乐用户" })
        store.put(KEY_CRED, JSONObject(c as Map<*, *>).toString())
        renewalRetryAt = 0
    }

    fun logout() { listOf(KEY_UIN, KEY_KEY, KEY_EUIN, KEY_LT, KEY_NICK, KEY_CRED).forEach { store.put(it, null) } }

    // ---- musickey 续期（同 iOS QQMusicAuth.refreshCredentialIfNeeded / nextRenewalCheckDelay）----

    val login: QQLogin by lazy { QQLogin(this) }
    private var renewalRetryAt = 0L
    private val renewLock = kotlinx.coroutines.sync.Mutex()

    private fun savedCredentials(): Map<String, String>? = store.get(KEY_CRED)?.let { raw ->
        runCatching { JSONObject(raw).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrNull()
    }?.takeIf { it["uin"] == uin && it["musickey"] == musicKey }

    /** 扫码登录才带 refresh_token / refresh_key；网页导入的 Cookie 续不了。 */
    val canRenewCredential: Boolean get() = isLoggedIn &&
        savedCredentials()?.let { !it["refresh_token"].isNullOrEmpty() || !it["refresh_key"].isNullOrEmpty() } == true

    /** musickey 到期时间（毫秒），来自 musickeyCreateTime + keyExpiresIn。 */
    val credentialExpiry: Long? get() {
        val c = savedCredentials() ?: return null
        val created = c["musickeyCreateTime"]?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        val life = c["keyExpiresIn"]?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        return ((created + life) * 1000).toLong()
    }

    /** 下一次值得检查续期的等待毫秒数；续不了返回 null。 */
    fun nextRenewalCheckDelay(now: Long = System.currentTimeMillis()): Long? {
        if (!canRenewCredential) return null
        var due = credentialExpiry?.let { it - RENEW_LEAD } ?: (now + 3_600_000)
        if (renewalRetryAt > due) due = renewalRetryAt
        return (due - now).coerceIn(60_000, 3_600_000)
    }

    /** 核对登录（iOS refreshStatus → sessionValidity）；过期先强制续期一次再下结论。 */
    suspend fun validity(): Boolean? {
        val u = uin ?: return false; val k = musicKey ?: return false
        val lt = store.get(KEY_LT)?.toIntOrNull() ?: 2
        val v = login.sessionValid(u, k, lt)
        if (v == false && refreshCredentialIfNeeded(force = true)) return login.sessionValid(uin ?: u, musicKey ?: k, lt)
        return v
    }

    /** 不 force 时只在快过期（提前 6 小时）才续；force 用于接口已经报登录过期。返回是否换到了新 key。 */
    suspend fun refreshCredentialIfNeeded(force: Boolean = false): Boolean = renewLock.withLock {
        val saved = savedCredentials() ?: return@withLock false
        if (!canRenewCredential) return@withLock false
        val now = System.currentTimeMillis()
        if (renewalRetryAt > now) return@withLock false
        if (!force) { val exp = credentialExpiry ?: return@withLock false; if (exp - RENEW_LEAD > now) return@withLock false }
        val renewed = try { login.renew(saved) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            renewalRetryAt = now + RENEW_RETRY; return@withLock false
        }
        val next = saved.toMutableMap().apply { putAll(renewed) }
        if (renewed["musickeyCreateTime"] == null && next["keyExpiresIn"] != null) next["musickeyCreateTime"] = (now / 1000).toString()
        importCredentials(next, saved["nick"] ?: store.get(KEY_NICK) ?: "")
        true
    }

    private val cookieHeader: String get() {
        val u = uin; val k = musicKey
        val wx = if (store.get(KEY_LT) == "1") "wxuin=o$u; " else ""
        return if (u != null && k != null) "uin=$u; ${wx}qqmusic_uin=$u; qm_keyst=$k; qqmusic_key=$k; qqmusic_fromtag=66"
        else "uin=0; qqmusic_fromtag=66"
    }

    /** g_tk：key 的 hash5381，同 iOS QQMusicAuth.hash5381。 */
    private val gtk: Int get() = hash5381(musicKey ?: "")

    // ---- 基础请求 ----

    private suspend fun musicu(payload: JSONObject, cookie: String = cookieHeader,
                               ua: String = "Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)"): JSONObject =
        withContext(Dispatchers.IO) {
            val req = Request.Builder().url(BASE)
                .header("User-Agent", ua).header("Referer", "https://y.qq.com/").header("Cookie", cookie)
                .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw ApiException("QQ 网络错误 (${r.code})", r.code)
                parse(r.body?.string().orEmpty())
            }
        }

    private suspend fun get(url: String, referer: String = "https://y.qq.com/"): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url)
            .header("User-Agent", MOBILE_UA).header("Referer", referer).header("Cookie", cookieHeader).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("QQ 网络错误 (${r.code})", r.code)
            parse(r.body?.string().orEmpty())
        }
    }

    private fun comm(): JSONObject = JSONObject().put("ct", 24).put("cv", 0)
        .put("uin", uin?.toLongOrNull() ?: 0).put("g_tk", gtk).put("platform", "yqq").put("format", "json")

    private fun req(module: String, method: String, param: JSONObject) =
        JSONObject().put("module", module).put("method", method).put("param", param)

    private fun block(json: JSONObject, key: String): JSONObject {
        val b = json.obj(key) ?: throw ApiException("QQ 返回缺少 $key")
        val code = b.optInt("code", 0)
        if (code in EXPIRED) throw ApiException("QQ 音乐登录已过期，请重新登录", code)
        if (code != 0) throw ApiException("QQ 接口错误 ($code)", code)
        return b.obj("data") ?: JSONObject()
    }

    // ---- 内容 ----

    /**
     * 搜歌。musicu 目录搜索为主；它被风控（code 2001）或回空时走兜底：
     * 联想接口 smartbox_new 拿到歌的 mid，再用 CgiGetTrackInfo 补全时长 / 专辑 / 取流用的 media_mid。
     * （iOS 的兜底是老接口 search_for_qq_cp / client_search_cp，现在两个都回 500，所以安卓换成这条。）
     */
    suspend fun search(keyword: String, limit: Int = 30, page: Int = 1): List<Song> {
        var why: Exception? = null
        val main = try { catalogSearch(keyword, limit, page) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: ApiException) {
            if (e.code in EXPIRED) throw e
            why = e; emptyList()
        } catch (e: Exception) { why = e; emptyList() }
        if (main.isNotEmpty() || page > 1) return main
        val alt = try { smartboxSearch(keyword, limit) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            android.util.Log.i("YinDuo", "QQ 搜索兜底也失败：${e.message}"); emptyList()
        }
        android.util.Log.i("YinDuo", "QQ 搜索兜底 主接口=${why?.message ?: "空"} 兜底得=${alt.size}")
        if (alt.isEmpty() && why != null) throw why
        return alt
    }

    private suspend fun catalogSearch(keyword: String, limit: Int, page: Int): List<Song> {
        val param = JSONObject().put("search_id", Random.nextLong(1e15.toLong(), 9e15.toLong()).toString())
            .put("remoteplace", "search.android.keyboard").put("query", keyword).put("search_type", 7)
            .put("num_per_page", limit).put("page_num", page).put("highlight", 0).put("nqc_flag", 0)
            .put("page_id", 1).put("grp", 1)
        val comm = JSONObject().put("ct", 11).put("cv", "1003006").put("v", "1003006")
            .put("tmeAppID", "qqmusiclight").put("nettype", "NETWORK_WIFI").put("udid", "0").put("uid", "0")
        val json = musicu(JSONObject().put("comm", comm)
            .put("req_0", req("music.search.SearchCgiService", "DoSearchForQQMusicLite", param)),
            cookie = "tmeLoginType=-1", ua = "okhttp/3.14.9")
        val data = block(json, "req_0")
        return data.obj("body")?.arr("item_song").mapObjects(::parseSong)
    }

    internal suspend fun smartboxSearch(keyword: String, limit: Int): List<Song> {
        val enc = java.net.URLEncoder.encode(keyword, "UTF-8")
        val box = get("https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key=$enc")
        val mids = box.obj("data")?.obj("song")?.arr("itemlist").mapObjects { it.str("mid") }.distinct().take(limit)
        if (mids.isEmpty()) return emptyList()
        val d = operation("music.trackInfo.UniformRuleCtrl", "CgiGetTrackInfo",
            JSONObject().put("mids", org.json.JSONArray(mids)).put("types", org.json.JSONArray(mids.map { 0 })))
        return d.arr("tracks").mapObjects(::parseSong)
    }

    /** 未登录时的「今日推荐」：热歌 / 新歌 / 流行 三个榜按天打散，与 iOS 一致。 */
    suspend fun recommendSongs(limit: Int = 30): List<Song> {
        val seen = HashSet<String>(); val out = ArrayList<Song>()
        for (top in listOf(26, 27, 62)) {
            val songs = runCatching { topListSongs(top, (limit + 2) / 3 + 4) }.getOrDefault(emptyList())
            for (s in songs) if (seen.add(s.id)) out += s
        }
        val day = java.time.LocalDate.now().dayOfYear.toLong()
        return out.shuffled(Random(day * 2654435761L)).take(limit)
    }

    // ---- 聚合页用（模块 / 方法照 iOS QQMusicAPI.operation，req_1） ----

    private suspend fun operation(module: String, method: String, param: JSONObject): JSONObject {
        val json = musicu(JSONObject().put("comm", comm()).put("req_1", req(module, method, param)))
        return block(json, "req_1")
    }

    /** 推荐歌单（iOS discoveryPlaylists：PlaylistSquare.GetRecommendFeed；登录了走账号通道拿个性化）。 */
    suspend fun discoveryPlaylists(limit: Int = 30): List<PlaylistInfo> {
        val p = JSONObject().put("From", 0).put("Size", minOf(60, limit))
        val d = if (isLoggedIn) runCatching { collection("music.playlist.PlaylistSquare", "GetRecommendFeed", p) }.getOrNull()
            ?: operation("music.playlist.PlaylistSquare", "GetRecommendFeed", p) else operation("music.playlist.PlaylistSquare", "GetRecommendFeed", p)
        return d.arr("List").mapObjects { it.obj("Playlist") }.mapNotNull(::feedPlaylist).distinctBy { it.id }
    }

    /** iOS feedPlaylist：row.basic（cover 里挑一张）。 */
    private fun feedPlaylist(row: JSONObject): PlaylistInfo? {
        val b = row.obj("basic") ?: return null
        val id = listOf("tid", "dissid", "diss_id").map { b.optLong(it) }.firstOrNull { it > 0 } ?: return null
        val name = (b.str("title") ?: b.str("dissname") ?: b.str("name") ?: return null).trim()
        val c = b.obj("cover")
        val cover = listOf("default_url", "big_url", "medium_url", "small_url").firstNotNullOfOrNull { c?.str(it)?.takeIf { s -> s.isNotEmpty() } } ?: b.str("picurl")
        return PlaylistInfo(Platform.QQ, id.toString(), name, cover?.replace("http://", "https://"), b.optInt("song_cnt"),
            b.obj("creator")?.str("nick"), listOf("play_cnt", "listennum", "visitnum").map { b.optLong(it) }.firstOrNull { it > 0 } ?: 0)
    }

    data class Category(val id: Int, val name: String)

    /** 歌单广场分类（iOS playlistCategories：music.web_category_svr.get_hot_category）。 */
    suspend fun playlistCategories(): List<Category> {
        val seen = HashSet<Int>()
        return operation("music.web_category_svr", "get_hot_category", JSONObject().put("qq", "")).arr("category")
            .mapObjects { it.arr("items").mapObjects { i -> i } }.flatten().mapNotNull { i ->
                val id = i.optInt("item_id"); val n = i.str("item_name")
                if (id > 0 && !n.isNullOrEmpty() && seen.add(id)) Category(id, n) else null
            }
    }

    /** 某分类歌单一页（iOS categoryPlaylists：每页 25，page 从 0 起）：返回 (歌单, 还有下一页)。 */
    suspend fun categoryPlaylists(id: Int, page: Int): Pair<List<PlaylistInfo>, Boolean> {
        val d = operation("music.playlist.PlayListCategory", "get_category_content",
            JSONObject().put("caller", "0").put("category_id", id).put("page", page).put("size", 25).put("use_page", 1))
        val c = d.obj("content") ?: throw ApiException("QQ 分类歌单返回异常")
        val rows = c.arr("v_item").mapObjects(::feedPlaylist)
        return rows to ((page + 1) * 25 < c.optInt("total_cnt") && rows.isNotEmpty())
    }

    private fun recSongs(a: org.json.JSONArray?): List<Song> = a.mapObjects { o ->
        var x: JSONObject = o
        for (k in listOf("songInfo", "songinfo", "track_info", "trackInfo", "data", "song")) {
            if (x.has("mid") || x.has("songmid")) break
            x.obj(k)?.let { x = it }
        }
        parseSong(x)
    }

    /** 新歌速递（iOS newSongs：newsong.NewSongServer type 5）。 */
    suspend fun newSongs(): List<Song> = recSongs(operation("newsong.NewSongServer", "get_new_song_info", JSONObject().put("type", 5)).arr("songlist"))

    /** 电台列表（iOS radios：pf.radiosvr.GetRadiolist，要登录）。 */
    suspend fun radios(): List<PlaylistInfo> {
        val d = collection("pf.radiosvr", "GetRadiolist", JSONObject().put("uin", uin ?: ""))
        val seen = HashSet<Int>()
        return d.arr("radio_list").mapObjects { it }.flatMap { g -> g.arr("list").mapObjects { r ->
            val id = r.optInt("id").takeIf { it > 0 && seen.add(it) } ?: return@mapObjects null
            PlaylistInfo(Platform.QQ, "radio:$id", r.str("title")?.takeIf { it.isNotEmpty() } ?: return@mapObjects null,
                r.str("pic_url")?.replace("http://", "https://"), 0, "电台")
        } }
    }

    /** 电台的一批歌（iOS radioSongs：GetRadiosonglist num 9）。 */
    suspend fun radioSongs(id: Int): List<Song> =
        recSongs(collection("pf.radiosvr", "GetRadiosonglist", JSONObject().put("id", id).put("firstplay", 0).put("num", 9)).arr("track_list"))

    suspend fun hotKeys(limit: Int = 10): List<String> =
        operation("music.musicsearch.HotkeyService", "GetHotkeyForQQMusicMobile", JSONObject())
            .arr("vec_hotkey").mapObjects { it.str("query") }.take(limit)

    suspend fun searchSuggestions(keyword: String): List<String> {
        val d = operation("music.smartboxCgi.SmartBoxCgi", "GetSmartBoxResult", JSONObject()
            .put("search_id", Random.nextLong(100_000_000_000_000_000L, 999_999_999_999_999_999L).toString())
            .put("query", keyword).put("num_per_page", 0).put("page_idx", 0))
        val seen = HashSet<String>()
        return d.arr("items").mapObjects { r -> if (r.optInt("type", -1) == 0) r.str("hint")?.trim()?.takeIf { it.isNotEmpty() && seen.add(it) } else null }
    }

    data class Chart(val id: Int, val name: String, val cover: String?)

    /** 榜单总览；去掉 MV / 有声 / 电台（iOS isNonSongTopList） */
    suspend fun topLists(): List<Chart> {
        val j = get("https://c.y.qq.com/v8/fcg-bin/fcg_myqq_toplist.fcg?format=json")
        return (j.obj("data") ?: j).arr("topList").mapObjects { o ->
            val id = o.optInt("id").takeIf { it > 0 } ?: return@mapObjects null
            val name = o.str("topTitle") ?: o.str("title") ?: ""
            if (id == 201 || id == 75 || name.lowercase().contains("mv") || name.contains("有声") || name.contains("电台")) null
            else Chart(id, name, o.str("picUrl")?.replace("http://", "https://"))
        }
    }

    data class Singer(val mid: String, val name: String, val cover: String?)

    /** 带筛选的歌手页（iOS qqSingerPage：area / sex，-100 = 全部，每页 80）。 */
    suspend fun singersPage(area: Int, sex: Int, page: Int): List<Singer> =
        operation("music.musichallSinger.SingerList", "GetSingerListIndex", JSONObject()
            .put("area", area).put("sex", sex).put("genre", -100).put("index", -100).put("sin", (page - 1) * 80).put("cur_page", page))
            .arr("singerlist").mapObjects { r ->
                val mid = r.str("singer_mid") ?: return@mapObjects null
                Singer(mid, r.str("singer_name") ?: return@mapObjects null,
                    r.str("singer_pic")?.takeIf { it.isNotEmpty() }?.replace("http://", "https://") ?: "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg")
            }

    suspend fun singers(limit: Int = 80): List<Singer> =
        operation("music.musichallSinger.SingerList", "GetSingerListIndex", JSONObject()
            .put("area", -100).put("sex", -100).put("genre", -100).put("index", -100).put("sin", 0).put("cur_page", 1))
            .arr("singerlist").mapObjects { r ->
                val mid = r.str("singer_mid") ?: return@mapObjects null
                Singer(mid, r.str("singer_name") ?: return@mapObjects null,
                    r.str("singer_pic")?.replace("http://", "https://") ?: "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg")
            }.take(limit)

    /** iOS searchArtists 的兜底链：smartbox_new 联想 → 歌曲搜索结果里的歌手去重。 */
    suspend fun searchSingers(keyword: String, limit: Int = 30): List<Singer> {
        val enc = java.net.URLEncoder.encode(keyword, "UTF-8")
        val box = runCatching { get("https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&s_from=pc_header&type=1&key=$enc") }.getOrNull()
        val list = box?.obj("data")?.obj("singer")?.arr("itemlist").mapObjects { r ->
            val name = r.str("name") ?: return@mapObjects null
            val mid = r.str("mid") ?: return@mapObjects null
            Singer(mid, name, r.str("pic")?.replace("http://", "https://") ?: "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg")
        }.take(limit)
        if (list.isNotEmpty()) return list
        val seen = HashSet<String>(); val out = ArrayList<Singer>()
        for (s in runCatching { search(keyword, 40) }.getOrDefault(emptyList())) for (a in s.artists) {
            if (a.name.isBlank() || a.id.isBlank() || !seen.add(a.name)) continue
            out += Singer(a.id, a.name, "https://y.gtimg.cn/music/photo_new/T001R300x300M000${a.id}.jpg")
            if (out.size >= limit) return out
        }
        return out
    }

    suspend fun artistHotSongs(mid: String, limit: Int = 60): List<Song> =
        operation("musichall.song_list_server", "GetSingerSongList", JSONObject()
            .put("singerMid", mid).put("order", 1).put("begin", 0).put("num", limit))
            .arr("songList").mapObjects { parseSong(it.obj("songInfo") ?: it) }

    suspend fun topListSongs(topId: Int, limit: Int = 30): List<Song> {
        val json = get("https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?format=json&page=detail&type=top&topid=$topId&song_begin=0&song_num=$limit")
        return json.arr("songlist").mapObjects { parseSong(it.obj("data") ?: it) }
    }

    suspend fun playlistSongs(id: String): List<Song> {
        val url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0" +
            "&new_format=1&disstid=$id&loginUin=${uin ?: 0}&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8" +
            "&notice=0&platform=yqq.json&needNewCode=0"
        val json = get(url, "https://y.qq.com/n/yqq/playlist")
        val list = json.arr("cdlist")?.optJSONObject(0)?.arr("songlist")
        return list.mapObjects { parseSong(it.obj("track_info") ?: it) }
    }

    suspend fun userPlaylists(): List<PlaylistInfo> {
        val u = uin ?: return emptyList()
        val out = ArrayList<PlaylistInfo>()
        val created = runCatching {
            get("https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss?hostUin=0&hostuin=$u&sin=0&size=200&g_tk=$gtk" +
                "&loginUin=$u&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0",
                "https://y.qq.com/portal/profile.html")
        }.getOrNull()
        val rows = (created?.obj("data") ?: created)?.arr("disslist")
        val lists = rows.mapObjects(::parsePlaylist)
        // 首数先看歌单列表里「我喜欢」那行；没给就数一遍歌（iOS 取 likedIDs 和 trackCount 里大的）
        val liked = lists.firstOrNull { it.id == LIKED_ID }?.trackCount?.takeIf { it > 0 }
            ?: try { likedSongs().size } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { 0 }
        out += PlaylistInfo(Platform.QQ, LIKED_ID, "我的喜欢", "https://y.gtimg.cn/mediastyle/global/img/cover_like.png", liked)
        out += lists.filter { it.id != LIKED_ID && !it.name.contains("空间") }
        return out
    }

    /** 我的喜欢（dirid 201）。 */
    suspend fun likedSongs(): List<Song> {
        val param = JSONObject().put("new_format", 1).put("disstid", 201).put("dirid", 201)
            .put("song_begin", 0).put("song_num", 1000).put("enc_host_uin", store.get(KEY_EUIN) ?: uin)
            .put("onlysonglist", 0).put("userinfo", 1)
        val json = musicu(JSONObject().put("comm", comm()).put("req_1", req("music.srfDissInfo.DissInfo", "CgiGetDiss", param)))
        val data = block(json, "req_1")
        return data.arr("songlist").mapObjects { parseSong(it.obj("track_info") ?: it) }
    }

    // ---- 歌手详情：专辑 / 相似歌手 / 关注（iOS QQMusicAPI.artistAlbums / similarArtists / followArtist） ----

    data class SingerAlbum(val mid: String, val name: String, val cover: String, val year: String, val size: Int)

    suspend fun singerAlbums(mid: String, limit: Int = 30): List<SingerAlbum> {
        val d = operation("music.musichallAlbum.AlbumListServer", "GetAlbumList",
            JSONObject().put("singerMid", mid).put("order", 1).put("begin", 0).put("num", limit))
        val seen = HashSet<String>()
        return d.arr("albumList").mapObjects { raw ->
            val a = raw.obj("albumInfo") ?: raw
            val id = a.str("albumMid") ?: a.str("albumMID") ?: a.str("mid") ?: return@mapObjects null
            val name = a.str("albumName") ?: a.str("name") ?: return@mapObjects null
            if (!seen.add(id)) return@mapObjects null
            val date = a.str("publishDate") ?: a.str("pubTime") ?: ""
            SingerAlbum(id, name, "https://y.gtimg.cn/music/photo_new/T002R300x300M000$id.jpg", date.take(4).takeIf { it.all(Char::isDigit) }.orEmpty(),
                listOf("totalNum", "songnum", "songNum").map { a.optInt(it) }.firstOrNull { it > 0 } ?: 0)
        }
    }

    suspend fun similarSingers(mid: String): List<Singer> =
        operation("music.SimilarSingerSvr", "GetSimilarSingerList", JSONObject().put("singerMid", mid).put("number", 10))
            .arr("singerlist").mapObjects { r ->
                val m = r.str("singerMid") ?: return@mapObjects null
                Singer(m, r.str("singerName") ?: return@mapObjects null,
                    r.str("singerPic")?.replace("http://", "https://") ?: "https://y.gtimg.cn/music/photo_new/T001R300x300M000$m.jpg")
            }

    /** 关注 / 取关歌手：网页 Concern 接口走 zzc 签名 + ag-1 封装（iOS QQMusicCollectionTransport.webArtistCall；密钥是网页端公开的协议常量）。 */
    suspend fun setSingerFollowed(mid: String, follow: Boolean): Unit = renewingOnExpiry {
        if (singerFollowed(mid) == follow) return@renewingOnExpiry
        webArtistCall("cgi_concern_user_v2", JSONObject().put("opertype", if (follow) 0 else 1).put("source", 0)
            .put("userinfo", JSONObject().put("userid", mid).put("usertype", 1)).put("encrypt_singerid", 1))
    }

    suspend fun singerFollowed(mid: String): Boolean {
        val d = webArtistCall("cgi_qry_concern_status", JSONObject()
            .put("vec_userinfo", JSONArray().put(JSONObject().put("userid", mid).put("usertype", 1))).put("opertype", 5).put("encrypt_singerid", 1))
        val m = d.optJSONObject("map_singer_status") ?: throw ApiException("QQ 关注状态返回异常")
        return m.opt(mid).let { it == true || (it as? Number)?.toInt() == 1 }
    }

    private suspend fun webArtistCall(method: String, params: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val u = uin ?: throw ApiException("QQ 音乐未登录"); val k = musicKey ?: throw ApiException("QQ 音乐未登录")
        val lt = store.get(KEY_LT) ?: "2"
        val owner: Any = if (u.length < 14) (u.toLongOrNull() ?: 0L) else u
        val comm = JSONObject().put("cv", 4747474).put("ct", 24).put("format", "json").put("inCharset", "utf-8").put("outCharset", "utf-8")
            .put("notice", 0).put("platform", "yqq.json").put("needNewCode", 1).put("uin", owner).put("g_tk", hash5381(k)).put("g_tk_new_20200303", hash5381(k))
        val body = JSONObject().put("comm", comm).put("req_0", JSONObject().put("module", "Concern.ConcernSystemServer").put("method", method).put("param", params))
            .toString().toByteArray()
        val key = javax.crypto.spec.SecretKeySpec(intArrayOf(189, 48, 95, 16, 208, 255, 116, 182, 239, 84, 218, 184, 53, 181, 225, 207).map { it.toByte() }.toByteArray(), "AES")
        val nonce = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, nonce)) }
        val sealed = nonce + c.doFinal(body)
        val url = "https://u6.y.qq.com/cgi-bin/musics.fcg?_=${System.currentTimeMillis()}&encoding=ag-1&sign=${zzcSign(body)}"
        val req = Request.Builder().url(url)
            .header("Accept", "application/octet-stream").header("Origin", "https://y.qq.com").header("Referer", "https://y.qq.com/")
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("Cookie", "$cookieHeader; tmeLoginType=$lt")
            .post(java.util.Base64.getEncoder().encodeToString(sealed).toRequestBody("text/plain".toMediaType())).build()
        val raw = http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("QQ 网络错误 (${r.code})", r.code)
            r.body?.bytes() ?: ByteArray(0)
        }
        val mask = intArrayOf(122, 63, 140, 29, 94, 155, 47, 10, 108, 77, 126, 139, 31, 58, 92, 157, 14, 43, 111, 74, 129)
        val text = String(ByteArray(raw.size) { (raw[it].toInt() xor mask[it % mask.size]).toByte() })
        val json = parse(text)
        val code = json.optInt("code", -1); if (code in EXPIRED) throw ApiException("QQ 音乐登录已过期", code)
        if (code != 0) throw ApiException("QQ 音乐 $method 失败（$code）", code)
        val blk = json.optJSONObject("req_0") ?: throw ApiException("QQ 音乐 $method 返回异常")
        val bc = blk.optInt("code", -1); if (bc in EXPIRED) throw ApiException("QQ 音乐登录已过期", bc)
        if (bc != 0) throw ApiException("QQ 音乐 $method 失败（$bc）", bc)
        blk.optJSONObject("data") ?: throw ApiException("QQ 音乐 $method 返回异常")
    }

    // ---- 收藏专辑 / 关注歌手（iOS QQMusicAPI.favoriteAlbums / followedArtists） ----

    data class AlbumBrief(val mid: String, val name: String, val artist: String, val cover: String, val size: Int)

    /** 遇到登录过期码强制续期一次再重试（iOS renewedCredential(after:)）。 */
    private suspend fun <T> renewingOnExpiry(op: suspend () -> T): T = try { op() } catch (e: ApiException) {
        if (e.code in EXPIRED && refreshCredentialIfNeeded(force = true)) op() else throw e
    } catch (e: QQLoginException) {
        if (e.code in EXPIRED && refreshCredentialIfNeeded(force = true)) op() else throw e
    }

    suspend fun favoriteAlbums(): List<AlbumBrief> = renewingOnExpiry {
        val u = uin ?: throw ApiException("QQ 音乐未登录")
        val out = ArrayList<AlbumBrief>(); val seen = HashSet<String>(); var offset = 0
        for (page in 0 until 100) {
            val json = get("https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg?ct=20&cid=205360956&userid=$u&reqtype=2&sin=$offset&ein=${offset + 99}&format=json")
            val code = json.optInt("code", 0)
            if (code in EXPIRED) throw ApiException("QQ 音乐登录已过期，请重新扫码登录", code)
            if (code != 0) throw ApiException("QQ 收藏专辑读取失败 ($code)", code)
            val data = json.obj("data") ?: throw ApiException("QQ 收藏专辑返回异常")
            val rows = data.arr("albumlist")
            val before = out.size
            rows.mapObjects { it }.forEach { r ->
                val mid = r.str("albummid") ?: r.str("albumMid") ?: r.str("mid") ?: return@forEach
                val name = r.str("albumname") ?: r.str("albumName") ?: r.str("title") ?: r.str("name") ?: return@forEach
                if (!seen.add(mid)) return@forEach
                val singers = (r.arr("singers") ?: r.arr("singer")).mapObjects { it.str("name") ?: it.str("singername") }.joinToString(" / ")
                out += AlbumBrief(mid, name, singers.ifEmpty { r.str("singername").orEmpty() },
                    "https://y.gtimg.cn/music/photo_new/T002R500x500M000$mid.jpg", r.optString("songnum").toIntOrNull() ?: 0)
            }
            offset += rows?.length() ?: 0
            if (out.size == before || !(data.optInt("has_more") == 1 || offset < data.optInt("totalalbum"))) break
        }
        out
    }

    /** 关注的歌手：走 musicu 登录态通道，HostUin 要加密 uin（老会话没存就从主页补）。 */
    suspend fun followedArtists(): List<Singer> = renewingOnExpiry {
        val u = uin ?: throw ApiException("QQ 音乐未登录"); val k = musicKey ?: throw ApiException("QQ 音乐未登录")
        val lt = store.get(KEY_LT)?.toIntOrNull() ?: 2
        var host = store.get(KEY_EUIN).orEmpty()
        if (host.isEmpty()) {
            host = runCatching { get("https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&ct=20&userid=0&reqfrom=1&reqtype=0&format=json") }
                .getOrNull()?.obj("data")?.obj("creator")?.str("encrypt_uin").orEmpty()
            if (host.isNotEmpty()) store.put(KEY_EUIN, host)
        }
        val out = ArrayList<Singer>(); val seen = HashSet<String>(); var offset = 0
        for (page in 0 until 100) {
            val data = login.followList(host, offset, u, k, lt)
            val list = data.arr("List") ?: throw ApiException("QQ 关注歌手返回异常")
            val before = out.size
            list.mapObjects { it }.forEach { r ->
                val mid = r.str("MID") ?: return@forEach
                if (seen.add(mid)) out += Singer(mid, r.str("Name").orEmpty(), "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg")
            }
            offset += list.length()
            if (out.size == before || data.optInt("HasMore") != 1) break
        }
        out
    }

    suspend fun albumSongs(mid: String): List<Song> {
        val out = ArrayList<Song>(); val seen = HashSet<String>(); var begin = 0
        while (true) {
            val list = operation("music.musichallAlbum.AlbumSongList", "GetAlbumSongList",
                JSONObject().put("albumMid", mid).put("begin", begin).put("num", 100).put("order", 2)).let { it.arr("songList") ?: it.arr("songlist") }
            val page = list.mapObjects { parseSong(it.obj("songInfo") ?: it) }
            val fresh = page.filter { seen.add(it.id) }
            out += fresh; begin += list?.length() ?: 0
            if ((list?.length() ?: 0) < 100 || fresh.isEmpty()) break
        }
        return out
    }

    suspend fun account(): Account? {
        val u = uin ?: return null
        val json = runCatching {
            get("https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&ct=20&userid=$u&reqfrom=1&reqtype=0&format=json")
        }.getOrNull()
        val creator = json?.obj("data")?.obj("creator")
        return Account(Platform.QQ, u, creator?.str("nick") ?: store.get(KEY_NICK) ?: "QQ $u", creator?.str("headpic"))
    }

    /** vkey 取播放地址。从目标音质往下降档；拿不到返回 null（多半是版权/会员限制）；一档都没拿到且是网络问题就抛出来，别说成「放不了」。 */
    suspend fun streamUrl(song: Song, preferred: Quality): StreamInfo? {
        val tiers = listOf(Quality.HIRES to "RS01", Quality.LOSSLESS to "F000", Quality.EXHIGH to "M800",
            Quality.STANDARD to "M500", Quality.STANDARD to "C400")
            .filter { it.first.ordinal <= preferred.ordinal }
        // 详情和第一档一起问，只用来跳过明确没有文件的高档（iOS definitelyLacks）
        val detail = probeScope.async { runCatching { fileSizes(song.id) }.getOrNull() }
        var netError: java.io.IOException? = null
        try {
            for ((i, t) in tiers.withIndex()) {
                val (q, br) = t
                if (i > 0 && kotlinx.coroutines.withTimeoutOrNull(3_000) { detail.await() }?.get(br)?.let { it <= 0 } == true) continue
                val url = try { vkey(song.id, song.mediaMid, br) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: java.io.IOException) { netError = e; null } catch (e: Exception) { null } ?: continue
                return StreamInfo(url, q.value, trial = false)
            }
            netError?.let { throw it }
            return null
        } finally { detail.cancel() }
    }

    private val sizeCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Map<String, Double>>>()

    /** 各高档文件大小，30 分钟内复用；详情没给的档不放进来（不代表没有）。 */
    private suspend fun fileSizes(songmid: String): Map<String, Double>? {
        val now = System.currentTimeMillis()
        sizeCache[songmid]?.let { if (now - it.first < 30 * 60_000) return it.second }
        val json = musicu(JSONObject().put("comm", comm().put("uin", uin ?: "0"))
            .put("songinfo", req("music.pf_song_detail_svr", "get_song_detail_yqq", JSONObject().put("song_mid", songmid))))
        val file = json.obj("songinfo")?.obj("data")?.obj("track_info")?.obj("file") ?: return null
        val sizes = mapOf("RS01" to "size_hires", "F000" to "size_flac", "M800" to "size_320mp3")
            .mapNotNull { (br, k) -> file.optDouble(k).takeIf { !it.isNaN() }?.let { br to it } }.toMap()
        sizeCache[songmid] = now to sizes
        return sizes
    }

    private suspend fun vkey(songmid: String, mediaMid: String?, br: String): String? {
        val ext = when { br.startsWith("F") || br == "RS01" -> "flac"; br.startsWith("C") -> "m4a"; else -> "mp3" }
        val mid = mediaMid?.takeIf { it.isNotEmpty() } ?: songmid
        val names = linkedSetOf("$br$songmid$mid.$ext", "$br$mid.$ext", "$br$songmid$songmid.$ext", "$br$songmid.$ext").toList()
        val u = uin ?: "0"
        val param = JSONObject().put("filename", JSONArray(names)).put("guid", guid)
            .put("songmid", JSONArray(List(names.size) { songmid })).put("songtype", JSONArray(List(names.size) { 0 }))
            .put("uin", u).put("loginflag", if (isLoggedIn) 1 else 0).put("platform", "20")
        val comm = JSONObject().put("uin", u.toLongOrNull() ?: 0).put("format", "json")
            .put("ct", if (musicKey == null) 24 else 19).put("cv", 0).put("g_tk", gtk)
        musicKey?.let { comm.put("authst", it) }
        val payload = JSONObject().put("comm", comm)
            .put("req", req("CDN.SrfCdnDispatchServer", "GetCdnDispatch", JSONObject().put("guid", guid).put("calltype", 0).put("userip", "")))
            .put("req_0", req("vkey.GetVkeyServer", "CgiGetVkey", param))
        val url = BASE.toHttpUrl().newBuilder().addQueryParameter("format", "json")
            .addQueryParameter("data", payload.toString()).build()
        val json = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:80.0) Gecko/20100101 Firefox/80.0")
                .header("Referer", "https://y.qq.com/").header("Origin", "https://y.qq.com")
                .header("Cookie", cookieHeader).build()).execute().use { parse(it.body?.string().orEmpty()) }
        }
        val data = json.obj("req_0")?.obj("data") ?: return null
        // vkey 会给出假链接（拿到地址但 CDN 回 404）：所有文件名 × 所有节点一起探测，谁先确认可播用谁（iOS vkeyResult）
        val purls = data.arr("midurlinfo").mapObjects { it.str("purl")?.takeIf { p -> p.isNotEmpty() } }
        if (purls.isEmpty()) return null
        val sips = data.arr("sip")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val candidates = ArrayList<String>()
        val bases = cdn.excluding(cdnBases(sips))
        for (purl in purls) {
            if (purl.startsWith("http")) { candidates += purl; continue }
            for (base in bases) candidates += base + purl.removePrefix("/")
        }
        return firstPlayable(candidates)
    }

    private fun cdnBases(sips: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in sips + listOf("https://isure.stream.qqmusic.qq.com/", "https://dl.stream.qqmusic.qq.com/",
            "https://ws.stream.qqmusic.qq.com/", "https://streamoc.music.tc.qq.com/")) {
            var base = raw.trim(); if (base.isEmpty()) continue
            if (!base.startsWith("http://") && !base.startsWith("https://")) base = "https://$base"
            // 域名节点统一走 HTTPS；按 IP 下发的节点证书对不上，只能保留 HTTP（同 iOS）
            val host = base.substringAfter("://").substringBefore("/")
            if (base.startsWith("http://") && !host.all { it.isDigit() || it == '.' || it == ':' }) base = "https://" + base.removePrefix("http://")
            out += if (base.endsWith("/")) base else "$base/"
        }
        return out.toList()
    }

    /** 0 = 确认可播，1 = 明确拒绝（403/404/410/451 或回的是网页），2 = 说不准（超时、节点不支持 Range）。 */
    private fun probe(url: String): Int = try {
        probeHttp.newCall(Request.Builder().url(url).header("Range", "bytes=0-2047")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:80.0) Gecko/20100101 Firefox/80.0")
            .header("Referer", "https://y.qq.com/").header("Origin", "https://y.qq.com").build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty().lowercase()
            when {
                r.code in listOf(403, 404, 410, 451) -> 1
                r.code != 200 && r.code != 206 -> 2
                type.contains("text/html") || type.contains("application/json") -> 1
                else -> 0
            }
        }
    } catch (e: Exception) { 2 }

    private val probeScope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private val cdn = CdnRace(probeScope)
    private val probeHttp by lazy { http.newBuilder().callTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build() }

    /** 全部明确拒绝 = 这一档没有文件（返回 null 去试下一档）；没人能确认时把第一个没被拒的交给播放器。 */
    private suspend fun firstPlayable(candidates: List<String>): String? {
        if (candidates.isEmpty()) return null
        val t0 = System.nanoTime()
        val r = cdn.race(candidates, ::probe)
        val pick = r.winner ?: candidates.firstOrNull { CdnRace.file(it) !in r.refused }
        fun tag(u: String) = CdnRace.host(u) + "/" + CdnRace.file(u).take(4)
        android.util.Log.i("YinDuo", "QQ 探测 候选=${candidates.size} 确认=${r.winner?.let(::tag)} 拒绝文件=${r.refused.size}/${r.files} " +
            "选=${pick?.let(::tag)} 慢节点=${r.stalled} 用时=${(System.nanoTime() - t0) / 1_000_000}ms")
        return pick
    }

    /** 返回 (lrc, 翻译)。 */
    suspend fun lyric(songmid: String): Pair<String, String> {
        val json = get("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$songmid&format=json&nobase64=1&g_tk=5381",
            "https://y.qq.com/portal/player.html")
        return json.str("lyric").orEmpty().let(::unescape) to json.str("trans").orEmpty().let(::unescape)
    }

    // ---- 评论 / 收藏 / 歌单写入（iOS QQMusicAPI.comments / like / createPlaylist / playlist track update） ----

    private suspend fun postForm(url: String, body: Map<String, Any>): JSONObject = withContext(Dispatchers.IO) {
        val form = okhttp3.FormBody.Builder().apply { body.forEach { (k, v) -> add(k, v.toString()) } }.build()
        val req = Request.Builder().url(url).header("User-Agent", MOBILE_UA).header("Referer", "https://y.qq.com/")
            .header("Cookie", "uin=0; qqmusic_fromtag=66").post(form).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException("QQ 网络错误 (${r.code})", r.code)
            parse(r.body?.string().orEmpty())
        }
    }

    /** mid → 数字 songid（评论、收藏、加歌单都认数字 id）。 */
    suspend fun songId(mid: String): Long {
        val d = operation("music.trackInfo.UniformRuleCtrl", "CgiGetTrackInfo",
            JSONObject().put("mids", org.json.JSONArray().put(mid)).put("types", org.json.JSONArray().put(0)))
        return d.arr("tracks")?.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 } ?: throw ApiException("QQ 音乐无法确认歌曲编号")
    }

    /** QQ 评论不分热门 / 最新：第 0 页 = 热评 + 普通评论，往后只有普通评论。 */
    suspend fun comments(mid: String, offset: Int, limit: Int = 20): me.rrmm.yinduo.model.CommentPage {
        val size = minOf(maxOf(limit, 1), 25); val page = offset / size
        val json = postForm("https://c.y.qq.com/base/fcgi-bin/fcg_global_comment_h5.fcg?format=json&cid=205360772&reqtype=2",
            mapOf("biztype" to 1, "topid" to songId(mid), "LoginUin" to 0, "cmd" to 8, "pagenum" to page, "pagesize" to size))
        val hot = if (page == 0) json.obj("hot_comment")?.arr("commentlist").mapObjects { it } else emptyList()
        val normal = json.obj("comment")?.arr("commentlist").mapObjects { it }
        val total = json.obj("comment")?.optInt("commenttotal") ?: 0
        val seen = HashSet<String>(); val out = ArrayList<me.rrmm.yinduo.model.Comment>()
        for (o in hot + normal) {
            val key = o.optString("rootcommentid") + "_" + o.optString("commentid")
            if (key == "_" || !seen.add(key)) continue
            val content = QQEmoji.decode(o.optString("rootcommentcontent")).replace("\\n", "\n")
            if (content.isEmpty()) continue
            val nick = (o.str("nick") ?: o.str("rootcommentnick").orEmpty()).removePrefix("@")
            val t = o.optLong("time")
            out += me.rrmm.yinduo.model.Comment(key, nick, o.str("avatarurl"), content, o.optInt("praisenum"), if (t > 0) t * 1000 else System.currentTimeMillis())
        }
        // 有些歌 commenttotal 回 0 但评论照样有（接口同时给 morecomment=1）：总数不可信时按 morecomment 判断能不能翻页
        val more = if (total > 0) out.isNotEmpty() && offset + out.size < total else normal.isNotEmpty() && json.optInt("morecomment") == 1
        return me.rrmm.yinduo.model.CommentPage(out, total, more)
    }

    /** 带登录态的收藏 / 歌单通道（iOS collectionOperation → QQMusicCollectionTransport.call）。 */
    private suspend fun collection(module: String, method: String, param: JSONObject): JSONObject {
        val u = uin ?: throw ApiException("QQ 音乐未登录"); val k = musicKey ?: throw ApiException("QQ 音乐未登录")
        return login.call(module, method, param, u, k, store.get(KEY_LT)?.toIntOrNull() ?: 2)
    }

    private fun checkRet(d: JSONObject, what: String) {
        if (!d.has("retCode")) throw ApiException("QQ 音乐${what}返回异常")
        val rc = d.optInt("retCode", -1); if (rc != 0) throw ApiException("QQ 音乐${what}失败（$rc）", rc)
    }

    suspend fun isLiked(mid: String): Boolean = renewingOnExpiry {
        val d = collection("music.musicasset.SongFavRead", "IsSongFanByMid", JSONObject().put("v_songMid", org.json.JSONArray().put(mid)))
        d.optJSONObject("m_fan")?.optBoolean(mid, false) ?: false
    }

    /** 收藏 / 取消收藏（我喜欢 = dirId 201）：先读状态，已经是目标状态就不发写请求。 */
    suspend fun setLiked(mid: String, liked: Boolean): Unit = renewingOnExpiry {
        if (isLiked(mid) == liked) return@renewingOnExpiry
        val d = collection("music.musicasset.PlaylistDetailWrite", if (liked) "AddSonglist" else "DelSonglist",
            JSONObject().put("dirId", 201).put("v_songInfo", org.json.JSONArray().put(JSONObject().put("songId", songId(mid)).put("songType", 0))))
        checkRet(d, "收藏")
    }

    private val dirIds = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** 自建歌单 tid → dirId（只认当前账号自己建的，1..199）。 */
    private suspend fun dirIdOf(tid: String): Int {
        dirIds[tid]?.let { return it }
        val u = uin ?: throw ApiException("QQ 音乐未登录")
        val created = get("https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss?hostUin=0&hostuin=$u&sin=0&size=200&g_tk=$gtk" +
            "&loginUin=$u&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0", "https://y.qq.com/portal/profile.html")
        val row = (created.obj("data") ?: created).arr("disslist").mapObjects { it }.firstOrNull { it.optLong("tid").toString() == tid }
        val dir = row?.let { it.optInt("dirid", it.optInt("dirId")) } ?: 0
        if (dir !in 1..199) throw ApiException("只能修改当前 QQ 音乐账号的自建歌单")
        dirIds[tid] = dir
        return dir
    }

    suspend fun addToPlaylist(tid: String, mid: String): Unit = renewingOnExpiry {
        val d = collection("music.musicasset.PlaylistDetailWrite", "AddSonglist",
            JSONObject().put("dirId", dirIdOf(tid)).put("v_songInfo", org.json.JSONArray().put(JSONObject().put("songId", songId(mid)).put("songType", 0))))
        checkRet(d, "加歌")
    }

    suspend fun createPlaylist(name: String): String = renewingOnExpiry {
        val d = collection("music.musicasset.PlaylistBaseWrite", "AddPlaylist", JSONObject().put("dirName", name))
        checkRet(d, "创建歌单")
        val r = d.optJSONObject("result")
        val tid = r?.optLong("tid") ?: 0; val dir = r?.optInt("dirId") ?: 0
        if (tid <= 0 || dir !in 1..199) throw ApiException("QQ 音乐尚未确认新歌单，请先刷新「我的歌单」，避免重复创建")
        dirIds[tid.toString()] = dir
        tid.toString()
    }

    suspend fun deletePlaylist(tid: String): Unit = renewingOnExpiry {
        val d = collection("music.musicasset.PlaylistBaseWrite", "DelPlaylist", JSONObject().put("dirId", dirIdOf(tid)))
        checkRet(d, "删除歌单"); dirIds.remove(tid)
    }

    companion object {
        private const val BASE = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        private const val MOBILE_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 QQMusic/9.0.5"
        private const val KEY_UIN = "qq.uin"; private const val KEY_KEY = "qq.key"
        private const val KEY_EUIN = "qq.euin"; private const val KEY_GUID = "qq.guid"
        private const val KEY_LT = "qq.loginType"; private const val KEY_NICK = "qq.nick"; private const val KEY_CRED = "qq.credentials"
        private const val RENEW_LEAD = 6 * 3_600_000L
        private const val RENEW_RETRY = 5 * 60_000L
        const val LIKED_ID = "qq-liked"
        private val EXPIRED = setOf(1000, 4000, 104400, 104401)

        /** 网页 zzc 签名（iOS QQMusicCollectionTransport.webSignature）。 */
        fun zzcSign(body: ByteArray): String {
            val d = java.security.MessageDigest.getInstance("SHA-1").digest(body)
            val hex = d.joinToString("") { "%02X".format(it) }
            val pre = intArrayOf(23, 14, 6, 36, 16, 7, 19).map { hex[it] }.joinToString("")
            val suf = intArrayOf(16, 1, 32, 12, 19, 27, 8, 5).map { hex[it] }.joinToString("")
            val mask = intArrayOf(89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179)
            val mid = java.util.Base64.getEncoder().encodeToString(ByteArray(20) { (d[it].toInt() xor mask[it]).toByte() }).filter { it !in "/+=" }
            return ("zzc$pre$mid$suf").lowercase()
        }

        fun hash5381(s: String): Int {
            var h = 5381
            for (c in s) h += (h shl 5) + c.code
            return h and 0x7fffffff
        }

        /** 兼容 JSONP 和 while(1); 前缀。 */
        fun parse(text: String): JSONObject {
            var t = text.trim().removePrefix("while(1);")
            val a = t.indexOf('{'); val b = t.lastIndexOf('}')
            if (a < 0 || b < a) throw ApiException("QQ 数据解析失败")
            t = t.substring(a, b + 1)
            return JSONObject(t)
        }

        private fun unescape(s: String) = s.replace("&#58;", ":").replace("&#46;", ".").replace("&#32;", " ")
            .replace("&#10;", "\n").replace("&#13;", "").replace("&#45;", "-").replace("&#40;", "(")
            .replace("&#41;", ")").replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&")

        fun parseSong(o: JSONObject): Song? {
            val mid = o.str("mid") ?: o.str("songmid") ?: return null
            val singers = o.arr("singer")
            val album = o.obj("album")
            val albumMid = album?.str("mid") ?: o.str("albummid")
            val pay = o.obj("pay")
            return Song(
                platform = Platform.QQ, id = mid,
                name = o.str("name") ?: o.str("title") ?: o.str("songname") ?: return null,
                artists = singers.mapObjects { s -> Artist(s.str("mid") ?: "", s.str("name") ?: return@mapObjects null) },
                album = album?.str("name") ?: o.str("albumname").orEmpty(),
                albumId = albumMid,
                cover = albumMid?.let { "https://y.gtimg.cn/music/photo_new/T002R300x300M000$it.jpg" },
                durationMs = o.optLong("interval") * 1000,
                vip = (pay?.optInt("pay_play") ?: o.optInt("fee")) == 1,
                mediaMid = o.obj("file")?.str("media_mid") ?: o.str("strMediaMid"),
            )
        }

        fun parsePlaylist(o: JSONObject): PlaylistInfo? {
            val dirid = o.optInt("dirid", o.optInt("dirId"))
            val name = (o.str("diss_name") ?: o.str("dissname") ?: o.str("dirName") ?: o.str("title") ?: return null).trim()
            if (dirid == 201 || name == "我喜欢") return PlaylistInfo(Platform.QQ, LIKED_ID, "我的喜欢", null, o.optInt("song_cnt", o.optInt("songnum")))
            val id = o.optLong("tid").takeIf { it > 0 } ?: o.optLong("dissid").takeIf { it > 0 } ?: return null
            val cover = (o.str("diss_cover") ?: o.str("picurl") ?: o.str("imgurl"))?.replace("http://", "https://")
            return PlaylistInfo(Platform.QQ, id.toString(), name, cover, o.optInt("song_cnt", o.optInt("songnum")))
        }
    }
}
