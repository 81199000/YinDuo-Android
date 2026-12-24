package me.rrmm.yinduo.kugou

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.data.MusicRepository.AlbumItem
import me.rrmm.yinduo.data.MusicRepository.ArtistItem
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
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 酷狗音乐（照 iOS KugouMusicAPI 移植；协议来源 Beans-Music、MakcRe/KuGouMusicApi，均见 iOS ThirdPartyNotices）。
 * 只用官方给的普通音频：取流只走带账号的官方接口，没权限就报错，由上层自动换源；mflac / mgg / kgm 一律不收。
 * 登录凭证只存本机，不打日志。
 */
class KugouApi(private val store: KeyValueStore) {
    /** 两套客户端身份：扫码登录拿到的 token 属于概念版，账号读写和取流要用它；公开目录用标准版。 */
    private enum class App(val id: String, val ver: String, val salt: String) {
        CONCEPT("3116", "11440", "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"), STANDARD("1005", "20489", "OIlwieks28dk2k092lksi2UIkp")
    }

    companion object {
        private const val GATEWAY = "https://gateway.kugou.com"
        private const val LOGIN = "https://login-user.kugou.com"
        private const val WEB_SALT = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
        private const val UA = "Android15-1070-11440-46-0-DiscoveryDRADProtocol-wifi"
        private const val BROWSER = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
        private const val RSA = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDECi0Np2UR87scwrvTr72L6oO01rBbbBPriSDFPxr3Z5syug0O24QyQO8bg27+0+4kBzTBTBOZ/WWU0WryL1JSXRTXLgFVxtzIY41Pe7lPOgsfTCn5kZcvKhYKJesKnnJDNr5/abvTGf+rHG3YRwsCHcQ08/q6ifSioBszvb3QiwIDAQAB"
        private const val SESSION = "kugou.session.v1"
        private const val DEVICE = "kugou.device.v1"
        private val PLAIN = setOf("mp3", "flac", "aac", "m4a", "ogg")
        private val LIKED = setOf("我喜欢", "我的喜欢", "我喜欢的音乐", "喜欢的音乐")

        fun md5(t: String): String = MessageDigest.getInstance("MD5").digest(t.toByteArray()).hex()
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        fun sign(params: Map<String, String>, body: String, salt: String) = md5(salt + params.toSortedMap().entries.joinToString("") { "${it.key}=${it.value}" } + body + salt)
        fun mid(guid: String) = md5(guid).take(15).toLong(16).toString()

        /** 各接口时长有的给秒、有的给毫秒。 */
        fun durationMs(v: Double): Long = if (v > 10_000) v.toLong() else (v * 1000).toLong()

        private fun clean(t: String?) = t.orEmpty().replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace(Regex("\\s+"), " ").trim()
        private fun pic(u: String?, size: Int = 400): String? = u?.replace("{size}", "$size")?.let { if (it.startsWith("//")) "https:$it" else if (it.startsWith("http://")) "https://" + it.drop(7) else it }
        private fun JSONObject.first(vararg k: String): String? = k.firstNotNullOfOrNull { str(it)?.takeIf { v -> v != "0" } }
        private fun names(t: String) = t.split('、', '/', '&').map { clean(it) }.filter { it.isNotEmpty() }

        /**
         * 六种列表的字段各不相同，这里统一成一首歌。id = 标准音质的文件 hash；
         * mediaMid = `mixsongid|320 hash|无损 hash|Hi-Res hash|audio_id`，取流 / 歌词 / 收藏 / 评论要用。
         */
        fun song(o: JSONObject): Song? {
            val b = o.obj("base") ?: o; val au = o.obj("audio_info"); val al = o.obj("album_info") ?: o.obj("albuminfo"); val tp = o.obj("trans_param")
            val hash = (au?.first("hash_128", "hash") ?: o.first("FileHash", "hash", "Hash", "128hash") ?: return null).lowercase()
            val people = (o.arr("singerinfo") ?: o.arr("authors")).mapObjects { a ->
                clean(a.first("name", "author_name", "singername")).takeIf { it.isNotEmpty() }?.let { Artist(a.first("id", "author_id", "singerid").orEmpty(), it) } }
            var artist = clean(o.first("SingerName", "singername", "author_name") ?: b.first("author_name"))
            var title = clean(o.first("SongName", "OriSongName", "songname", "song_name", "audio_name") ?: b.first("audio_name"))
            // 歌单里的 name / filename 是「歌手 - 歌名」
            val file = clean(o.first("filename", "FileName", "name")).replace(Regex("\\.(mp3|flac|m4a|aac|ogg|wav)$"), "")
            if (title.isEmpty()) title = file.substringAfter(" - ", file)
            if (artist.isEmpty() && people.isEmpty()) artist = file.substringBefore(" - ", "")
            if (title.isEmpty()) return null
            val mix = o.first("MixSongID", "mixsongid", "album_audio_id") ?: b.first("album_audio_id") ?: ""
            val hq = au?.first("hash_320") ?: o.first("HQFileHash", "320hash", "hash_320"); val sq = au?.first("hash_flac") ?: o.first("SQFileHash", "sqhash", "hash_flac")
            val hr = au?.first("hash_high") ?: o.first("ResFileHash", "hrhash", "hash_high") ?: o.obj("Res")?.first("FileHash")
            val dur = au?.first("duration_128", "duration") ?: o.first("Duration", "duration", "timelen", "time_length", "timelength")
            return Song(Platform.KUGOU, hash, title, if (people.isNotEmpty()) people else names(artist).map { Artist("", it) },
                clean(o.first("AlbumName", "album_name") ?: al?.first("album_name", "name")), o.first("AlbumID", "album_id") ?: b.first("album_id"),
                pic(o.first("Image", "cover", "sizable_cover", "album_sizable_cover") ?: al?.first("sizable_cover", "cover") ?: tp?.first("union_cover")),
                durationMs(dur?.toDoubleOrNull() ?: 0.0), vip = listOf("PayType", "pay_type").any { o.optInt(it) > 0 } || (o.obj("deprecated")?.optInt("pay_type") ?: 0) > 0,
                mediaMid = listOf(mix, hq.orEmpty(), sq.orEmpty(), hr.orEmpty(), (o.first("Audioid", "audio_id") ?: b.first("audio_id")).orEmpty()).joinToString("|").lowercase(), maxTier = if (hr != null) 3 else if (sq != null) 2 else if (hq != null) 1 else 0)
        }
        private fun mixOf(s: Song) = s.mediaMid.orEmpty().substringBefore('|').ifEmpty { "0" }
        private fun hashOf(s: Song, i: Int) = s.mediaMid.orEmpty().split('|').getOrNull(i)?.takeIf { it.isNotEmpty() }
    }

