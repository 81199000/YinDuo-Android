package me.rrmm.yinduo.qishui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.lyric.LyricLine
import me.rrmm.yinduo.lyric.LyricParser
import me.rrmm.yinduo.lyric.LyricWord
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
import me.rrmm.yinduo.net.NeedLoginException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 汽水音乐（照 iOS QishuiMusicAPI / QishuiPlayback / YDQishui）。
 * - 数据接口：api.qishui.com（PC 端）/ beta-luna.douyin.com（App 端），手动带 Cookie。
 * - 搜索、播放地址、收藏写入要 x-helios / x-medusa 签名：和 iOS 一样请第三方签名服务代签（SodaM 公开默认服务，失败切备用），
 *   **请求里会带上用户的汽水登录 Cookie**，README「隐私说明」里有写。
 * - 播放：有普通音频直接放；只有带 play_auth / spade_a 的加密音频时，下载后用 [QishuiAudio] 解密成本地 m4a 再放。
 *   下载或解密失败仍由 MusicRepository 自动换源到其他已登录平台。
 */
class QishuiApi(private val store: KeyValueStore) {

    class QishuiException(message: String, val code: Int = -1) : Exception(message)

    enum class Host(val base: String) { APP("https://beta-luna.douyin.com"), PC("https://api.qishui.com") }

