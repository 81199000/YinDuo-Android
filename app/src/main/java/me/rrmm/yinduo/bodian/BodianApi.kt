package me.rrmm.yinduo.bodian

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.data.MusicRepository.AlbumItem
import me.rrmm.yinduo.data.MusicRepository.ArtistItem
import me.rrmm.yinduo.lyric.LyricLine
import me.rrmm.yinduo.lyric.LyricWord
import me.rrmm.yinduo.model.Account
import me.rrmm.yinduo.model.Artist
import me.rrmm.yinduo.model.Comment
import me.rrmm.yinduo.model.CommentPage
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.PlaylistInfo
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song
import me.rrmm.yinduo.model.StreamInfo
import me.rrmm.yinduo.net.ApiException
import me.rrmm.yinduo.net.Http
import me.rrmm.yinduo.net.KeyValueStore
import me.rrmm.yinduo.net.NeedLoginException
import me.rrmm.yinduo.net.arr
import me.rrmm.yinduo.net.mapObjects
import me.rrmm.yinduo.net.obj
import me.rrmm.yinduo.net.str
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 波点音乐（照 iOS BodianMusicAPI / BodianCatalog 移植）。
 * 协议来源：Mintcolour/bodian-music-api（AGPL-3.0）、ldm0715/bowen_music（GPL-3.0），对外发布前要处理许可证。
 * 只用官方给的普通音频：账号只能试听 / 没权限的歌直接报错，由上层自动换源。登录凭证只存本机。
 */
class BodianApi(private val store: KeyValueStore) {
    companion object {
        private const val ORIGIN = "https://bd-api.kuwo.cn"
        private const val LYRIC_ORIGIN = "https://mlyric.kuwo.cn"
        private const val SESSION = "bodian.session.v1"
        private const val DEVICE = "bodian.device.v1"
        /** 普通音频格式；别的（加密格式）一律不收。 */
        private val PLAIN = setOf("mp3", "flac", "aac", "m4a", "ogg")
        /** 歌单广场的分类（iOS playlistCategories）。 */
        val CATEGORIES = listOf("流行" to 88, "网红" to 77, "动漫" to 84, "古风" to 79, "金曲" to 86, "民谣" to 90,
            "摇滚" to 89, "电音" to 122, "嘻哈" to 91, "老歌" to 85)

        fun md5(t: String): String = MessageDigest.getInstance("MD5").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        fun encode(q: List<Pair<String, String>>) = q.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}" }
        fun sign(path: String, query: String, body: String = ""): String {
            val letters = query.filter { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }.toCharArray().also { it.sort() }.concatToString()
            return md5("kuwotest$letters" + (if (body.isEmpty()) "" else md5(body + "kuwotest")) + path)
        }

        /** 1–20 位、不以 0 开头的数字 id。 */
        fun id(v: String?): String? = v?.takeIf { it.length in 1..20 && it[0] != '0' && it.all { c -> c in '0'..'9' } }