    class AuthExpired : Exception("酷狗登录已失效，请重新扫码")
    private data class Session(val uid: String, val token: String, val nickname: String, val avatar: String?)
    private data class Device(val guid: String, val mid: String, val dfid: String)

    private val client = Http.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
    @Volatile private var session: Session? = store.get(SESSION)?.let { t -> runCatching { JSONObject(t).let { Session(it.str("uid")!!, it.str("token")!!, it.str("nickname").orEmpty(), it.str("avatar")) } }.getOrNull() }
    @Volatile private var device: Device = store.get(DEVICE)?.let { t -> runCatching { JSONObject(t).let { Device(it.str("guid")!!, it.str("mid")!!, it.str("dfid") ?: "-") } }.getOrNull() }
        ?: UUID.randomUUID().toString().uppercase().let { Device(it, mid(it), "-") }.also(::saveDevice)
    private fun saveDevice(d: Device) = store.put(DEVICE, JSONObject().put("guid", d.guid).put("mid", d.mid).put("dfid", d.dfid).toString())

    val isLoggedIn get() = session != null
    fun account(): Account? = session?.let { Account(Platform.KUGOU, it.uid, it.nickname.ifEmpty { "酷狗用户" }, it.avatar) }
    fun logout() { session = null; store.put(SESSION, null) }
    private fun need() = session ?: throw NeedLoginException("酷狗音乐")
    private fun now() = (System.currentTimeMillis() / 1000).toString()

    // ---------------- 请求 ----------------

    private suspend fun send(url: String, params: Map<String, String> = emptyMap(), body: String? = null, headers: Map<String, String> = emptyMap(), post: Boolean = body != null): ByteArray = withContext(Dispatchers.IO) {
        val u = url.toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val r = Request.Builder().url(u).apply { headers.forEach { (k, v) -> header(k, v) } }
        if (post) r.post(body.orEmpty().toByteArray().toRequestBody(null))
        client.newCall(r.build()).execute().use { if (!it.isSuccessful) throw ApiException("酷狗返回 ${it.code}", it.code); it.body?.bytes() ?: ByteArray(0) }
    }
    private fun json(b: ByteArray) = runCatching { JSONObject(String(b)) }.getOrElse { throw ApiException("酷狗返回的数据看不懂") }

    private suspend fun raw(path: String, app: App, params: Map<String, String> = emptyMap(), body: String? = null, router: String? = null, base: String = GATEWAY,
                            headers: Map<String, String> = emptyMap(), anonymous: Boolean = false, post: Boolean = body != null, web: Boolean = false): ByteArray {
        val s = if (anonymous) null else session; val d = device
        val p = linkedMapOf("dfid" to d.dfid, "mid" to d.mid, "uuid" to "-", "appid" to app.id, "clientver" to app.ver, "clienttime" to now())
        if (s != null) { p["token"] = s.token; p["userid"] = s.uid }
        p.putAll(params)
        p["signature"] = sign(p, if (web) "" else body.orEmpty(), if (web) WEB_SALT else app.salt)
        val h = linkedMapOf("User-Agent" to if (web) BROWSER else UA, "kg-rc" to "1", "kg-thash" to "5d816a0", "kg-rec" to "1", "kg-rf" to "B9EDA08A64250DEFFBCADDEE00F8F25F",
            "dfid" to d.dfid, "mid" to d.mid, "clienttime" to p.getValue("clienttime"))
        if (router != null) h["x-router"] = router
        if (body != null) h["Content-Type"] = "application/json"
        h.putAll(headers)
        return send(base + path, p, body, h, post)
    }

    /** status 不是 1 就算失败，带上酷狗给的原因。 */
    private fun check(o: JSONObject, what: String): JSONObject {
        val code = o.optInt("error_code", o.optInt("errcode"))
        if (o.optInt("status") == 1 && (code == 0 || code == 200)) return o
        // 同 iOS KugouPlaybackError：20028 是酷狗的安全验证，只如实提示，不绕过
        if (code == 20028) throw ApiException("账号触发了酷狗安全验证，请稍后再试", code)
        throw ApiException(o.str("error_msg") ?: o.str("err_msg") ?: "酷狗${what}失败（$code）", code)
    }
    private suspend fun open(what: String, path: String, params: Map<String, String> = emptyMap(), body: JSONObject? = null, router: String? = null, base: String = GATEWAY,
                             headers: Map<String, String> = emptyMap(), anonymous: Boolean = false) =
        check(json(raw(path, App.STANDARD, params, body?.toString(), router, base, headers, anonymous)), what)
    private suspend fun mine(what: String, path: String, params: Map<String, String> = emptyMap(), body: JSONObject, router: String? = "cloudlist.service.kugou.com"): JSONObject {
        need(); return check(json(raw(path, App.CONCEPT, params, body.toString(), router)), what)
    }