    private val noRedirect: OkHttpClient by lazy { Http.client.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    // ---------------- 凭证（iOS qishui.session.v1：sessionid / userid / nickname / avatar / cookie） ----------------

    @Volatile private var credentials: Map<String, String> = load()

    private fun load(): Map<String, String> = runCatching {
        val o = JSONObject(store.get(KEY_SESSION) ?: return emptyMap())
        o.keys().asSequence().associateWith { o.optString(it) }
    }.getOrDefault(emptyMap())

    val userID get() = credentials["userid"].orEmpty()
    val nickname get() = credentials["nickname"]?.takeIf { it.isNotEmpty() } ?: "汽水音乐用户"
    val isLoggedIn get() = userID.isNotEmpty() && validSessionID(credentials["sessionid"].orEmpty())

    fun restore(value: Map<String, String>) {
        if (!validSessionID(value["sessionid"].orEmpty()) || value["userid"].isNullOrEmpty()) throw QishuiException(EXPIRED)
        store.put(KEY_SESSION, JSONObject(value as Map<*, *>).toString())
        credentials = value
    }

    fun logout() { store.put(KEY_SESSION, null); credentials = emptyMap(); trackTypes.clear() }

    private fun isCurrent(account: Map<String, String>) = session(credentials) == session(account)

    // ---------------- 通用请求（iOS send） ----------------

    /** passport 路径交给 [QishuiPassport]（登录流程自己处理），这里只发普通数据请求。 */
    suspend fun send(host: Host, path: String, query: Map<String, String> = emptyMap(), payload: JSONObject? = null,
                     cookie: String? = null, validates: Boolean = true, userAgent: String? = null,
                     protectsAccount: Boolean = false, timeoutMs: Long? = null): Pair<JSONObject, String> = withContext(Dispatchers.IO) {
        val url = buildUrl(host.base + path, query)
        val b = Request.Builder().url(url)
            .header("User-Agent", userAgent ?: if (host == Host.PC) "LunaPC/3.0.0(290101097)" else "Luna/19.1.0 Android")
            .header("Accept", "application/json")
            .header("Cookie", cookie ?: if (isLoggedIn) accountCookie(credentials) else "")
        if (payload != null) {
            val bytes = payload.toString().toByteArray()
            b.post(bytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (protectsAccount) b.header("X-SS-STUB", md5(bytes).uppercase())
        }
        var client = if (protectsAccount) noRedirect else Http.client
        if (timeoutMs != null) client = client.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw QishuiException(EXPIRED, 401)
            if (r.code !in 200..299) throw QishuiException("汽水音乐请求被拒绝（${r.code}），请检查登录状态或稍后重试", r.code)
            val body = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrElse { throw QishuiException(INVALID) }
            if (validates) validate(body)
            val cookies = r.headers("Set-Cookie").mapNotNull { it.substringBefore(';').takeIf { kv -> kv.contains('=') } }.joinToString("; ")
            body to cookies
        }
    }

    private suspend fun request(host: Host = Host.APP, path: String, query: Map<String, String> = emptyMap(),
                                payload: JSONObject? = null, cookie: String? = null) = send(host, path, query, payload, cookie).first

    /**
     * 带签名的 PC 请求（iOS signedPCRequest）：先把 URL / 方法 / 正文 / 请求头交给第三方签名服务
     * SodaM 公开默认签名器（含用户 Cookie），拿回 x-helios / x-medusa / msToken / a_bogus 再发。
     * 2026-11 起 SodaM 默认签名服务迁到 HTTPS，旧 http://103.236.75.83:8899/sign 已 504，这里按顺序试默认 + 社区备用。
     */
    suspend fun signedPCRequest(path: String, parameters: Map<String, String> = emptyMap(), payload: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val account = credentials
        val ts = System.currentTimeMillis()
        val device = ts.toString()
        val query = linkedMapOf(
            "aid" to "386088", "app_name" to "luna_pc", "region" to "cn", "geo_region" to "cn", "os_region" to "cn",
            "sim_region" to "", "device_id" to device, "cdid" to "", "iid" to (ts + 1).toString(),
            "version_name" to "3.3.0", "version_code" to "30030000", "channel" to "official", "build_mode" to "master",
            "network_carrier" to "", "ac" to "wifi", "tz_name" to "Asia/Shanghai", "resolution" to "",
            "device_platform" to "windows", "device_type" to "Windows", "os_version" to "Windows 11", "fp" to device,
        ).apply { putAll(parameters) }
        var url = buildUrl(Host.PC.base + path, query)
        val bytes = payload?.let { sortedJson(it).toByteArray() }
        val method = if (bytes == null) "GET" else "POST"
        val headers = linkedMapOf("User-Agent" to "LunaPC/3.3.0(359450208)", "x-luna-background-type" to "foreground",
            "x-luna-is-background-req" to "0", "x-luna-is-local-user" to "1")
        val cookie = accountCookie(account)
        if (cookie.isNotEmpty()) headers["Cookie"] = cookie
        if (bytes != null) { headers["Content-Type"] = "application/json; charset=utf-8"; headers["X-SS-STUB"] = md5(bytes).uppercase() }
        val signReq = JSONObject().put("url", url.toString()).put("method", method).put("body", bytes?.let { String(it) } ?: "")
            .put("headers", JSONObject(headers as Map<*, *>)).put("ts_ms", ts)
        var signature: JSONObject? = null
        var signerHeaders: Map<String, String>? = null
        for ((index, service) in SIGNER_SERVICES.withIndex()) {
            val candidate = try {
                noRedirect.newBuilder().callTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build().newCall(
                    Request.Builder().url(service.first).header("Authorization", "Bearer ${service.second}")
                        .post(signReq.toString().toRequestBody("application/json".toMediaType())).build()
                ).execute().use { r -> if (r.code !in 200..299) null else runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrNull() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (candidate == null || (candidate.has("ok") && !candidate.optBoolean("ok", true))) continue
            val returned = HashMap<String, Any?>()
            candidate.keys().forEach { returned[it] = candidate.opt(it) }
            candidate.optJSONObject("headers")?.let { h -> h.keys().forEach { returned[it] = h.opt(it) } }
            val extracted = HashMap<String, String>()
            var valid = true
            for (key in listOf("x-helios", "x-medusa")) {
                val v = returned.entries.firstOrNull { it.key.lowercase() == key }?.value as? String
                if (v.isNullOrEmpty() || v.contains('\n')) { valid = false; break }
                extracted[key] = v
            }
            if (valid) {
                signature = candidate
                signerHeaders = extracted
                if (index > 0) android.util.Log.w("YinDuo", "汽水默认签名服务不可用，已切换到备用签名服务")
                break
            }
        }
        val sig = signature ?: throw QishuiException(SIGNER)
        val signedHeaders = signerHeaders ?: throw QishuiException(SIGNER)
        for ((key, value) in signedHeaders) headers[key] = value
        val ub = url.newBuilder()
        for ((field, name) in listOf("ms_token" to "msToken", "a_bogus" to "a_bogus")) {
            sig.optString(field).takeIf { it.isNotEmpty() }?.let { ub.addQueryParameter(name, it) }
        }
        url = ub.build()
        if (!isCurrent(account)) throw CancellationException()
        val rb = Request.Builder().url(url)
        headers.forEach { (k, v) -> rb.header(k, v) }
        if (bytes != null) rb.post(bytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
        noRedirect.newCall(rb.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code !in 200..299 || text.isEmpty()) throw QishuiException(SIGNER)
            val body = runCatching { JSONObject(text) }.getOrElse { throw QishuiException(INVALID) }
            validate(body)
            body
        }
    }

    private suspend fun signedPCPost(path: String, payload: JSONObject): JSONObject {
        if (!isLoggedIn) throw NeedLoginException("汽水")
        return signedPCRequest(path, payload = payload)
    }

    // ---------------- 账号 ----------------

    suspend fun profile(sessionID: String, cookie: String? = null): JSONObject {
        if (!validSessionID(sessionID)) throw QishuiException(EXPIRED)
        val body = request(Host.PC, "/luna/pc/me", mapOf("aid" to "386088"), cookie = cookie ?: "sessionid=$sessionID;")
        val p = body.optJSONObject("my_info") ?: body.optJSONObject("user") ?: body
        if (string(p.opt("id")).isEmpty()) throw QishuiException(EXPIRED)
        return p
    }

    suspend fun profile(credentials: Map<String, String>) = profile(credentials["sessionid"].orEmpty(), accountCookie(credentials))

    suspend fun account(): Account? {
        if (!isLoggedIn) return null
        val c = credentials
        return Account(Platform.QISHUI, c["userid"].orEmpty(), nickname, c["avatar"]?.takeIf { it.isNotEmpty() })
    }

    /** 刷新昵称头像（iOS refreshProfile）。 */
    suspend fun refreshProfile() {
        val current = credentials
        if (!isLoggedIn) return
        val info = runCatching { profile(current) }.getOrNull() ?: return
        if (string(info.opt("id")) != current["userid"] || credentials != current) return
        val next = current.toMutableMap()
        profileAvatar(info).takeIf { it.isNotEmpty() }?.let { next["avatar"] = it }
        string(info.opt("nickname") ?: info.opt("name")).takeIf { it.isNotEmpty() }?.let { next["nickname"] = it }
        if (next != current) runCatching { restore(next) }
    }

    /** true = 有效，false = 确认失效，null = 网络问题判断不了。 */
    suspend fun validity(): Boolean? = try {
        val info = profile(credentials)
        string(info.opt("id")) == userID
    } catch (e: CancellationException) { throw e } catch (e: QishuiException) {
        if (e.message == EXPIRED || e.code == 1000016) false else null
    } catch (e: Exception) { null }

    // ---------------- 歌单 / 收藏 / 最近 ----------------

    private val trackTypes = java.util.concurrent.ConcurrentHashMap<String, Int>()

    suspend fun userPlaylists(): List<PlaylistInfo> {
        if (!isLoggedIn) throw NeedLoginException("汽水")
        val account = credentials
        var cursor = ""; val cursors = HashSet<String>(); val seen = HashSet<String>(); val out = ArrayList<PlaylistInfo>()
        while (true) {
            val body = request(Host.PC, "/luna/pc/me/playlist", mapOf("aid" to "386088", "iid" to "27960026095955",
                "version_code" to "30020100", "cursor" to cursor, "count" to "50"), cookie = accountCookie(account))
            if (!isCurrent(account)) throw CancellationException()
            body.optJSONArray("playlists").forEachObj { item -> playlist(item)?.let { if (seen.add(it.id)) out += it } }
            if (!boolean(body.opt("has_more"))) return out
            cursor = string(body.opt("next_cursor"))
            if (cursor.isEmpty() || !cursors.add(cursor) || cursors.size >= 200) throw QishuiException(INVALID)
        }
    }

    suspend fun playlistSongs(id: String): List<Song> = try {
        loadPlaylist(id, Host.PC)
    } catch (e: QishuiException) {
        if (e.message != INVALID) throw e
        loadPlaylist(id, Host.APP)
    }

    private suspend fun loadPlaylist(id: String, host: Host): List<Song> {
        val account = credentials
        val cookie = if (isLoggedIn) accountCookie(account) else ""
        var cursor = ""; val visited = HashSet<String>(); val songs = ArrayList<Song>(); val seen = HashSet<String>()
        var trackCount: Int? = null; var nonTrack = false
        while (true) {
            val response = if (host == Host.PC) send(Host.PC, "/luna/pc/playlist/detail", mapOf("aid" to "386088", "playlist_id" to id,
                "cursor" to cursor, "count" to "50", "app_name" to "luna_pc", "device_platform" to "windows", "version_code" to "30030000"),
                cookie = cookie, userAgent = PC_UA, protectsAccount = true).first
            else send(Host.APP, "/luna/playlist/detail", payload = JSONObject().put("playlist_id", id).put("playlist_type", trackTypes[id] ?: 0)
                .put("cursor", cursor).put("count", 50), cookie = cookie, protectsAccount = true).first
            if (!isCurrent(account)) throw CancellationException()
            val body = response.optJSONObject("data") ?: response
            body.optJSONObject("playlist")?.let { m -> string(m.opt("count_tracks") ?: m.opt("track_count")).toIntOrNull()?.let { trackCount = it } }
            val hasMore = boolean(body.opt("has_more"))
            val resources = body.optJSONArray("media_resources")
            if (resources == null) {
                if (!hasMore && (trackCount == 0 || (cursor.isNotEmpty() && songs.isNotEmpty()))) return songs
                throw QishuiException(INVALID)
            }
            resources.forEachObj { res ->
                val entity = res.optJSONObject("entity") ?: res
                nonTrack = nonTrack || entity.optJSONObject("video") != null || entity.optJSONObject("ugc_video") != null
                song(trackEntity(res))?.let { if (seen.add(it.id)) songs += it }
            }
            if (!hasMore) {
                if (songs.isEmpty() && trackCount != 0 && !nonTrack && !(resources.length() == 0 && trackCount == null)) throw QishuiException(INVALID)
                return songs
            }
            val next = string(body.opt("next_cursor"))
            if (next.isEmpty() || next == cursor || !visited.add(next) || visited.size >= 200) throw QishuiException(INVALID)
            cursor = next
        }
    }

    data class AlbumRef(val id: String, val name: String, val artist: String, val cover: String?, val size: Int)
    data class ArtistRef(val id: String, val name: String, val cover: String?)

    /** 收藏的专辑 / 关注的歌手（iOS collectionItems）。 */
    private suspend fun collectionItems(kind: String): List<JSONObject> {
        if (!isLoggedIn) throw NeedLoginException("汽水")
        val account = credentials
        val path = if (kind == "artist") "/luna/me/collection/artist" else "/luna/me/collection/mixed"
        val query = linkedMapOf("aid" to "386088", "app_name" to "luna_pc", "device_platform" to "windows",
            "version_code" to "30030000", "cursor" to "", "count" to "100")
        if (kind != "artist") query["item_types"] = kind
        val items = ArrayList<JSONObject>(); val ids = HashSet<String>(); val cursors = HashSet<String>()
        while (true) {
            val body = try {
                send(Host.PC, path, query, cookie = accountCookie(account), userAgent = PC_UA, protectsAccount = true).first
            } catch (e: QishuiException) { if (e.code == 1000016) throw QishuiException(EXPIRED) else throw e }
            if (!isCurrent(account)) throw CancellationException()
            val hasMore = boolean(body.opt("has_more"))
            val rows = if (kind == "artist") (body.optJSONArray("artists") ?: body.optJSONArray("artist_collections")) else body.optJSONArray("mixed_collections")
            if (rows != null) rows.forEachObj { row ->
                val item = row.optJSONObject(kind) ?: if (kind == "artist") row else null
                if (item != null) { val id = string(item.opt("id")); if (id.isNotEmpty() && ids.add(id)) items += item }
            } else if (hasMore) throw QishuiException(INVALID)
            if (!hasMore) return items
            val c = string(body.opt("next_cursor"))
            if (c.isEmpty() || !cursors.add(c) || cursors.size >= 200) throw QishuiException(INVALID)
            query["cursor"] = c
        }
    }

    suspend fun likedAlbums(): List<AlbumRef> = collectionItems("album").map { o ->
        val artists = o.optJSONArray("artists").mapObj { artistName(it) }.filter { it.isNotEmpty() }
        AlbumRef(string(o.opt("id")), string(o.opt("name")), artists.joinToString(" / "),
            imageURL(o.opt("url_cover") ?: o.opt("cover_url")).ifEmpty { null }, number(o.opt("count_tracks")).toInt())
    }

    suspend fun likedArtists(): List<ArtistRef> = collectionItems("artist").mapNotNull { artistRef(it) }

    /** 云端最近播放（iOS recentSongPlays）：(毫秒时间戳, 歌)。 */
    suspend fun recentSongs(limit: Int = 50): List<Pair<Long, Song>> {
        if (!isLoggedIn) throw NeedLoginException("汽水")
        val account = credentials
        var cursor = ""; val cursors = HashSet<String>(); val seen = HashSet<String>(); val out = ArrayList<Pair<Long, Song>>()
        while (true) {
            if (cursors.size >= 20 || !cursors.add(cursor)) throw QishuiException(INVALID)
            val body = try {
                send(Host.PC, "/luna/pc/me/recently-played-media", mapOf("cursor" to cursor, "count" to minOf(50, limit).toString(),
                    "media_type" to "track", "scene" to "", "aid" to "386088", "iid" to "27960026095955",
                    "version_code" to "30030000", "device_platform" to "windows"),
                    cookie = accountCookie(account), userAgent = PC_UA, protectsAccount = true).first
            } catch (e: QishuiException) { if (e.code == 1000016) throw QishuiException(EXPIRED) else throw e }
            if (!isCurrent(account)) throw CancellationException()
            val rows = body.optJSONArray("media") ?: return out
            rows.forEachObj { row ->
                val t = number(row.opt("play_start_timestamp"))
                val s = song(trackEntity(row))
                if (t > 0 && t < 1e14 && s != null && seen.add(s.id) && out.size < limit)
                    out += (if (t > 1e10) t.toLong() else (t * 1000).toLong()) to s
            }
            if (out.size >= limit || !boolean(body.opt("has_more"))) return out
            cursor = string(body.opt("next_cursor"))
            if (cursor.isEmpty()) throw QishuiException(INVALID)
        }
    }

    suspend fun setLiked(trackID: String, liked: Boolean) {
        val payload = JSONObject().put("media", JSONArray().put(JSONObject().put("type", "track").put("id", trackID)))
        if (liked) payload.put("scene", "")
        val body = signedPCPost("/luna/pc/me/collection/media" + if (liked) "" else "/delete", payload)
        if (!(string(body.opt("status_code")) == "0" || (!body.has("status_code") && body.optJSONObject("status_info") != null))) throw QishuiException(INVALID)
    }

    // ---------------- 发现 / 搜索 / 歌手 / 专辑 ----------------

    data class Chart(val id: String, val name: String, val cover: String?)

    suspend fun charts(): List<Chart> {
        val body = runCatching { request(Host.PC, "/luna/pc/discover", CHART_QUERY, JSONObject(), cookie = "") }.getOrNull()
        val found = ArrayList<Chart>()
        body?.optJSONArray("blocks").forEachObj { b ->
            if (string(b.opt("type")) != "discover_top_song_list") return@forEachObj
            b.optJSONArray("inner_block").forEachObj { inner ->
                val id = string(inner.opt("inner_block_id")); val title = string(inner.opt("title"))
                if (string(inner.opt("type")) != "discover_track_top_list" || (id.toLongOrNull() ?: 0) <= 0 || title.isEmpty()) return@forEachObj
                val cover = KNOWN_CHARTS.firstOrNull { it.id == id }?.cover ?: run {
                    var c: String? = null
                    inner.optJSONArray("resources").forEachObj { r -> if (c == null) c = song(r.optJSONObject("entity")?.optJSONObject("ranked_track")?.optJSONObject("track"))?.cover }
                    c
                }
                found += Chart(id, title, cover)
            }
        }
        val seen = HashSet<String>()
        return (found + KNOWN_CHARTS).filter { seen.add(it.id) }
    }

    // ---------------- 听歌模式 / 推荐流（iOS QishuiListeningScenes.swift） ----------------

    /** 一个听歌模式：默认推荐 / 熟悉 / 新鲜 + 汽水下发的场景（sceneID 非空）。 */
    data class Scene(val title: String, val mode: String, val sceneID: Int?) {
        val id: String get() = mode
    }

    /** 推荐流游标：首次请求标记、累计请求数、是否还有。 */
    data class FeedState(val scene: Scene, val startedAt: Long, val requestCount: Int = 0, val hasMore: Boolean = true)

    suspend fun listeningScenes(): List<Scene> {
        val body = signedPCPost("/luna/pc/feed/mode", JSONObject())
        val blocks = body.optJSONArray("feed_mode_block") ?: throw QishuiException(INVALID)
        val seen = PREFERENCES.map { it.id }.toMutableSet()
        val scenes = ArrayList<Scene>()
        blocks.forEachObj { b ->
            b.optJSONArray("feed_mode").forEachObj { entry ->
                val scene = entry.optJSONObject("entity")?.optJSONObject("feed_scene_mode")
                val mode = string(scene?.opt("sub_queue_type")); val title = string(entry.opt("text"))
                val id = string(scene?.opt("scene_mode_id")).toIntOrNull()
                if (id != null && id >= 0 && mode.isNotEmpty() && title.isNotEmpty() && seen.add(mode)) scenes += Scene(title, mode, id)
            }
        }
        return PREFERENCES + scenes
    }

    fun feedState(scene: Scene) = FeedState(scene, System.currentTimeMillis() / 1000)

    private suspend fun feedPage(state: FeedState): Pair<List<Song>, FeedState> {
        val first = state.requestCount == 0
        val count = state.requestCount + 1
        val payload = JSONObject().put("played_media", JSONArray())
            .put("did_first_use_time", state.startedAt)
            .put("is_first_request", first).put("is_did_first_request", first)
            .put("feed_counts", JSONObject().put("mix_session_count", count))
        state.scene.sceneID?.let { payload.put("feed_preference", JSONObject().put("scene_mode_id", it)) }
            ?: run { if (state.scene.id != DEFAULT_SCENE.id) payload.put("feed_preference", JSONObject().put("preference_mode", state.scene.mode)) }
        val body = signedPCPost("/luna/pc/feed/song-tab", payload)
        val items = body.optJSONArray("items") ?: throw QishuiException(INVALID)
        val seen = HashSet<String>()
        val songs = items.mapObj { song(trackEntity(it)) }.filterNotNull().filter { seen.add(it.id) }
        val more = if (body.has("has_more")) boolean(body.opt("has_more")) else true
        return songs to state.copy(requestCount = count, hasMore = more)
    }

    /** 下一批推荐；跳过队列里已有的。一批全重复就再翻最多 3 页（iOS continueFeed）。 */
    suspend fun nextFeed(state: FeedState, excluding: Set<String>): Pair<List<Song>, FeedState> {
        var next = state
        repeat(3) {
            if (!next.hasMore) return emptyList<Song>() to next
            val (songs, s) = feedPage(next); next = s
            val fresh = songs.filter { it.id !in excluding }
            if (fresh.isNotEmpty()) return fresh to next
        }
        return emptyList<Song>() to next
    }

    data class Radio(val id: String, val name: String, val cover: String?, val flowType: Int, val trigger: String, val desc: String?, val tint: String?)

    /** 歌单广场「推荐歌单」（iOS discoveryPlaylists：/luna/pc/discover/mix sub_channel 0，exposure 列表翻页，不签名不带 Cookie）。
     *  返回 (歌单, 这页的 inner_block_id, 还有下一页)。 */
    suspend fun discoveryPlaylists(exposure: List<Long>): Triple<List<PlaylistInfo>, List<Long>, Boolean> {
        val body = request(Host.PC, "/luna/pc/discover/mix", CHART_QUERY, JSONObject().put("block_type", "discover_playlist_mix")
            .put("sub_channel_id", 0).put("exposure_radio_list", JSONArray(exposure)), cookie = "")
        val blocks = body.optJSONArray("inner_block") ?: throw QishuiException(INVALID)
        val seen = HashSet<String>(); val out = ArrayList<PlaylistInfo>(); val ids = ArrayList<Long>()
        blocks.forEachObj { b ->
            string(b.opt("inner_block_id")).toLongOrNull()?.let { ids += it }
            (listOf(b) + b.optJSONArray("resources").mapObj { it }).forEach { r ->
                playlist(r.optJSONObject("entity")?.optJSONObject("playlist"))?.takeIf { it.name.isNotEmpty() && seen.add(it.id) }?.let { out += it }
            }
        }
        val more = body.opt("has_more").let { it == true || (it as? Number)?.toInt() == 1 || it == "true" }
        return Triple(out, ids, more)
    }

    /** 发现页电台（iOS discoveryRadios + YDAggModeStyles：同一个 /luna/pc/discover/mix sub_channel -2，不签名、不带 Cookie）。 */
    suspend fun discoveryRadios(): List<Radio> {
        val body = request(Host.PC, "/luna/pc/discover/mix", CHART_QUERY, JSONObject().put("block_type", "discover_playlist_mix")
            .put("sub_channel_id", -2).put("exposure_radio_list", JSONArray()), cookie = "")
        val blocks = body.optJSONArray("inner_block") ?: throw QishuiException(INVALID)
        val seen = HashSet<String>(); val out = ArrayList<Radio>()
        blocks.forEachObj { b -> b.optJSONArray("resources").forEachObj { r ->
            val st = r.optJSONObject("style") ?: return@forEachObj
            if (string(r.opt("type")) != "radio") return@forEachObj
            // 不用 android.net.Uri：单测（JVM）里它是空壳
            val qs = string(st.opt("link")).substringAfter('?', "").split('&').mapNotNull { kv ->
                kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") } }.toMap()
            val id = string(r.opt("resource_id")).ifEmpty { qs["queue_id"].orEmpty() }
            val title = string(st.opt("title"))
            if (id.isEmpty() || title.isEmpty() || !seen.add(id)) return@forEachObj
            val color = st.optJSONObject("cover_color")
            val rgb = (color?.optJSONObject("dominant_color") ?: color?.optJSONObject("base_five_color"))?.optString("rgb")?.takeIf { it.length == 6 && it.toIntOrNull(16) != null }
            out += Radio(id, title, imageURL(st.optJSONArray("cover_url_list")?.opt(0)).ifEmpty { null },
                qs["flow_type"]?.toIntOrNull() ?: 2, qs["trigger_info"].orEmpty(),
                string(st.opt("desc")).ifEmpty { null }, rgb)
        } }
        return out
    }

    /** 电台一批歌（iOS feedPage .radio：/luna/pc/feed/radio/tracks，要签名）。 */
    suspend fun radioSongs(r: Radio): List<Song> {
        val body = signedPCPost("/luna/pc/feed/radio/tracks", JSONObject().put("played_media", JSONArray()).put("radio_id", r.id)
            .put("cursor", "").put("flow_type", r.flowType).put("trigger_info", r.trigger))
        val items = body.optJSONArray("items") ?: throw QishuiException(INVALID)
        val seen = HashSet<String>()
        return items.mapObj { song(trackEntity(it)) }.filterNotNull().filter { seen.add(it.id) }
    }

    suspend fun chartSongs(id: String): List<Song> {
        val body = request(Host.PC, "/luna/pc/charts/$id", CHART_QUERY, cookie = "")
        val rows = body.optJSONObject("chart")?.optJSONArray("track_ranks") ?: throw QishuiException(INVALID)
        return rows.mapObj { song(it.optJSONObject("track")) }.filterNotNull()
    }

    private suspend fun searchRaw(keyword: String, type: String, limit: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>(); val seen = HashSet<String>(); val cursors = HashSet<String>()
        var cursor = "0"; var more = true
        while (out.size < limit && more) {
            if (cursors.size >= 200 || !cursors.add(cursor)) throw QishuiException(INVALID)
            val body = signedPCRequest("/luna/pc/search/$type", mapOf("q" to keyword, "cursor" to cursor, "count" to "20"))
            val groups = body.optJSONArray("result_groups") ?: throw QishuiException(INVALID)
            val gl = groups.mapObj { it }
            for (g in gl) g.optJSONArray("data").forEachObj { res ->
                val entity = res.optJSONObject("entity") ?: res
                val obj = if (type == "track") trackEntity(res) else entity.optJSONObject(type)
                if (obj != null) { val id = string(obj.opt("id")); if (id.isNotEmpty() && seen.add(id)) out += obj }
            }
            val pg = gl.firstOrNull { boolean(it.opt("has_more")) } ?: gl.firstOrNull()
            val next = string(pg?.opt("next_cursor") ?: body.opt("next_cursor") ?: body.opt("cursor"))
            more = boolean(pg?.opt("has_more") ?: body.opt("has_more")) && next.isNotEmpty() && next != cursor
            cursor = next
        }
        return out.take(limit)
    }

    suspend fun search(keyword: String, limit: Int = 30): List<Song> = searchRaw(keyword, "track", limit).mapNotNull { song(it) }

    suspend fun searchArtists(keyword: String, limit: Int = 20): List<ArtistRef> = searchRaw(keyword, "artist", limit).mapNotNull { artistRef(it) }

    suspend fun artistSongs(id: String): List<Song> {
        if (id.isEmpty() || !id.all(Char::isDigit)) throw QishuiException("汽水音乐暂时无法播放这首歌")
        val body = send(Host.PC, "/luna/pc/artists/$id", mapOf("aid" to "386088"), userAgent = PC_UA).first
        val extra = runCatching {
            send(Host.PC, "/luna/pc/artists/$id/tracks", mapOf("aid" to "386088", "cursor" to "", "count" to "50"), userAgent = PC_UA).first.optJSONArray("tracks").mapObj { it }
        }.getOrDefault(emptyList())
        val seen = HashSet<String>()
        return (body.optJSONArray("hot_tracks").mapObj { it } + extra).mapNotNull { song(it) }.filter { seen.add(it.id) }.take(50)
    }

    /** 歌手专辑（iOS artistContent(.albums)：/luna/pc/artists/{id}/albums 游标分页，取第一页）。 */
    suspend fun artistAlbums(id: String, limit: Int = 30): List<AlbumRef> {
        if (id.isEmpty() || !id.all(Char::isDigit)) return emptyList()
        val body = send(Host.PC, "/luna/pc/artists/$id/albums", mapOf("aid" to "386088", "cursor" to "", "count" to "$limit"), userAgent = PC_UA).first
        return body.optJSONArray("albums").mapObj { o ->
            val artists = o.optJSONArray("artists").mapObj { artistName(it) }.filter { it.isNotEmpty() }
            val rd = number(o.opt("release_date")); val ms = if (rd < 10_000_000_000.0) rd * 1000 else rd
            AlbumRef(string(o.opt("id")), string(o.opt("name")), artists.joinToString(" / "),
                imageURL(o.opt("url_cover") ?: o.opt("cover_url")).ifEmpty { null }, number(o.opt("count_tracks")).toInt()) to
                (if (ms > 0) java.util.Calendar.getInstance().apply { timeInMillis = ms.toLong() }.get(java.util.Calendar.YEAR).toString() else "")
        }.filter { it.first.id.isNotEmpty() && it.first.name.isNotEmpty() }.map { lastAlbumYears[it.first.id] = it.second; it.first }
    }
    /** 专辑 id → 年份（AlbumRef 没有年份字段，单独存）。 */
    val lastAlbumYears = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 关注 / 取关歌手（iOS setCollection(.artist)：/luna/pc/me/collection/artist，走签名服务）。 */
    suspend fun setArtistFollowed(id: String, follow: Boolean) {
        val body = signedPCPost("/luna/pc/me/collection/artist" + if (follow) "" else "/delete", JSONObject().put("artist_ids", JSONArray().put(id)))
        if (!(string(body.opt("status_code")) == "0" || (!body.has("status_code") && body.optJSONObject("status_info") != null))) throw QishuiException(INVALID)
    }

    suspend fun albumSongs(id: String): List<Song> {
        if (id.isEmpty() || !id.all(Char::isDigit)) throw QishuiException("汽水音乐暂时无法播放这首歌")
        val body = send(Host.PC, "/luna/pc/albums/$id", mapOf("aid" to "386088"), userAgent = PC_UA).first
        val tracks = body.optJSONArray("tracks") ?: throw QishuiException(INVALID)
        val album = body.optJSONObject("album_info")
        return tracks.mapObj { t -> if (!t.has("album") && album != null) t.put("album", album); song(t) }.filterNotNull()
    }

    suspend fun hotWords(limit: Int = 8): List<String> =
        keywordTexts(send(Host.PC, "/luna/suggest-words/default", KEYWORD_QUERY, userAgent = PC_UA).first, "").take(limit)

    suspend fun suggest(keyword: String, limit: Int = 8): List<String> {
        val k = keyword.trim(); if (k.isEmpty()) return emptyList()
        val q = KEYWORD_QUERY + mapOf("q" to k, "sug_scene" to "main", "sug_search_id" to java.util.UUID.randomUUID().toString().lowercase())
        val body = send(Host.PC, "/luna/pc/sug", q, userAgent = PC_UA).first
        return keywordTexts(body.opt("sugs") ?: body.opt("data") ?: body, k).take(limit)
    }

    // ---------------- 歌词（iOS QishuiPlayback.lyric） ----------------

    private suspend fun pcWebTrack(id: String) = send(Host.PC, TRACK_PATH, mapOf("track_id" to id, "media_type" to "track", "aid" to "386088",
        "device_platform" to "web", "channel" to "pc_web"), userAgent = BROWSER_UA).first

    private suspend fun seoTrack(id: String, timeoutMs: Long? = null) = send(Host.APP, "/luna/h5/seo_track",
        mapOf("track_id" to id, "device_platform" to "web"), userAgent = BROWSER_UA, timeoutMs = timeoutMs).first

    /** 高光片段（副歌）起点，毫秒；没标就是 null（iOS trackInfo.chorusStart）。 */
    suspend fun chorusStart(id: String): Long? {
        val body = try { pcWebTrack(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { seoTrack(id) }
        return number(track(body).optJSONObject("chorus")?.opt("start")).toLong().takeIf { it > 0 }
    }

    suspend fun lyrics(id: String): List<LyricLine> {
        val pc = runCatching { pcWebTrack(id) }.getOrNull()
        val original = pc?.let { lyricsIn(it, null) }
        if (original != null && original.second) return original.first
        return try {
            val body = seoTrack(id, if (original == null) null else 3000)
            lyricsIn(body, original?.first)?.first ?: original?.first ?: emptyList()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { original?.first ?: throw e }
    }

    /** 返回 (歌词行, 是否带翻译)。 */
    private fun lyricsIn(body: JSONObject, preferred: List<LyricLine>?): Pair<List<LyricLine>, Boolean>? {
        val seo = body.optJSONObject("seo_track")
        val payloads = listOfNotNull(body.optJSONObject("lyric"), seo?.optJSONObject("lyric"), track(body).optJSONObject("lyric"))
        val translation = payloads.asSequence().mapNotNull { p ->
            listOfNotNull(p.optJSONObject("translations")?.optString("cn"), p.optJSONObject("lang_translations")?.optJSONObject("CHINESE")?.optString("content"))
                .firstOrNull { it.isNotEmpty() && LyricParser.parseLrc(it).isNotEmpty() }
        }.firstOrNull()
        val base = preferred ?: payloads.asSequence().mapNotNull { p ->
            val content = p.optString("content").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            parseKrc(content).ifEmpty { LyricParser.parseLrc(content) }.takeIf { it.isNotEmpty() }
        }.firstOrNull() ?: return null
        if (translation == null) return base to false
        val tr = LyricParser.parseLrc(translation).associate { it.startMs to it.text }
        return base.map { l ->
            val t = tr[l.startMs] ?: tr.entries.firstOrNull { kotlin.math.abs(it.key - l.startMs) < 300 }?.value
            if (t.isNullOrBlank()) l else l.copy(translation = t)
        } to true
    }

    // ---------------- 播放（普通流直接放；只有加密流时下载解密成本地文件） ----------------

    data class Stream(val url: String, val durationMs: Int, val bitrate: Int, val size: Int, val format: String,
                      val quality: String, val encrypted: Boolean, val playAuth: String = "") {
        val rank: Int get() {
            val f = format.lowercase(); val q = quality.lowercase()
            if (f in LOSSLESS) return if (q.contains("hi")) 4 else 3
            if (q.contains("highest")) return 2
            if (q.contains("higher")) return 1
            if (bitrate >= 256_000) return 2
            if (bitrate >= 160_000) return 1
            return 0
        }
    }

    class EncryptedOnly : Exception("汽水只给了加密音频且解密失败，已尝试换源")

    /** 加密音频解密后的本地缓存目录，由播放器初始化时设置。 */
    @Volatile private var audioCacheDir: File? = null
    private val audioLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun setAudioCacheDir(dir: File) {
        audioCacheDir = dir
        // 上次没下完的流式临时文件（App 被杀会留下）清掉
        runCatching { dir.listFiles()?.filter { it.name.startsWith(".") && it.name.endsWith(".stream") }?.forEach { it.delete() } }
    }

    /** 汽水下发的全部音效参数（iOS effectCatalog：settings v3 → audio_effect）。 */
    suspend fun effectCatalog(): me.rrmm.yinduo.player.FxCatalog? =
        me.rrmm.yinduo.player.FxCatalog.parse(signedPCRequest("/service/settings/v3/", mapOf("caller_name" to "luna_pc")))

    /** 汽水给这首歌单独调校的智能音效参数；没有就 null（用通用版）。 */
    suspend fun intelligentEffect(id: String): String? {
        val body = signedPCPost(TRACK_PATH, JSONObject().put("track_id", id).put("media_type", "track")
            .put("queue_type", "favorite_track_playlist").put("scene_name", "library"))
        val link = body.optJSONObject("track_player")?.optJSONObject("audio_effects")?.opt("intelligent") as? String ?: return null
        if (!link.startsWith("https://")) return null
        return withContext(Dispatchers.IO) {
            Http.client.newCall(Request.Builder().url(link).build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                ?.takeIf { t -> runCatching { JSONObject(t) }.isSuccess }
        }
    }

    /** 汽水给的所有可用流（含加密的，用 encrypted 标出）。 */
    suspend fun streams(id: String): List<Stream> = coroutineScope {
        val account = credentials
        val signed = if (isLoggedIn) async {
            runCatching { signedPCPost(TRACK_PATH, JSONObject().put("track_id", id).put("media_type", "track")
                .put("queue_type", "favorite_track_playlist").put("scene_name", "library")) }
        } else null
        var full = 0
        val web = runCatching {
            val body = runCatching { pcWebTrack(id) }.getOrElse { seoTrack(id) }
            full = number(track(body).opt("duration")).toInt()
            resolveStreams(body, full)
        }
        if (!isCurrent(account)) throw CancellationException()
        val s = signed?.await()?.getOrNull()?.let { runCatching { resolveStreams(it, full) }.getOrNull() }
        if (s != null) return@coroutineScope s + web.getOrDefault(emptyList())
        web.getOrThrow()
    }

    /** 优先选不加密的流；只有加密流时边下边解边放（iOS StreamingAudio），不支持流式才整首下载解密。都失败才抛错（由仓库层换源）。 */
    suspend fun streamUrl(id: String, q: Quality): StreamInfo {
        val all = streams(id)
        val plain = all.filter { !it.encrypted }
        if (plain.isNotEmpty()) return pickStream(plain, q).let { StreamInfo(it.url, qualityLabel(it), false) }
        val encrypted = all.filter { it.encrypted && it.playAuth.isNotEmpty() }
        if (encrypted.isEmpty()) throw if (all.isNotEmpty()) EncryptedOnly() else QishuiException("汽水音乐暂时无法播放这首歌")
        val best = pickStream(encrypted, q)
        return decryptStream(id, best)
    }

    private fun pickStream(candidates: List<Stream>, q: Quality): Stream {
        val limit = q.ordinal
        val ordered = candidates.sortedWith(
            compareByDescending<Stream> { it.rank }.thenByDescending { it.bitrate }.thenByDescending { it.size }
        )
        return ordered.firstOrNull { it.rank <= limit } ?: ordered.last()
    }

    private fun qualityLabel(s: Stream) =
        Quality.entries[s.rank.coerceIn(0, Quality.entries.size - 1)].value

    /**
     * 加密流：边下边解边放（iOS StreamingAudio），攒够约 3 秒就能出声；下完的文件留在缓存下一次直接用。
     * 不支持流式（moov 在 mdat 后面）或流失败 → 退回整首下载再解密（原来那条路）。
     */
    private suspend fun decryptStream(trackID: String, stream: Stream): StreamInfo = withContext(Dispatchers.IO) {
        val mediaUrl = mediaURL(stream.url) ?: throw QishuiException("汽水音乐暂时无法播放这首歌")
        val media = runCatching { java.net.URI(mediaUrl) }.getOrNull()
            ?: throw QishuiException("汽水音乐暂时无法播放这首歌")
        val key = try {
            QishuiAudio.key(stream.playAuth)
        } catch (e: Exception) {
            throw QishuiException("汽水加密音频密钥无效")
        }
        val dir = audioCacheDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp", "yinduo-qishui-audio")
        if (!dir.exists() && !dir.mkdirs()) throw QishuiException("汽水加密音频缓存目录不可用")
        val mediaPath = media.rawPath?.takeIf { it.isNotEmpty() } ?: mediaUrl
        val identity = listOf(userID, trackID, mediaPath, stream.quality, stream.format, stream.size.toString(),
            key.joinToString("") { "%02x".format(it) }).joinToString("\n")
        val identifier = QishuiAudio.sha256Hex(identity)
        val destination = File(dir, "$identifier.m4a")
        val label = qualityLabel(stream)
        if (destination.isFile && destination.length() > 0) {
            android.util.Log.i("YinDuo", "汽水原生播放 track=$trackID quality=${stream.quality} 用已解好的整首 fileLen=${destination.length()}")
            return@withContext StreamInfo(destination.toURI().toString(), label, false)
        }

        // 边下边解边放
        val t0 = System.currentTimeMillis()
        val live = QishuiStreams.start(identifier, "qishui:$trackID", media.toASCIIString(), stream.size, stream.durationMs, key, dir, destination)
        val streamed = try {
            live.awaitReady()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.i("YinDuo", "汽水边解密 不行（${e.message}），退回整首下载 track=$trackID")
            QishuiStreams.discard(identifier, live)
            false
        }
        if (streamed) {
            android.util.Log.i("YinDuo", "汽水原生播放 track=$trackID quality=${stream.quality} format=${stream.format} " +
                "边解密能放=${System.currentTimeMillis() - t0}ms 已下=${live.writtenBytes() / 1024}KB/${live.totalBytes() / 1024}KB " +
                "keyLen=${key.size} keyMd5=${QishuiAudio.md5Hex(key).take(6)}")
            return@withContext StreamInfo(QishuiStreams.uri(identifier), label, false)
        }

        // 兜底：整首下载再解密
        val lock = audioLocks.computeIfAbsent(identifier) { Any() }
        synchronized(lock) {
            if (!destination.isFile || destination.length() <= 0) {
                val download = File(dir, ".$identifier.download")
                try {
                    downloadEncrypted(media, download, stream.size)
                    try {
                        QishuiAudio.decryptFile(download, destination, key)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                        throw QishuiException("汽水加密音频解密失败")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: QishuiException) {
                    throw e
                } catch (e: Exception) {
                    throw QishuiException("汽水加密音频下载失败")
                } finally {
                    download.delete()
                }
            }
        }
        if (!destination.isFile || destination.length() <= 0) throw QishuiException("汽水加密音频解密失败")
        android.util.Log.i("YinDuo", "汽水原生播放 track=$trackID quality=${stream.quality} format=${stream.format} " +
            "size=${stream.size} keyLen=${key.size} keyMd5=${QishuiAudio.md5Hex(key).take(6)} fileLen=${destination.length()}")
        StreamInfo(destination.toURI().toString(), label, false)
    }

    private fun downloadEncrypted(url: java.net.URI, destination: File, expectedSize: Int) {
        val client = Http.client.newBuilder().callTimeout(180, java.util.concurrent.TimeUnit.SECONDS).build()
        val request = Request.Builder().url(url.toASCIIString()).header("User-Agent", BROWSER_UA).build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) throw QishuiException("汽水加密音频下载失败（${response.code}）")
            val body = response.body ?: throw QishuiException("汽水加密音频下载失败")
            body.byteStream().use { input ->
                destination.outputStream().buffered().use { output -> input.copyTo(output) }
            }
        }
        val count = destination.length()
        if (count <= 0 || count > 256L * 1024 * 1024) throw QishuiException("汽水加密音频下载失败")
        if (expectedSize > 0 && count < expectedSize) throw QishuiException("汽水加密音频下载不完整")
    }

    private suspend fun resolveStreams(body: JSONObject, fallbackDuration: Int): List<Stream> {
        val seo = body.optJSONObject("seo_track")
        val track = track(body)
        val player = body.optJSONObject("track_player") ?: seo?.optJSONObject("track_player") ?: JSONObject()
        val d = number(track.opt("duration"))
        val fullMs = if (d > 0) d.toInt() else fallbackDuration
        return try { playbackResources(track, player, fullMs) } catch (e: QishuiException) {
            val url = mediaURL(string(player.opt("url_player_info"))) ?: throw e
            val info = withContext(Dispatchers.IO) {
                noRedirect.newCall(Request.Builder().url(url).header("User-Agent", BROWSER_UA).build()).execute().use { r ->
                    if (r.code != 200) null else runCatching {
                        val j = JSONObject(r.body?.string().orEmpty())
                        val res = j.optJSONObject("Result") ?: j.optJSONObject("result")
                        res?.optJSONObject("Data") ?: res?.optJSONObject("data")
                    }.getOrNull()
                }
            } ?: throw e
            playbackResources(track, JSONObject().put("video_model", info.opt("PlayInfoList") ?: info.opt("play_info_list") ?: JSONArray()), fullMs)
        }
    }

    private fun playbackResources(track: JSONObject, player: JSONObject, fullMs: Int): List<Stream> {
        if (fullMs <= 0) throw QishuiException("汽水音乐暂时无法播放这首歌")
        val expiry = number(player.opt("expire_at"))
        if (expiry > 0 && expiry <= System.currentTimeMillis() / 1000.0) throw QishuiException("汽水音乐暂时无法播放这首歌")
        var model: Any? = player.opt("video_model")
        repeat(3) { val t = model as? String ?: return@repeat; model = runCatching { org.json.JSONTokener(t).nextValue() }.getOrNull() }
        val out = ArrayList<Stream>(); var preview = false
        val range = track.optJSONObject("playable_range") ?: JSONObject()
        val playable = number(range.opt("duration"))
        val restricted = number(range.opt("start")) != 0.0 || (playable > 0 && playable < fullMs - 1000)
        fun collect(node: Any?, durMs: Double, auth: String, depth: Int) {
            if (depth >= 12) return
            if (node is JSONArray) { for (i in 0 until node.length()) collect(node.opt(i), durMs, auth, depth + 1); return }
            val e = node as? JSONObject ?: return
            val meta = e.optJSONObject("video_meta") ?: JSONObject()
            val enc = e.optJSONObject("encrypt_info") ?: e.optJSONObject("EncryptInfo") ?: e.optJSONObject("encryptInfo") ?: JSONObject()
            val own = listOf(e.opt("play_auth"), e.opt("PlayAuth"), e.opt("spade_a"), enc.opt("spade_a"), enc.opt("SpadeA"), enc.opt("spadeA"), enc.opt("PlayAuth"), enc.opt("play_auth"))
                .map(::string).firstOrNull { it.isNotEmpty() } ?: auth
            val dur = number(e.opt("video_duration") ?: e.opt("duration") ?: e.opt("Duration") ?: meta.opt("duration"))
            val ms = if (dur > 0) (if (dur > 1000) dur else dur * 1000) else durMs
            val url = listOf("main_url", "main_play_url", "MainPlayUrl", "MainUrl", "url", "backup_url", "backup_play_url", "BackupPlayUrl", "BackupUrl", "backup_url_1")
                .firstNotNullOfOrNull { mediaURL(string(e.opt(it))) }
            if (url != null) {
                if (restricted || (ms > 0 && ms < fullMs - 1000)) preview = true
                else if (ms > 0) {
                    val raw = listOf(e.opt("bitrate"), e.opt("Bitrate"), e.opt("BitRate"), meta.opt("bitrate"), meta.opt("real_bitrate")).map(::number).firstOrNull { it > 0 } ?: 0.0
                    val bitrate = (if (raw in 1.0..10_000.0) raw * 1000 else raw).toInt()
                    val size = number(e.opt("size") ?: e.opt("Size") ?: e.opt("file_size") ?: meta.opt("size")).toInt()
                    val quality = string(e.opt("quality") ?: e.opt("Quality") ?: e.opt("definition") ?: meta.opt("quality") ?: e.opt("gear_des_key"))
                    val formats = listOf(e.opt("codec_type"), meta.opt("codec_type"), e.opt("format"), e.opt("Format"), e.opt("vtype"), meta.opt("format")).map { string(it).lowercase() }
                    val format = formats.firstOrNull { it in LOSSLESS || it in LOSSY } ?: formats.firstOrNull { it.isNotEmpty() } ?: ""
                    out += Stream(url, fullMs, bitrate, size, format, quality, own.isNotEmpty(), own)
                }
            }
            e.keys().forEach { collect(e.opt(it), ms, own, depth + 1) }
        }
        collect(model, 0.0, "", 0)
        if (out.isEmpty()) throw QishuiException(if (preview) "汽水音乐当前仅返回试听片段，暂时无法播放完整歌曲" else "汽水音乐暂时无法播放这首歌")
        return out
    }

    // ---------------- 映射 ----------------

    fun song(o: JSONObject?): Song? {
        if (o == null) return null
        val id = string(o.opt("id")); if (id.isEmpty()) return null
        val album = o.optJSONObject("album")
        val artists = o.optJSONArray("artists").mapObj { a -> artistName(a).takeIf { it.isNotEmpty() }?.let { Artist(string(a.opt("id")), it) } }.filterNotNull()
        val cover = album?.let { imageURL(it.opt("url_cover") ?: it.opt("cover_url")) }?.takeIf { it.isNotEmpty() }
            ?: imageURL(o.opt("url_cover") ?: o.opt("cover_url")).takeIf { it.isNotEmpty() }
        return Song(Platform.QISHUI, id, string(o.opt("name")), artists, album?.let { string(it.opt("name")) } ?: "",
            album?.let { string(it.opt("id")).ifEmpty { null } }, cover, number(o.opt("duration") ?: o.opt("duration_ms")).toLong())
    }

    private fun playlist(o: JSONObject?): PlaylistInfo? {
        if (o == null) return null
        val id = string(o.opt("id")); if (id.isEmpty()) return null
        val name = listOf("public_title", "title", "name").map { string(o.opt(it)) }.firstOrNull { it.isNotEmpty() } ?: ""
        trackTypes[id] = number(o.opt("type") ?: o.opt("playlist_type")).toInt()
        return PlaylistInfo(Platform.QISHUI, id, name, imageURL(o.opt("url_cover") ?: o.opt("cover_url")).ifEmpty { null },
            number(o.opt("count_tracks") ?: o.opt("track_count")).toInt(), o.optJSONObject("owner")?.let { string(it.opt("nickname")) }?.ifEmpty { null })
    }

    private fun artistRef(o: JSONObject): ArtistRef? {
        val id = string(o.opt("id")); val name = artistName(o)
        if (id.isEmpty() || name.isEmpty()) return null
        return ArtistRef(id, name, imageURL(o.opt("url_avatar") ?: o.opt("avatar_url")).ifEmpty { null })
    }

    // ---- 评论（iOS QishuiMusicAPI.comments：/luna/pc/comments 按游标翻，攒到够一页为止） ----
    private class CommentCache { val items = ArrayList<me.rrmm.yinduo.model.Comment>(); var cursor = ""; var more = true; val seen = HashSet<String>(); val cursors = HashSet<String>(); var total = 0 }
    private val commentPages = java.util.concurrent.ConcurrentHashMap<String, CommentCache>()

    suspend fun comments(trackID: String, latest: Boolean, offset: Int, limit: Int = 20): me.rrmm.yinduo.model.CommentPage {
        val key = "$trackID:$latest"
        val page = if (offset == 0) CommentCache() else commentPages[key] ?: CommentCache()
        while (page.items.size < offset + limit && page.more) {
            if (page.cursors.size >= 200 || !page.cursors.add(page.cursor)) throw QishuiException(INVALID)
            val body = request(Host.PC, "/luna/pc/comments", mapOf("aid" to "386088", "group_id" to trackID, "group_type" to "0", "count" to "20",
                "cursor" to page.cursor, "sort_type" to (if (latest) "time" else "hot"), "image_strategy" to "2"))
            val hasMore = boolean(body.opt("has_more"))
            body.optJSONArray("comments").forEachObj { item ->
                val id = string(item.opt("id"))
                if (id.isNotEmpty() && page.seen.add(id)) {
                    val u = item.optJSONObject("user")
                    page.items += me.rrmm.yinduo.model.Comment(id, string(u?.opt("nickname")).ifEmpty { "汽水音乐用户" },
                        imageURL(u?.opt("thumb_avatar_url") ?: u?.opt("medium_avatar_url")).ifEmpty { null },
                        string(item.opt("content")), string(item.opt("count_digged")).toIntOrNull() ?: 0, (number(item.opt("time_created")) * 1000).toLong())
                }
            }
            string(body.opt("count")).toIntOrNull()?.let { page.total = it }
            val next = string(body.opt("cursor"))
            if (hasMore && (next.isEmpty() || next in page.cursors)) throw QishuiException(INVALID)
            page.more = hasMore; page.cursor = next
        }
        if (commentPages.size > 30) commentPages.clear()
        commentPages[key] = page
        val items = page.items.drop(offset).take(limit)
        return me.rrmm.yinduo.model.CommentPage(items, maxOf(page.total, page.items.size), page.more || page.items.size > offset + items.size)
    }

    companion object {
        const val KEY_SESSION = "qishui.session"
        val DEFAULT_SCENE = Scene("默认推荐", "default", null)
        val PREFERENCES = listOf(DEFAULT_SCENE, Scene("熟悉模式", "familiar", null), Scene("新鲜模式", "fresh", null))
        const val PC_UA = "LunaPC/3.3.0(359450208)"
        const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        private const val TRACK_PATH = "/luna/pc/track_v2"
        // SodaM 公开默认签名服务（2026-11 起迁到 Cloudflare Tunnel + HTTPS；旧 http://103.236.75.83:8899/sign 已 504）。
        // 会收到请求 URL / 正文 / 用户 Cookie，见 README「隐私说明」。默认服务失败时切社区备用服务。
        private const val SIGNER_URL = "https://signer.lingchuanbio.com/sign"
        private const val SIGNER_TOKEN = "b356ad402bc31ee9e5a99cfdbf41eaa39961a562251c3359"
        private const val COMMUNITY_SIGNER_URL = "https://signer.xxx91n.com/sign"
        private const val COMMUNITY_SIGNER_TOKEN = "79a91f8685c343e2cc6ade18ada6ccaadcd17578cf1cea59"
        private val SIGNER_SERVICES = listOf(SIGNER_URL to SIGNER_TOKEN, COMMUNITY_SIGNER_URL to COMMUNITY_SIGNER_TOKEN)
        const val EXPIRED = "汽水音乐登录已失效，请使用汽水音乐 App 重新扫码"
        const val INVALID = "汽水音乐返回了无法识别的数据，请稍后重试"
        private const val SIGNER = "汽水音乐请求签名失败，请稍后重试"
        private val LOSSLESS = setOf("flac", "alac", "wav", "wave", "pcm", "lpcm", "ape")
        private val LOSSY = setOf("aac", "mp4a", "he-aac", "mp3", "mpeg", "opus", "vorbis", "ogg")
        private val CHART_QUERY = mapOf("aid" to "386088", "app_name" to "luna_pc", "device_platform" to "windows", "version_code" to "30030000", "region" to "cn")
        private val KEYWORD_QUERY = mapOf("aid" to "386088", "app_name" to "luna_pc", "device_platform" to "windows", "version_code" to "30030000")
        private val KNOWN_CHARTS = listOf(
            Triple("7036274230471712007", "热歌榜", "tos-cn-i-b829550vbb/discover-mix-tophits"),
            Triple("7060812597884869927", "新歌榜", "tos-cn-i-b829550vbb/discover-mix-newcharts"),
            Triple("7061475546400005410", "欧美榜", "tos-cn-i-b829550vbb/discover-mix-ushits"),
            Triple("7415959718721494311", "音乐人歌曲榜", "tos-cn-v-2774c002/o8FQKiQQBxHWa2hzsBNAgYOX6iEHEAibADAbfB"),
        ).map { (id, n, uri) -> Chart(id, n, "https://p3-luna.douyinpic.com/img/$uri~tplv-b829550vbb-resize:960:960.png") }

        fun validSessionID(v: String) = v.isNotEmpty() && v.length <= 4096 && v.none { it.isWhitespace() || it == ';' || it.code < 32 || it.code == 127 }
        fun session(a: Map<String, String>) = a.filterKeys { it != "nickname" && it != "avatar" }

        fun cookieDictionary(header: String): Map<String, String> = header.split(';').mapNotNull {
            val kv = it.split('=', limit = 2).map(String::trim); if (kv.size == 2) kv[0] to kv[1] else null
        }.toMap()
        fun cookieHeader(c: Map<String, String>) = c.entries.sortedBy { it.key }.joinToString("; ") { "${it.key}=${it.value}" }
        private val ACCOUNT_COOKIES = setOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss", "ssid_ucp_v1", "session_tlb_tag", "passport_csrf_token", "passport_csrf_token_default")
        fun accountCookies(v: Map<String, String>) = v.filter { it.key in ACCOUNT_COOKIES && validSessionID(it.value) }
        fun accountCookie(c: Map<String, String>): String {
            val stored = accountCookies(cookieDictionary(c["cookie"].orEmpty()))
            if (stored.isNotEmpty()) return cookieHeader(stored)
            return if (validSessionID(c["sessionid"].orEmpty())) "sessionid=${c["sessionid"]};" else ""
        }
        fun loginCredentials(sessionID: String, profile: JSONObject, cookie: String?): Map<String, String> {
            val r = mutableMapOf("sessionid" to sessionID, "userid" to string(profile.opt("id")),
                "nickname" to string(profile.opt("nickname") ?: profile.opt("name")), "avatar" to profileAvatar(profile))
            if (cookie != null) r["cookie"] = cookieHeader(accountCookies(cookieDictionary(cookie)))
            return r
        }
        fun profileAvatar(p: JSONObject): String {
            val preferred = listOf("medium_avatar_url", "large_avatar_url", "avatar_url", "avatar_medium", "avatar_larger", "avatar_large", "thumb_avatar_url", "avatar_thumb", "url_avatar", "avatar")
            val others = p.keys().asSequence().filter { it.lowercase().contains("avatar") && it !in preferred }.sorted().toList()
            for (k in preferred + others) { val u = imageURL(p.opt(k)); if (u.startsWith("https://") || u.startsWith("http://")) return u }
            return ""
        }

        fun validate(body: JSONObject) {
            for (n in listOf("status_code", "error_code")) if (body.has(n) && number(body.opt(n)) != 0.0) throw QishuiException("汽水音乐请求被拒绝（${number(body.opt(n)).toInt()}），请检查登录状态或稍后重试", number(body.opt(n)).toInt())
            body.optJSONObject("data")?.let { d -> if (d.has("error_code") && number(d.opt("error_code")) != 0.0) throw QishuiException("汽水音乐请求被拒绝（${number(d.opt("error_code")).toInt()}）", number(d.opt("error_code")).toInt()) }
        }

        fun string(v: Any?): String = when (v) { null, JSONObject.NULL -> ""; is String -> v; is Number -> if (v is Double || v is Float) { val d = v.toDouble(); if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString() } else v.toString(); is Boolean -> if (v) "1" else "0"; else -> "" }
        fun number(v: Any?): Double = when (v) { is Number -> v.toDouble(); is String -> v.toDoubleOrNull() ?: 0.0; is Boolean -> if (v) 1.0 else 0.0; else -> 0.0 }
        fun boolean(v: Any?) = string(v).lowercase() in setOf("1", "true")
        fun imageURL(v: Any?): String {
            if (v is String) return v
            if (v is JSONArray) return v.optString(0)
            val o = v as? JSONObject ?: return ""
            val uri = string(o.opt("uri")); val tpl = string(o.opt("template_prefix"))
            if (uri.isNotEmpty() && tpl.isNotEmpty() && !uri.contains("://")) return "https://p3-luna.douyinpic.com/img/$uri~$tpl-resize:960:960.png"
            o.optJSONArray("urls")?.let { a -> (0 until a.length()).map { a.optString(it) }.firstOrNull { it.isNotEmpty() }?.let { f ->
                return if (uri.isEmpty() || f.contains(uri) || !f.endsWith("/")) f else f + uri } }
            return string(o.opt("url") ?: o.opt("uri"))
        }
        fun artistName(a: JSONObject) = string(a.opt("name") ?: a.opt("simple_display_name") ?: a.optJSONObject("user_info")?.opt("nickname"))
        fun trackEntity(res: JSONObject): JSONObject? {
            val e = res.optJSONObject("entity") ?: res
            return e.optJSONObject("track_wrapper")?.optJSONObject("track") ?: e.optJSONObject("track")
        }
        fun track(body: JSONObject): JSONObject {
            val seo = body.optJSONObject("seo_track")
            return listOfNotNull(body.optJSONObject("track"), body.optJSONObject("track_info"), seo?.optJSONObject("track")).firstOrNull { it.length() > 0 } ?: JSONObject()
        }
        private val MEDIA_HOSTS = listOf("douyin.com", "qishui.com", "douyinvod.com", "bytedance.com", "bytedance.net", "bytecdn.cn", "bytecdntp.com", "snssdk.com", "byted.org", "bytevcloud.com")
        fun mediaURL(address: String): String? {
            val u = runCatching { java.net.URI(address) }.getOrNull() ?: return null
            val host = u.host?.lowercase() ?: return null
            if (u.scheme != "https" || u.userInfo != null || MEDIA_HOSTS.none { host == it || host.endsWith(".$it") }) return null
            return address
        }

        fun keywordTexts(value: Any?, excluded: String): List<String> {
            val keys = listOf("suggestion", "word", "query", "sug", "text", "keyword", "content", "display_text", "show_word", "title")
            val seen = HashSet<String>(); val out = ArrayList<String>()
            fun add(raw: String) { val t = raw.trim(); if (t.isNotEmpty() && t != excluded && t.length <= 40 && seen.add(t)) out += t }
            fun walk(v: Any?, depth: Int) {
                if (depth >= 6 || v == null) return
                when (v) {
                    is String -> add(v)
                    is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), depth + 1)
                    is JSONObject -> {
                        val t = keys.firstNotNullOfOrNull { k -> (v.opt(k) as? String)?.takeIf { it.isNotEmpty() } }
                        if (t != null) { add(t); return }
                        for (k in v.keys().asSequence().sorted()) {
                            val c = v.opt(k)
                            if (c is JSONArray || (c is JSONObject && k !in setOf("status_info", "log_pb", "extra"))) walk(c, depth + 1)
                        }
                    }
                }
            }
            walk(value, 0)
            return out
        }

        /** 汽水歌词是 KRC 式：`[行起点,时长]<字偏移,字时长,0>字…`，字偏移相对行起点（iOS parseKRC）。 */
        fun parseKrc(text: String): List<LyricLine> {
            val head = Regex("""^\[(\d+),(\d+)]""")
            val word = Regex("""<(\d+),(\d+),\d+>(.*?)(?=<\d+,\d+,\d+>|$)""")
            val out = ArrayList<LyricLine>()
            for (raw in text.lines()) {
                val line = raw.trim().replace("\uFEFF", "")
                val h = head.find(line) ?: continue
                val start = h.groupValues[1].toLong()
                val words = word.findAll(line).map { LyricWord(it.groupValues[3], start + it.groupValues[1].toLong(), it.groupValues[2].toLong()) }.toList()
                if (words.isEmpty()) continue
                val plain = words.joinToString("") { it.text }.trim()
                if (plain.isNotEmpty()) out += LyricLine(start, plain, words.filter { it.text.isNotEmpty() })
            }
            return out.sortedBy { it.startMs }
        }

        fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

        /** 参数按键名排序拼 URL（iOS URLComponents 同序）。 */
        fun buildUrl(base: String, query: Map<String, String>): HttpUrl {
            val b = base.toHttpUrl().newBuilder()
            query.entries.sortedBy { it.key }.forEach { b.addQueryParameter(it.key, it.value) }
            return b.build()
        }

        /** iOS JSONSerialization [.sortedKeys, .withoutEscapingSlashes]：键排序、斜杠不转义。 */
        fun sortedJson(v: Any?): String = when (v) {
            is JSONObject -> v.keys().asSequence().sorted().joinToString(",", "{", "}") { JSONObject.quote(it).replace("\\/", "/") + ":" + sortedJson(v.opt(it)) }
            is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { sortedJson(v.opt(it)) }
            is String -> JSONObject.quote(v).replace("\\/", "/")
            null, JSONObject.NULL -> "null"
            else -> v.toString()
        }
    }
}

internal inline fun JSONArray?.forEachObj(f: (JSONObject) -> Unit) { if (this == null) return; for (i in 0 until length()) optJSONObject(i)?.let(f) }
internal inline fun <T> JSONArray?.mapObj(f: (JSONObject) -> T): List<T> { if (this == null) return emptyList(); val o = ArrayList<T>(); for (i in 0 until length()) optJSONObject(i)?.let { o += f(it) }; return o }