        /** 歌词：同一时间戳第二次出现 = 上一句的翻译；`<a,b>字` 是逐字时间，按 `[kuwo:NN]`（八进制）里的两个系数还原。 */
        fun parseLyric(text: String): List<LyricLine> {
            val factors = Regex("""\[kuwo:([0-7]+)]""").find(text)?.groupValues?.get(1)?.toIntOrNull(8) ?: 11
            val sf = factors / 10; val df = factors % 10
            val head = Regex("""^\[(\d+):(\d+(?:\.\d+)?)]"""); val word = Regex("""<(-?\d+),(-?\d+)>([^<]*)""")
            val out = LinkedHashMap<Long, LyricLine>()
            var timed = sf != 0 && df != 0
            for (raw in text.lineSequence()) {
                val line = raw.trim(); val h = head.find(line) ?: continue
                val start = h.groupValues[1].toLong() * 60_000 + Math.round(h.groupValues[2].toDouble() * 1000)
                val body = line.substring(h.range.last + 1)
                val ws = word.findAll(body).toList()
                val plain = (if (ws.isEmpty()) body else ws.joinToString("") { it.groupValues[3] }).trim()
                val old = out[start]
                if (old != null) { if (plain.isNotEmpty() && old.translation == null) out[start] = old.copy(translation = plain); continue }
                if (ws.isEmpty() && plain.isNotEmpty()) timed = false
                out[start] = LyricLine(start, plain, if (!timed) emptyList() else ws.mapNotNull {
                    val a = it.groupValues[1].toIntOrNull() ?: return@mapNotNull null; val b = it.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                    LyricWord(it.groupValues[3], start + abs((a + b) / (2 * sf)), abs((a - b) / (2 * df)).toLong())
                }.filter { it.text.isNotEmpty() })
            }
            return out.values.filter { it.text.isNotEmpty() }.map { if (timed) it else it.copy(words = emptyList()) }.sortedBy { it.startMs }
        }
    }

    class AuthExpired : Exception("波点音乐登录已失效，请重新扫码")
    private data class Session(val uid: String, val token: String, val nickname: String, val avatar: String?)

    private val client = Http.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    private val device: String by lazy {
        store.get(DEVICE)?.takeIf { it.length == 32 } ?: ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }.also { store.put(DEVICE, it) }
    }
    @Volatile private var session: Session? = store.get(SESSION)?.let { t -> runCatching { JSONObject(t).let { o ->
        Session(id(o.str("uid"))!!, o.str("token")!!, o.str("nickname").orEmpty(), o.str("avatar")) } }.getOrNull() }
    @Volatile private var favoritesId: String? = null

    val isLoggedIn get() = session != null
    fun account(): Account? = session?.let { Account(Platform.BODIAN, it.uid, it.nickname.ifEmpty { "波点用户" }, it.avatar) }
    fun logout() { session = null; favoritesId = null; store.put(SESSION, null) }
    private fun need() = session ?: throw NeedLoginException("波点音乐")

    // ---------------- 请求 ----------------

    private suspend fun call(path: String, params: List<Pair<String, String>> = emptyList(), body: JSONObject? = null, method: String = "GET",
                             signed: Boolean = false, anonymous: Boolean = false, origin: String = ORIGIN, plat: String = "win"): JSONObject = withContext(Dispatchers.IO) {
        val s = if (anonymous) null else session
        val q = (params + listOf("uid" to (s?.uid ?: "-1"), "token" to s?.token.orEmpty())).toMutableList()
        val text = body?.toString().orEmpty()
        if (signed) { q += "timestamp" to System.currentTimeMillis().toString(); q += "sign" to sign(path, encode(q), text) }
        val r = Request.Builder().url("$origin$path?${encode(q)}").method(method, if (method == "GET") null else text.toByteArray().toRequestBody(null))
        for ((k, v) in listOf("User-Agent" to "Dart/3.3 (dart:io)", "plat" to plat, "channel" to "W1", "ver" to "1.1.7", "svrver" to "13",
            "api-ver" to "application/json", "brand" to "Windows", "net" to "wifi", "devid" to device, "qimei36" to device, "Content-Type" to "application/json")) r.header(k, v)
        if (s != null) { r.header("uid", s.uid); r.header("token", s.token) }
        client.newCall(r.build()).execute().use { resp ->
            if (resp.code == 401) throw AuthExpired()
            if (!resp.isSuccessful) throw ApiException("波点音乐返回 ${resp.code}", resp.code)
            val o = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrElse { throw ApiException("波点音乐返回的数据看不懂") }
            when (val c = o.optInt("code", -1)) {
                200 -> o
                11012 -> throw AuthExpired()
                407 -> throw ApiException(o.str("msg") ?: "该资源仅限中国大陆地区使用", c)
                20018 -> throw ApiException("波点音乐没有这首歌的播放权限", c)
                else -> throw ApiException("波点音乐请求被拒绝（$c）", c)
            }
        }
    }

    private suspend fun data(path: String, params: List<Pair<String, String>> = emptyList(), signed: Boolean = false, plat: String = "win") =
        call("/api/$path", params, signed = signed, plat = plat).obj("data") ?: JSONObject()

    private fun page(limit: Int, offset: Int, first: Int): List<Pair<String, String>> {
        val n = limit.coerceIn(1, 100); return listOf("pn" to "${offset / n + first}", "rn" to "$n")
    }

    /** 服务端会漏掉下架的歌，所以按总数翻页，不看这页回来几条。 */
    private suspend fun all(path: String, extra: List<Pair<String, String>>, field: String, first: Int, max: Int = 2000): List<JSONObject> {
        val rows = ArrayList<JSONObject>(); var pn = first
        while (rows.size < max) {
            val d = data(path, extra + listOf("pn" to "$pn", "rn" to "100"))
            val batch = (d.arr("resultList") ?: d.arr(field)).mapObjects { it }
            rows += batch
            val total = if (d.has("total")) d.optInt("total") else null
            if (batch.isEmpty() || !(total?.let { (pn - first + 1) * 100 < it } ?: (batch.size == 100))) break
            pn++
        }
        return rows
    }

    // ---------------- 扫码登录 ----------------

    class Qr(val key: String, val url: String, val expiresAt: Long)
    sealed interface QrState { data object Waiting : QrState; data object Scanned : QrState; data object Expired : QrState; data class LoggedIn(val name: String) : QrState }

    suspend fun qrCode(): Qr {
        val key = call("/api/ucenter/login/qrCode", signed = true, anonymous = true).obj("data")?.str("qrCode") ?: throw ApiException("波点二维码生成失败")
        return Qr(key, "https://bodian-oia.kuwo.cn/bodian/download.html?" + encode(listOf("pageName" to "login_pc", "pt" to "3", "id" to key)), System.currentTimeMillis() + 300_000)
    }

    /** 确认登录后凭证直接存本机。 */
    suspend fun poll(qr: Qr): QrState {
        if (System.currentTimeMillis() > qr.expiresAt) return QrState.Expired
        when (call("/api/ucenter/login/qrCodeStatus", listOf("qrCode" to qr.key), signed = true, anonymous = true).obj("data")?.optInt("status")) {
            1 -> return QrState.Waiting
            2 -> return QrState.Expired
            3 -> {}
            else -> throw ApiException("波点登录状态看不懂")
        }
        val d = try { call("/api/ucenter/users/login", body = JSONObject().put("authType", 10).put("qrCode", qr.key), method = "POST", signed = true, anonymous = true).obj("data") }
            catch (e: ApiException) { if (e.code == 11027) return QrState.Scanned else throw e } ?: JSONObject()
        val u = d.obj("userInfo") ?: d.obj("user") ?: JSONObject()
        val ids = listOfNotNull(id(d.str("id")), id(d.str("uid")), id(u.str("id")), id(u.str("uid"))).distinct()
        val token = d.str("token")?.trim()
        if (ids.size != 1 || token.isNullOrEmpty()) throw ApiException("波点登录返回不完整，请重新扫码")
        val s = Session(ids[0], token, u.str("nickname").orEmpty(), cover(u.str("headImg") ?: u.str("avatarUrl")))
        store.put(SESSION, JSONObject().put("uid", s.uid).put("token", s.token).put("nickname", s.nickname).put("avatar", s.avatar).toString())
        session = s; favoritesId = null
        return QrState.LoggedIn(s.nickname.ifEmpty { "波点用户" })
    }

    /** true 有效 / false 已失效 / null 没问出来（网络问题不算失效）。 */
    suspend fun validity(): Boolean? = if (!isLoggedIn) false else try { favorites(); true } catch (e: AuthExpired) { false }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }

    // ---------------- 搜索 / 榜单 / 歌手 / 专辑 ----------------

    suspend fun search(kw: String, limit: Int = 30, offset: Int = 0): List<Song> =
        data("search/music/list", listOf("keyword" to kw, "correct" to "1") + page(limit, offset, 0)).arr("resultList").mapObjects(::song)
    suspend fun searchArtists(kw: String): List<ArtistItem> =
        data("search/artist/list", listOf("keyword" to kw) + page(30, 0, 0)).arr("resultList").mapObjects(::artist)
    suspend fun suggest(kw: String): List<String> = data("search/tip/v2/list", listOf("keyword" to kw)).arr("resultList").mapObjects { it.str("relword") }
    suspend fun hotWords(): List<String> = data("search/topic/word/list").arr("hotWord").mapObjects { it }.sortedBy { it.optInt("sort") }.mapNotNull { it.str("key") }

    class Chart(val id: String, val name: String, val cover: String?)
    suspend fun charts(): List<Chart> = call("/api/service/home/bangNew").arr("data").mapObjects { it }.flatMap { it.arr("bangList").mapObjects { r ->
        id(r.str("id"))?.let { i -> Chart(i, r.str("name").orEmpty(), cover(r.str("pic"))) } } }.distinctBy { it.id }
    suspend fun chartSongs(id: String, limit: Int): List<Song> =
        data("service/bang/$id/musics", listOf("pn" to "1", "rn" to "${limit.coerceIn(1, 100)}")).let { it.arr("resultList") ?: it.arr("musics") }.mapObjects(::song)

    suspend fun artistSongs(id: String): List<Song> = data("service/artist/music/$id", page(100, 0, 0)).arr("resultList").mapObjects(::song)
    /** 专辑和它的发行年份。 */
    suspend fun artistAlbums(id: String): List<Pair<AlbumItem, String>> = data("service/artist/album/$id", page(100, 0, 0)).arr("resultList")
        .mapObjects { o -> album(o)?.let { it to o.str("showtime").orEmpty().take(4) } }
    suspend fun artistBrief(id: String): String = data("service/artist/$id").obj("artistInfo")?.str("desc").orEmpty()
    suspend fun albumSongs(id: String): List<Song> = all("service/album/music/$id", emptyList(), "resultList", 0).mapNotNull(::song)

    // ---------------- 歌单 / 推荐 ----------------

    /** 「潮趣日推」= 首页第一张 AI 歌单（iOS aiPlaylist(index: 0)）。 */
    suspend fun dailySongs(): List<Song> = data("service/home/aiPlaylistDetail", listOf("index" to "0", "passRecName" to "")).arr("musicList").mapObjects(::song)
    class HomeRow(val type: Int, val lists: List<PlaylistInfo>, val songs: List<Song>)
    /** 首页模块（iOS homeSections）：3 / 10 单曲、5 公开歌单、4 / 11 AI 歌单（按位置打开；第 0 张就是日推，不重复出）。哪个模块没拉到就少那一排。 */
    suspend fun homeRows(): List<HomeRow> = coroutineScope {
        data("service/home/index").arr("moduleList").mapObjects { it }.filter { it.optInt("type") in setOf(3, 4, 5, 10, 11) }.map { m -> async {
            val type = m.optInt("type")
            val d = try { data("service/home/module", listOf("moduleId" to "${m.optInt("id")}")) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return@async null }
            when (type) {
                3, 10 -> HomeRow(type, emptyList(), d.arr("musicList").mapObjects(::song))
                5 -> HomeRow(type, d.arr("songList").mapObjects { playlist(it) }, emptyList())
                else -> HomeRow(type, d.arr("songList").mapObjects { it }.mapIndexedNotNull { i, g ->
                    val pass = g.str("passRecName").orEmpty(); val name = g.str("title") ?: pass; val first = g.arr("songs").mapObjects(::song).firstOrNull()
                    if (i == 0 || name.isEmpty() || first == null) null else PlaylistInfo(Platform.BODIAN, "ai:$i:$pass", name, first.cover, 30)
                }, emptyList())
            }
        } }.mapNotNull { it.await() }.filter { it.lists.isNotEmpty() || it.songs.isNotEmpty() }.distinctBy { it.type }
    }
    suspend fun recommendPlaylists(limit: Int = 30): List<PlaylistInfo> = data("service/finds/playlist").arr("lists").mapObjects { it }
        .flatMap { it.arr("playLists").mapObjects { r -> playlist(r) } }.distinctBy { it.id }.take(limit)
    suspend fun categoryPlaylists(cat: Int, pageNo: Int, size: Int = 30): Pair<List<PlaylistInfo>, Boolean> {
        val d = data("service/category/$cat/playlist", listOf("pn" to "$pageNo", "rn" to "$size")); val rows = d.arr("playLists").mapObjects { it }
        return rows.mapNotNull { playlist(it) } to (rows.isNotEmpty() && if (d.has("total")) pageNo * size < d.optInt("total") else rows.size == size)
    }

    /** 歌单 id 存成「来源:编号」：4 公开歌单、5 自己的歌单、ai 首页 AI 歌单（ai:位置:名字）。 */
    suspend fun playlistSongs(pid: String): List<Song> {
        val src = pid.substringBefore(':', "4"); val i = pid.substringAfter(':')
        if (src == "ai") return data("service/home/aiPlaylistDetail", listOf("index" to i.substringBefore(':'), "passRecName" to i.substringAfter(':', ""))).arr("musicList").mapObjects(::song)
        return all("service/playlist/$i/musicList", listOf("source" to src), "list", 1).mapNotNull(::song)
    }

    private fun me(s: Session) = listOf("userId" to s.uid, "fromUid" to s.uid)
    private suspend fun favorites(): PlaylistInfo? = data("service/playlist/fond", me(need())).let { playlist(it, "5") }?.also { favoritesId = it.id }
    private suspend fun created(): List<PlaylistInfo> = data("service/playlist/userCreate", me(need())).arr("playLists").mapObjects { playlist(it, "5") }
    /** 收藏夹里 sourceType 6 是专辑，其余是歌单。 */
    private suspend fun collected(): List<JSONObject> = all("service/collect/4/list", me(need()), "playLists", 1, 1000)

    /** 「我喜欢」在最前，然后自建、收藏。 */
    suspend fun userPlaylists(): List<PlaylistInfo> = coroutineScope {
        val f = async { favorites() }; val c = async { created() }; val k = async { collected() }
        val own = listOfNotNull(f.await()) + c.await(); val ids = own.map { it.id.substringAfter(':') }.toSet()
        (own + k.await().filter { it.optInt("sourceType") != 6 }.mapNotNull { playlist(it) }.filter { it.id.substringAfter(':') !in ids }).distinctBy { it.id }
    }
    suspend fun ownedPlaylists(): List<PlaylistInfo> = created().filter { it.id != favoritesId }
    suspend fun likedAlbums(): List<AlbumItem> = collected().filter { it.optInt("sourceType") == 6 }.mapNotNull(::album)
    suspend fun likedArtists(): List<ArtistItem> = all("service/collect/7/list", me(need()), "artistList", 1, 1000).mapNotNull(::artist)
    suspend fun likedIds(): Set<String> = favorites()?.let { f -> playlistSongs(f.id).map { it.id }.toSet() } ?: emptySet()

    suspend fun edit(pid: String, songId: String, add: Boolean) {
        need()
        call("/api/service/playlist/music" + if (add) "" else "/delete", method = "POST", signed = true,
            body = JSONObject().put("playListId", pid.substringAfter(':').toLong()).put("musicIdList", JSONArray(listOf(songId.toLong()))))
    }
    suspend fun setLiked(songId: String, liked: Boolean) =
        edit(favoritesId ?: favorites()?.id ?: throw ApiException("没找到波点「我喜欢」歌单"), songId, liked)
    suspend fun createPlaylist(name: String): String {
        need()
        val i = call("/api/service/playlist", body = JSONObject().put("name", name.trim()).put("private", false), method = "POST", signed = true).obj("data")?.str("id")
        return "5:" + (id(i) ?: throw ApiException("波点歌单没建成"))
    }
    suspend fun deletePlaylist(pid: String) {
        need(); call("/api/service/playlist", body = JSONObject().put("playlistIds", JSONArray(listOf(pid.substringAfter(':').toLong()))), method = "DELETE", signed = true)
    }
    suspend fun setArtistFollowed(artistId: String, follow: Boolean) {
        val s = need()
        call("/api/service/collect", method = "POST", signed = true, body = JSONObject().put("source", 7).put("sourceId", JSONArray(listOf(artistId.toLong())))
            .put("op", if (follow) 1 else 2).put("uid", s.uid.toLong()).put("token", s.token))
    }

    /** 云端最近播放：接口不给时间，按原顺序每首错开一秒（同 iOS）。 */
    suspend fun recentSongs(limit: Int): List<Pair<Long, Song>> {
        need(); val now = System.currentTimeMillis()
        return data("playlist/history/page", listOf("sourceType" to "1", "pn" to "1", "rn" to "200"), signed = true).arr("list").mapObjects(::song)
            .take(limit).mapIndexed { i, s -> now - i * 1000L to s }
    }

    // ---------------- 播放 / 歌词 / 评论 ----------------

    suspend fun streamUrl(song: Song, q: Quality): StreamInfo {
        val base = listOf("musicId" to song.id); val free = "freeSign" to song.mediaMid.orEmpty().take(4096)
        when (call("/api/play/music/v2/checkRight", base + free, signed = true).obj("data")?.optInt("status", 7) ?: 7) {
            3 -> throw ApiException("波点账号只能试听这首")
            7 -> if (isLoggedIn) throw ApiException("波点音乐没有这首歌的播放权限") else throw NeedLoginException("波点音乐")
        }
        val (fmt, br) = when (q) { Quality.STANDARD, Quality.HIGHER -> "mp3" to "128kmp3"; Quality.EXHIGH -> "mp3" to "320kmp3"; else -> "flac" to "2000kflac" }
        val d = call("/api/play/music/v2/audioUrl", listOf("devId" to device) + base + listOf("format" to fmt, "br" to br, free), signed = true).obj("data") ?: JSONObject()
        val url = d.str("audioHttpsUrl") ?: d.str("audioUrl") ?: throw ApiException("波点音乐没给播放地址")
        val got = d.str("format").orEmpty().lowercase()
        if (!url.startsWith("http") || got !in PLAIN) throw ApiException("波点给的不是普通音频（$got）")
        // 服务端会悄悄降档，按实际给的报
        return StreamInfo(url, if (got == "flac") "lossless" else if (d.optInt("bitrate") >= 320) "exhigh" else "standard", false)
    }

    suspend fun lyrics(songId: String): List<LyricLine> {
        val q = "type=lyric&req=2&lrcx=1&rid=$songId&songname=&artist=&corp=kuwo&fromchannel=bodian"
        val c = call("/mobi.s", listOf("f" to "bodian", "q" to Base64.getEncoder().encodeToString(q.toByteArray())), anonymous = true, origin = LYRIC_ORIGIN).obj("data")?.str("content") ?: return emptyList()
        return parseLyric(String(Base64.getMimeDecoder().decode(c)))
    }

    /** 每页固定 30 条，要用安卓客户端头。 */
    suspend fun comments(songId: String, latest: Boolean, offset: Int): CommentPage {
        val d = data("comments/v3/" + if (latest) "new" else "hot", listOf("moduleType" to "2", "moduleId" to songId, "pn" to "${(offset + 29) / 30 + 1}", "rn" to "30"), plat = "android")
        val items = d.arr("comment_list").mapObjects { o ->
            val u = o.obj("userInfo"); val at = o.str("createTime").orEmpty()
            val f = SimpleDateFormat(if (at.length > 10) "yyyy-MM-dd HH:mm:ss" else "yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
            o.str("id")?.let { Comment(it, o.str("nickname") ?: u?.str("nickname").orEmpty(), cover(o.str("headImg") ?: u?.str("headImg")), o.str("content").orEmpty(),
                o.optInt("likeCount"), runCatching { f.parse(at)?.time }.getOrNull() ?: 0) }
        }
        return CommentPage(items, d.optInt("comment_total", items.size), d.optBoolean("more"))
    }

    // ---------------- 字段转换 ----------------

    /** 单级 *.kuwo.cn 有 https 证书，更深的域名没有，保持原样。 */
    private fun cover(u: String?): String? = u?.let { if (Regex("""^http://[\w-]+\.kuwo\.cn/.*""").matches(it)) "https://" + it.removePrefix("http://") else it }
    private fun artists(o: JSONObject): List<Artist> = o.arr("artists").mapObjects { a -> a.str("name")?.let { Artist(id(a.str("id")).orEmpty(), it) } }
        .ifEmpty { listOfNotNull(o.str("artist")?.let { Artist(id(o.str("artistId")).orEmpty(), it) }) }

    /** freeSign（官方限免标记）放在 mediaMid 里，取流时原样带回去。 */
    private fun song(o: JSONObject): Song? {
        val i = id(o.str("id")) ?: return null
        return Song(Platform.BODIAN, i, o.str("songName") ?: o.str("name").orEmpty(), artists(o), o.str("album").orEmpty(), id(o.str("albumId")), cover(o.str("albumPic")),
            o.optLong("duration").coerceAtLeast(0) * 1000, vip = (o.obj("payInfo")?.optInt("paytype") ?: 0) > 0, mediaMid = o.str("freeSign") ?: o.str("fsig"))
    }
    private fun playlist(o: JSONObject, source: String? = null): PlaylistInfo? = id(o.str("id"))?.let {
        PlaylistInfo(Platform.BODIAN, "${source ?: o.str("sourceType") ?: "4"}:$it", o.str("name").orEmpty(), cover(o.str("pic")), if (o.has("musicCount")) o.optInt("musicCount") else o.optInt("musicCnt"))
    }
    private fun album(o: JSONObject): AlbumItem? = (id(o.str("albumId")) ?: id(o.str("id")))?.let {
        AlbumItem(Platform.BODIAN, it, o.str("name").orEmpty(), artists(o).joinToString(" / ") { a -> a.name }, cover(o.str("pic")), o.optInt("musicCount"))
    }
    private fun artist(o: JSONObject): ArtistItem? = (id(o.str("artistId")) ?: id(o.str("id")))?.let { ArtistItem(Platform.BODIAN, it, o.str("name").orEmpty(), cover(o.str("pic"))) }
}