    // ---------------- 扫码登录 ----------------

    class Qr(val key: String, val url: String, val expiresAt: Long)
    sealed interface QrState { data object Waiting : QrState; data object Scanned : QrState; data object Expired : QrState; data class LoggedIn(val name: String) : QrState }

    suspend fun qrCode(): Qr {
        val o = json(raw("/v2/qrcode", App.CONCEPT, mapOf("appid" to "1001", "type" to "1", "plat" to "4", "srcappid" to "2919",
            "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=${App.CONCEPT.id}&"), router = "login-user.kugou.com", base = LOGIN, anonymous = true, web = true))
        val key = o.obj("data")?.str("qrcode") ?: throw ApiException("酷狗二维码生成失败")
        return Qr(key, "https://h5.kugou.com/apps/loginQRCode/html/index.html?qrcode=$key", System.currentTimeMillis() + 300_000)
    }

    /** data.status：0 过期、1 等待、2 / 3 已扫码等确认、4 已确认。确认后凭证直接存本机。 */
    suspend fun poll(qr: Qr): QrState {
        if (System.currentTimeMillis() > qr.expiresAt) return QrState.Expired
        val d = json(raw("/v2/get_userinfo_qrcode", App.CONCEPT, mapOf("plat" to "4", "srcappid" to "2919", "qrcode" to qr.key),
            router = "login-user.kugou.com", base = LOGIN, anonymous = true, web = true)).obj("data") ?: return QrState.Waiting
        val token = d.str("token"); val uid = d.first("userid", "user_id")?.filter { it.isDigit() }
        if (token.isNullOrEmpty() || uid.isNullOrEmpty()) return when (d.optInt("status", 1)) { 0 -> QrState.Expired; 2, 3, 4 -> QrState.Scanned; else -> QrState.Waiting }
        val s = Session(uid, token, clean(d.first("nickname", "username")), pic(d.first("pic", "avatar")))
        store.put(SESSION, JSONObject().put("uid", s.uid).put("token", s.token).put("nickname", s.nickname).put("avatar", s.avatar).toString())
        session = s
        return QrState.LoggedIn(s.nickname.ifEmpty { "酷狗用户" })
    }

    /** true 有效 / false 已失效 / null 没问出来（网络问题不算失效）。 */
    suspend fun validity(): Boolean? = if (!isLoggedIn) false else try {
        val o = json(raw("/v1/user_verify", App.CONCEPT, mapOf("module_id" to "51"), router = "trackercdngz.kugou.com"))
        when (o.takeIf { it.optInt("status") == 1 }?.obj("data")?.str("valid")) { "1" -> true; "0" -> false; else -> null }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    // ---------------- 搜索 / 榜单 / 歌手 / 专辑 ----------------

    private fun find(kw: String, page: Int, size: Int) = mapOf("iscorrection" to "1", "keyword" to kw, "nocollect" to "0", "page" to "$page", "pagesize" to "$size", "platform" to "AndroidFilter")

    suspend fun search(kw: String, limit: Int = 30, offset: Int = 0): List<Song> =
        open("搜索", "/v2/search/song", find(kw, offset / limit + 1, limit) + mapOf("privilegefilter" to "0", "area_code" to "1", "dopicfull" to "1"), router = "complexsearch.kugou.com")
            .obj("data")?.arr("lists").mapObjects(::song).distinctBy { it.id }
    suspend fun searchArtists(kw: String): List<ArtistItem> =
        open("搜歌手", "/v1/search/author", find(kw, 1, 30) + ("albumhide" to "0"), router = "complexsearch.kugou.com").obj("data")?.arr("lists")
            .mapObjects { artist(it, "AuthorId", "AuthorName", "Avatar") }
    suspend fun suggest(kw: String): List<String> = open("联想", "/v2/getSearchTip", mapOf("keyword" to kw, "AlbumTipCount" to "0", "CorrectTipCount" to "10", "MVTipCount" to "0",
        "MusicTipCount" to "10", "radiotip" to "1"), router = "searchtip.kugou.com", anonymous = true).arr("data").mapObjects { it }
        .flatMap { it.arr("RecordDatas").mapObjects { r -> clean(r.str("HintInfo")).ifEmpty { null } } }.distinct()
    suspend fun hotWords(): List<String> = open("热搜", "/api/v3/search/hot_tab", mapOf("navid" to "1", "plat" to "2"), base = "https://msearch.kugou.com", anonymous = true)
        .obj("data")?.arr("list").mapObjects { it }.firstOrNull()?.arr("keywords").mapObjects { clean(it.str("keyword")).ifEmpty { null } }.distinct()

    class Chart(val id: String, val name: String, val cover: String?)
    suspend fun charts(): List<Chart> = open("榜单", "/ocean/v6/rank/list", mapOf("plat" to "2", "withsong" to "1", "parentid" to "0")).obj("data")?.arr("info")
        .mapObjects { o -> o.first("rankid")?.let { Chart(it, clean(o.str("rankname")), pic(o.first("imgurl", "img_9"))) } }.distinctBy { it.id }
    /** 服务端每页最多给三十来首，凑够为止。 */
    suspend fun chartSongs(id: String, limit: Int): List<Song> {
        val out = LinkedHashMap<String, Song>()
        for (page in 1..(limit / 20 + 2)) {
            val before = out.size
            open("榜单歌曲", "/openapi/kmr/v2/rank/audio", body = JSONObject().put("show_portrait_mv", 1).put("show_type_total", 1).put("filter_original_remarks", 1).put("area_code", 1)
                .put("pagesize", limit.coerceIn(1, 100)).put("rank_cid", 0).put("type", 1).put("page", page).put("rank_id", id.toLong()), headers = mapOf("kg-tid" to "369"))
                .obj("data")?.arr("songlist").mapObjects(::song).forEach { out.putIfAbsent(it.id, it) }
            if (out.size >= limit || out.size == before) break
        }
        return out.values.take(limit)
    }

    /** 热门歌手：type 地区、sex 性别（同 iOS 筛选）。最多 100 位，一次拿完。 */
    suspend fun singers(area: Int = 0, sex: Int = 0, limit: Int = 100): List<ArtistItem> = open("歌手列表", "/ocean/v6/singer/list", mapOf("musician" to "0", "sextype" to "$sex", "showtype" to "2",
        "type" to "$area", "hotsize" to "$limit", "sort" to "1", "filtrate" to "0", "pagesize" to "30", "page" to "1"), anonymous = true)
        .obj("data")?.arr("info").mapObjects { it }.firstOrNull()?.arr("singer").mapObjects { artist(it, "singerid", "singername", "imgurl") }.distinctBy { it.id }
    suspend fun artistSongs(id: String): List<Song> = open("歌手歌曲", "/openapi/kmr/v2/audio_group/author", mapOf("author_id" to id, "area_code" to "all", "sort" to "1", "page" to "1", "pagesize" to "100",
        "replace_api_version" to "1", "mvdata_need" to "1", "show_audio_honor" to "1", "show_audio_tag" to "1", "replace_need" to "1"), headers = mapOf("kg-tid" to "36"))
        .let { it.arr("data") ?: it.obj("data")?.arr("songs") }.mapObjects(::song).distinctBy { it.id }
    /** 酷狗没有歌手专辑接口，同 iOS：搜歌手名，按专辑归拢。不是完整唱片目录。 */
    suspend fun artistAlbums(name: String): List<AlbumItem> = (0..2).flatMap { search(name, 30, it * 30) }
        .filter { s -> !s.albumId.isNullOrEmpty() && s.album.isNotEmpty() && s.artistText.contains(name, true) }.distinctBy { it.albumId }
        .map { AlbumItem(Platform.KUGOU, it.albumId!!, it.album, it.artistText, it.cover, 0) }
    suspend fun albumSongs(id: String): List<Song> {
        val out = LinkedHashMap<String, Song>()
        for (page in 1..100) {
            val rows = open("专辑", "/v1/album_audio/lite", body = JSONObject().put("album_id", id.toLong()).put("is_buy", "").put("page", page).put("pagesize", 30),
                router = "openapi.kugou.com", headers = mapOf("kg-tid" to "255")).obj("data")?.arr("songs").mapObjects { it }
            rows.mapNotNull(::song).forEach { out.putIfAbsent(it.id, it) }
            if (rows.size < 30) break
        }
        return out.values.toList()
    }

    // ---------------- 推荐 / 歌单 ----------------

    suspend fun dailySongs(): List<Song> {
        need()
        val o = check(json(raw("/everyday_song_recommend", App.STANDARD, mapOf("platform" to "ios"), "", "everydayrec.service.kugou.com")), "日推")
        val d = o.obj("data") ?: return emptyList()
        return (d.arr("song_list") ?: d.arr("songs") ?: d.arr("list")).mapObjects(::song)
    }

    /** 首页歌曲卡片：1 专属好歌、3 热门好歌（近期热播）、4 小众宝藏。 */
    suspend fun cardSongs(card: Int): List<Song> {
        val t = System.currentTimeMillis(); val a = App.STANDARD; val f = "60f7ebf1f812edbac3c63a7310001701760f"
        return open("推荐卡片", "/singlecardrec.service/v1/single_card_recommend", mapOf("card_id" to "$card", "fakem" to f, "area_code" to "1", "platform" to "ios"),
            JSONObject().put("appid", a.id.toInt()).put("clientver", a.ver.toInt()).put("platform", "android").put("clienttime", t).put("userid", session?.uid?.toLong() ?: 0).put("key", md5(a.id + a.salt + a.ver + t))
                .put("fakem", f).put("area_code", 1).put("mid", device.mid).put("uuid", "-").put("client_playlist", JSONArray()).put("u_info", "a0c35cd40af564444b5584c2754dedec"))
            .obj("data")?.arr("song_list").mapObjects(::song).distinctBy { it.id }.take(30)
    }
    suspend fun newSongs(): List<Song> = open("新歌速递", "/musicadservice/container/v1/newsong_publish", body = JSONObject().put("rank_id", 21608).put("userid", session?.uid?.toLong() ?: 0)
        .put("page", 1).put("pagesize", 30).put("tags", JSONArray())).arr("data").mapObjects(::song).distinctBy { it.id }

    suspend fun recommendPlaylists(): List<PlaylistInfo> {
        val t = now(); val a = App.STANDARD
        return open("推荐歌单", "/v2/special_recommend", router = "specialrec.service.kugou.com", body = JSONObject().put("appid", a.id).put("mid", device.mid).put("clientver", a.ver).put("platform", "android")
            .put("clienttime", t.toLong()).put("userid", session?.uid?.toLong() ?: 0).put("module_id", 1).put("page", 1).put("pagesize", 30).put("key", md5(a.id + a.salt + a.ver + t))
            .put("special_recommend", JSONObject().put("withtag", 1).put("withsong", 1).put("sort", 1).put("ugc", 1).put("is_selected", 0).put("withrecommend", 1).put("area_code", 1).put("categoryid", 0))
            .put("req_multi", 1).put("retrun_min", 5).put("return_special_falg", 1)).obj("data")?.arr("special_list").mapObjects { o ->
                o.str("global_collection_id")?.let { PlaylistInfo(Platform.KUGOU, "gid:$it", clean(o.str("specialname")), pic(o.first("flexible_cover", "imgurl", "pic")), 0, o.str("nickname"), o.optLong("play_count")) } }
    }

    /** 网页版按排序列出的歌单，固定 40 个：5 推荐、6 最热、7 最新、3 热藏、8 飙升。 */
    suspend fun sortedPlaylists(sort: Int): List<PlaylistInfo> {
        val h = String(send("https://www.kugou.com/yy/special/index/1-$sort-0.html", headers = mapOf("User-Agent" to BROWSER, "Referer" to "https://www.kugou.com/")))
        return Regex("""<li class="s_(\d+)"[\s\S]*?<a[^>]+title="([^"]+)" href="https://www\.kugou\.com/songlist/gcid_[^/]+/"[\s\S]*?_src="([^"]+)"""").findAll(h)
            .map { PlaylistInfo(Platform.KUGOU, "sp:${it.groupValues[1]}", clean(it.groupValues[2]), pic(it.groupValues[3]), 0) }.distinctBy { it.id }.toList()
    }

    /** 歌单 id 前缀：my = 自己的列表、gid = 公开歌单、sp = 网页歌单（先换成公开编号）。 */
    suspend fun playlistSongs(pid: String): List<Song> {
        val v = pid.substringAfter(':')
        return when (pid.substringBefore(':')) {
            "my" -> cloudRows(v).mapNotNull(::song)
            "sp" -> {
                val h = String(send("https://www.kugou.com/yy/special/single/$v.html", headers = mapOf("User-Agent" to BROWSER, "Referer" to "https://www.kugou.com/")))
                publicSongs(Regex(""""global_collection_id"\s*:\s*"(collection_[^"]+)"""").find(h)?.groupValues?.get(1) ?: throw ApiException("酷狗没给这张歌单的编号"))
            }
            else -> publicSongs(v)
        }
    }
    private suspend fun publicSongs(gid: String): List<Song> {
        val rows = ArrayList<JSONObject>()
        while (rows.size < 10_000) {
            val d = open("歌单", "/pubsongs/v2/get_other_list_file_nofilt", mapOf("global_collection_id" to gid, "begin_idx" to "${rows.size}", "pagesize" to "200", "area_code" to "1", "plat" to "1",
                "type" to "1", "mode" to "1", "personal_switch" to "1", "extend_fields" to "abtags,hot_cmt,popularization")).obj("data") ?: break
            val page = d.arr("songs").mapObjects { it }; rows += page
            val total = d.optInt("count")
            if (page.isEmpty() || (if (total > 0) rows.size >= total else page.size < 200)) break
        }
        return rows.mapNotNull(::song)
    }
    private suspend fun cloudRows(listId: String): List<JSONObject> {
        val s = need(); val rows = ArrayList<JSONObject>()
        for (page in 1..50) {
            val d = mine("歌单", "/v4/get_list_all_file", mapOf("listid" to listId, "page" to "$page", "pagesize" to "200"), JSONObject().put("listid", listId).put("page", page).put("pagesize", 200)
                .put("area_code", 1).put("show_relate_goods", 0).put("allplatform", 1).put("show_cover", 1).put("type", 0).put("userid", s.uid.toLong()).put("token", s.token)).obj("data")
            val r = (d?.arr("info") ?: d?.arr("songs") ?: d?.arr("list")).mapObjects { it }; rows += r
            if (r.size < 200) break
        }
        return rows.sortedBy { it.optInt("fsort", it.optInt("sort")) }
    }

    private class Listed(val info: PlaylistInfo, val own: Boolean)
    private suspend fun lists(): List<Listed> {
        val s = need()
        val o = mine("歌单列表", "/v7/get_all_list", mapOf("total_ver" to "979", "type" to "2", "page" to "1", "pagesize" to "200"),
            JSONObject().put("total_ver", 979).put("type", 2).put("page", 1).put("pagesize", 200).put("userid", s.uid.toLong()).put("token", s.token))
        return o.obj("data")?.arr("info").mapObjects { r ->
            val own = r.optInt("type") != 1; val gid = r.str("list_create_gid")?.takeIf { it.startsWith("collection_") }
            val id = if (own) r.first("listid")?.let { "my:$it" } else gid?.let { "gid:$it" }
            id?.let { Listed(PlaylistInfo(Platform.KUGOU, it, clean(r.str("name")), pic(r.first("pic", "img")), r.optInt("count"), r.str("list_create_username")), own) }
        }.distinctBy { it.info.id }
    }
    /** 「我喜欢」在最前，然后自建、收藏。 */
    suspend fun userPlaylists(): List<PlaylistInfo> = lists().sortedBy { if (it.own && it.info.name in LIKED) 0 else if (it.own) 1 else 2 }.map { it.info }
    suspend fun ownedPlaylists(): List<PlaylistInfo> = lists().filter { it.own && it.info.name !in LIKED }.map { it.info }
    private suspend fun liked() = lists().firstOrNull { it.own && it.info.name in LIKED }?.info ?: throw ApiException("没找到酷狗「我喜欢」歌单")
    suspend fun likedIds(): Set<String> = playlistSongs(liked().id).map { it.id }.toSet()

    private fun stamp() = mapOf("last_time" to now(), "last_area" to "gztx")
    suspend fun addSong(pid: String, song: Song) {
        register(); val s = need()
        mine("加歌", "/v6/add_song", stamp(), JSONObject().put("userid", s.uid.toLong()).put("token", s.token).put("listid", pid.substringAfter(':').toLong()).put("list_ver", 0).put("type", 0)
            .put("slow_upload", 1).put("scene", "false;null").put("data", JSONArray(listOf(JSONObject().put("number", 1).put("name", "${song.artists.joinToString("、") { it.name }} - ${song.name}")
                .put("hash", song.id).put("size", 0).put("sort", 0).put("timelen", 0).put("bitrate", 0).put("album_id", song.albumId?.toLongOrNull() ?: 0).put("mixsongid", mixOf(song).toLongOrNull() ?: 0)))))
    }
    private suspend fun removeSong(pid: String, song: Song) {
        register(); val s = need(); val list = pid.substringAfter(':'); val mix = mixOf(song)
        val row = cloudRows(list).firstOrNull { (mix != "0" && it.first("mixsongid", "album_audio_id") == mix) || it.str("hash").equals(song.id, true) }
        val file = row?.optLong("fileid") ?: 0
        if (file <= 0) throw ApiException("没在酷狗歌单里找到这首歌，请刷新后重试")
        mine("删歌", "/v4/delete_songs", body = JSONObject().put("listid", list.toLong()).put("userid", s.uid.toLong()).put("token", s.token).put("type", 0).put("list_ver", 0)
            .put("data", JSONArray(listOf(JSONObject().put("fileid", file)))))
    }
    suspend fun setLiked(song: Song, liked: Boolean) = liked().id.let { if (liked) addSong(it, song) else removeSong(it, song) }
    suspend fun createPlaylist(name: String): String {
        register(); val s = need()
        val d = mine("建歌单", "/v5/add_list", stamp(), JSONObject().put("userid", s.uid.toLong()).put("token", s.token).put("total_ver", 0).put("name", name.trim()).put("type", 0).put("source", 1).put("is_pri", 0)
            .put("from_shupinmv", 0).put("list_create_userid", s.uid).put("list_create_listid", "0").put("list_create_gid", "")).obj("data")
        return "my:" + ((d?.obj("info") ?: d)?.first("listid", "id") ?: throw ApiException("酷狗没返回新歌单编号，请刷新歌单列表"))
    }

    suspend fun deletePlaylist(pid: String) {
        register(); val s = need(); val t = now(); val pw = random(6); val k = md5(pw); val a = App.CONCEPT
        val body = Base64.getEncoder().encodeToString(aes(JSONObject().put("listid", pid.substringAfter(':').toLong()).put("total_ver", 0).put("type", 1).toString().toByteArray(), k.take(16), k.takeLast(16), Cipher.ENCRYPT_MODE))
        val p = rsa(JSONObject().put("aes", pw).put("uid", s.uid.toLong()).put("token", s.token).toString().toByteArray(), true).hex().uppercase()
        val b = raw("/v2/delete_list", a, mapOf("clienttime" to t, "key" to md5(a.id + a.salt + a.ver + t), "last_area" to "gztx", "last_time" to t, "p" to p), body, "cloudlist.service.kugou.com")
        check(runCatching { JSONObject(String(aes(b, k.take(16), k.takeLast(16), Cipher.DECRYPT_MODE))) }.getOrNull() ?: json(b), "删歌单")
    }

    // ---------------- 关注 / 最近播放 ----------------

    suspend fun followedArtists(): List<ArtistItem> {
        val s = need(); val t = now()
        val p = rsa(JSONObject().put("clienttime", t.toLong()).put("token", s.token).toString().toByteArray(), false).hex().uppercase()
        return mine("关注列表", "/v4/follow_list", mapOf("plat" to "1", "clienttime" to t), JSONObject().put("merge", 2).put("need_iden_type", 1).put("ext_params", "k_pic,jumptype,singerid,score")
            .put("userid", s.uid).put("type", 0).put("id_type", 0).put("p", p), "relationuser.kugou.com").obj("data")?.arr("lists").mapObjects { artist(it, "singerid", "nickname", "k_pic") ?: artist(it, "singerid", "nickname", "pic") }
    }
    suspend fun setArtistFollowed(id: String, follow: Boolean) {
        val s = need(); val t = now(); val temp = random(16); val key = md5(temp)
        val inner = aes(JSONObject().put("singerid", id.toLong()).put("token", s.token).toString().toByteArray(), key, key.takeLast(16), Cipher.ENCRYPT_MODE).hex()
        val p = rsa(JSONObject().put("clienttime", t.toLong()).put("key", temp).toString().toByteArray(), true).hex()
        mine(if (follow) "关注" else "取消关注", "/followservice/v3/" + (if (follow) "follow_singer" else "unfollow_singer"), mapOf("clienttime" to t),
            JSONObject().put("plat", 0).put("userid", s.uid.toLong()).put("singerid", id.toLong()).put("source", 7).put("p", p).put("params", inner), null)
    }
    suspend fun recentSongs(limit: Int): List<Pair<Long, Song>> {
        val s = need()
        return mine("最近播放", "/playhistory/v1/get_songs", body = JSONObject().put("userid", s.uid.toLong()).put("token", s.token).put("source_classify", "app").put("to_subdivide_sr", 1), router = null)
            .obj("data")?.arr("songs").mapObjects { r -> r.obj("info")?.let { i -> if (!i.has("mixsongid")) i.put("mixsongid", r.opt("mxid")); song(i) }?.let { s -> r.optLong("ot").let { t -> if (t > 10_000_000_000L) t else t * 1000 } to s } }.filter { it.first > 0 }.take(limit)
    }

    // ---------------- 播放 / 歌词 / 评论 ----------------

    /** 只问官方取流接口：登录了先用登录那套身份，再用标准版；都不给就报原因。按实际给的文件报音质。 */
    suspend fun streamUrl(song: Song, q: Quality): StreamInfo {
        var s = song
        // 歌单里的歌常常只带标准音质的 hash，要更高音质先搜一次补全（只认同一个 mixsongid）
        if (q >= Quality.EXHIGH && (1..3).all { hashOf(s, it) == null }) {
            val full = try { search("${s.name} ${s.artists.firstOrNull()?.name.orEmpty()}", 10).firstOrNull { mixOf(it) != "0" && mixOf(it) == mixOf(s) } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (full != null) s = s.copy(mediaMid = full.mediaMid)
        }
        val tries = buildList {
            if (q >= Quality.HIRES) hashOf(s, 3)?.let { add("high" to it) }
            if (q >= Quality.LOSSLESS) hashOf(s, 2)?.let { add("flac" to it) }
            if (q >= Quality.EXHIGH) hashOf(s, 1)?.let { add("320" to it) }
            add("128" to song.id)
        }
        var why: Exception? = null
        for ((wire, hash) in tries) for (app in if (isLoggedIn) listOf(App.CONCEPT, App.STANDARD) else listOf(App.STANDARD)) {
            val o = try { tracker(s, hash, wire, app) } catch (e: CancellationException) { throw e } catch (e: Exception) { why = why ?: e; continue }
            val url = (o.arr("url")?.optString(0) ?: o.str("url")).orEmpty()
            if (!url.startsWith("http")) { why = why ?: refusal(o); continue }
            val ext = o.str("extName").orEmpty().lowercase(); val file = url.substringBefore('?').substringAfterLast('.').lowercase()
            if (ext !in PLAIN || file !in PLAIN) { why = why ?: ApiException("酷狗给的不是普通音频（$file）"); continue }
            val got = if (ext == "flac") (if (wire == "high") "hires" else "lossless") else if (o.optInt("bitRate") >= 320_000) "exhigh" else "standard"
            val len = o.optLong("timeLength") * 1000
            return StreamInfo(url, got, trial = len > 0 && s.durationMs > 0 && len < s.durationMs - 10_000)
        }
        throw why ?: ApiException("酷狗没给播放地址")
    }
    private suspend fun tracker(s: Song, hash: String, wire: String, app: App): JSONObject {
        val me = session; val d = device; val t = now(); val concept = app == App.CONCEPT
        val p = linkedMapOf("mid" to d.mid, "dfid" to d.dfid, "uuid" to "-", "clienttime" to t, "appid" to app.id, "album_id" to (s.albumId ?: "0"), "area_code" to "1", "hash" to hash, "ssa_flag" to "is_fromtrack",
            "version" to "11430", "quality" to wire, "IsFreePart" to "0", "behavior" to "play", "pid" to if (concept) "411" else "2", "pidversion" to "3001", "cmd" to "26", "page_id" to if (concept) "967177915" else "151369488",
            "ppage_id" to if (concept) "356753938,823673182,967485191" else "463467626,350369493,788954147", "cdnBackup" to "1", "module" to "", "clientver" to "11430", "album_audio_id" to mixOf(s),
            "key" to md5(hash + (if (concept) "185672dd44712f60bb1736df5a377e82" else "57ae12eb6890223e355ccfcb74edf70d") + app.id + d.mid + (me?.uid ?: "0")))
        if (me != null) { p["userid"] = me.uid; p["token"] = me.token }
        p["signature"] = sign(p, "", app.salt)
        return json(send("$GATEWAY/v5/url", p, headers = mapOf("x-router" to "trackercdn.kugou.com", "User-Agent" to UA, "mid" to d.mid, "dfid" to d.dfid, "clienttime" to t, "kg-rc" to "1", "kg-thash" to "5d816a0")))
    }
    private fun refusal(o: JSONObject): Exception {
        val gates = o.arr("fail_process")?.toString().orEmpty().lowercase(); val code = o.optInt("error_code", o.optInt("errcode"))
        return when {
            code == 20018 -> if (isLoggedIn) AuthExpired() else NeedLoginException("酷狗音乐")
            code == 20028 -> ApiException("酷狗账号触发了安全验证，请稍后再试", code)
            "vip" in gates || "pkg" in gates || o.optInt("status") == 2 -> if (isLoggedIn) ApiException("酷狗账号没有这首的播放权限，需要会员") else NeedLoginException("酷狗音乐")
            "buy" in gates -> ApiException("这首在酷狗要单独购买")
            o.optInt("status") == 3 -> ApiException("酷狗没有这首的版权")
            else -> ApiException("酷狗没给播放地址（$code）", code)
        }
    }

    /** 逐行歌词（LRC）。 */
    suspend fun lyric(s: Song): String {
        val c = json(send("https://lyrics.kugou.com/search", mapOf("ver" to "1", "man" to "no", "client" to "android", "hash" to s.id.uppercase(), "album_audio_id" to mixOf(s), "keyword" to "${s.name} ${s.artistText}",
            "duration" to "${s.durationMs}", "lrctxt" to "1"), headers = mapOf("User-Agent" to UA))).arr("candidates").mapObjects { it }
        for (x in c.take(3)) {
            val t = json(send("https://lyrics.kugou.com/download", mapOf("ver" to "1", "client" to "android", "id" to x.str("id").orEmpty(), "accesskey" to x.str("accesskey").orEmpty(), "fmt" to "lrc", "charset" to "utf8"),
                headers = mapOf("User-Agent" to UA))).str("content")?.let { String(Base64.getMimeDecoder().decode(it)) }
            if (!t.isNullOrBlank()) return t.removePrefix("\uFEFF")
        }
        return ""
    }

    /** 评论挂在 audio_id 上；拿 mixsongid 去问会查不到，或者查到别的歌。没存就搜一次补上（只认同一个 mixsongid）。 */
    private suspend fun audioId(s: Song): String = hashOf(s, 4)
        ?: search("${s.name} ${s.artists.firstOrNull()?.name.orEmpty()}", 10).firstOrNull { mixOf(it) != "0" && mixOf(it) == mixOf(s) }?.let { hashOf(it, 4) }
        ?: throw ApiException("酷狗没给这首歌的评论编号")

    suspend fun comments(s: Song, offset: Int, limit: Int): CommentPage {
        val page = offset / limit + 1
        // 网关上的新接口（/mcomment/v1/cmtlist）实测一直 502，直接用旧接口（iOS 也是退到这个）；公开数据，不带账号
        val o = json(send("http://m.comment.service.kugou.com/index.php", mapOf("r" to "commentsv2/getCommentWithLike", "childrenid" to audioId(s),
            "code" to "fc4be23b4e972707f36b8a828a93ba8a", "extdata" to "0", "p" to "$page", "pagesize" to "$limit"), headers = mapOf("User-Agent" to BROWSER)))
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
        val items = o.arr("list").mapObjects { r ->
            val text = clean(r.str("content")); val at = r.str("addtime").orEmpty()
            if (text.isEmpty()) null else Comment(r.str("id").orEmpty(), clean(r.first("user_name", "nickname")).ifEmpty { "酷狗用户" }, pic(r.first("user_pic", "avatar")), text,
                r.obj("like")?.let { it.optInt("count", it.optInt("likenum")) } ?: 0, at.toLongOrNull()?.times(1000) ?: runCatching { f.parse(at)?.time }.getOrNull() ?: 0)
        }
        val total = o.optInt("count", items.size)
        return CommentPage(items, total, items.isNotEmpty() && page * limit < total)
    }

    // ---------------- 设备注册（写歌单要 dfid） ----------------

    private suspend fun register() {
        val s = need(); if (device.dfid != "-") return
        val pw = random(6); val k = md5(pw); val g = device.guid
        val info = JSONObject().put("availableRamSize", 4983533568L).put("availableRomSize", 48114719).put("availableSDSize", 48114717).put("basebandVer", "").put("batteryLevel", 100).put("batteryStatus", 3)
            .put("brand", "Redmi").put("buildSerial", "unknown").put("device", "marble").put("imei", g).put("imsi", "").put("manufacturer", "Xiaomi").put("uuid", g).put("accelerometer", false).put("gyroscope", false)
        val body = Base64.getEncoder().encodeToString(aes(info.toString().toByteArray(), k.take(16), k.takeLast(16), Cipher.ENCRYPT_MODE))
        val p = rsa(JSONObject().put("aes", pw).put("uid", s.uid.toLong()).put("token", s.token).toString().toByteArray(), true).hex()
        val b = raw("/risk/v2/r_register_dev", App.CONCEPT, mapOf("part" to "1", "platid" to "1", "p" to p), body, "userservice.kugou.com", "https://userservice.kugou.com")
        val o = runCatching { JSONObject(String(b)) }.getOrNull() ?: runCatching { JSONObject(String(aes(b, k.take(16), k.takeLast(16), Cipher.DECRYPT_MODE))) }.getOrNull()
        val id = o?.obj("data")?.str("dfid") ?: throw ApiException("酷狗设备注册失败，请稍后重试")
        device = device.copy(dfid = id).also(::saveDevice)
    }

    private fun random(n: Int) = SecureRandom().let { r -> (1..n).map { "1234567890abcdefghijklmnopqrstuvwxyz"[r.nextInt(36)] }.joinToString("") }
    private fun aes(d: ByteArray, key: String, iv: String, mode: Int): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(mode, SecretKeySpec(key.toByteArray(), "AES"), IvParameterSpec(iv.toByteArray())) }.doFinal(d)
    /** padded = PKCS1；否则尾部补 0 到 128 字节再裸加密。 */
    private fun rsa(d: ByteArray, padded: Boolean): ByteArray {
        val k = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(RSA)))
        return Cipher.getInstance(if (padded) "RSA/ECB/PKCS1Padding" else "RSA/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }.doFinal(if (padded) d else d.copyOf(128))
    }

    private fun artist(o: JSONObject, id: String, name: String, cover: String): ArtistItem? =
        o.first(id)?.let { i -> clean(o.str(name)).takeIf { it.isNotEmpty() }?.let { ArtistItem(Platform.KUGOU, i, it, pic(o.str(cover))) } }
}
