package me.rrmm.yinduo.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.rrmm.yinduo.data.MusicRepository
import me.rrmm.yinduo.data.OfflineRules
import me.rrmm.yinduo.data.OfflineUnavailable
import me.rrmm.yinduo.data.RowState
import me.rrmm.yinduo.lyric.LyricLine
import me.rrmm.yinduo.model.Platform
import me.rrmm.yinduo.model.Quality
import me.rrmm.yinduo.model.Song

/** 播放方式（iOS PlayMode，存储键 playMode，值同 iOS rawValue）。 */
enum class PlayMode(val raw: String, val title: String) {
    REPEAT_ONE("repeatOne", "单曲循环"), SHUFFLE("shuffle", "随机播放"), ORDER("order", "顺序播放");
    companion object { fun of(raw: String?) = entries.firstOrNull { it.raw == raw } ?: ORDER }
}

data class PlayerUi(
    val queue: List<Song> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val lyrics: List<LyricLine> = emptyList(),
    val quality: String? = null,
    val trial: Boolean = false,
    val message: String? = null,
    /** 正在放的汽水推荐流（听歌模式）；放歌单 / 搜索时为空。 */
    val feedScene: me.rrmm.yinduo.qishui.QishuiApi.Scene? = null,
    /** 推荐流第一批还在拉（卡片转圈）。 */
    val feedLoading: Boolean = false,
    val playMode: PlayMode = PlayMode.ORDER,
    /** 正在放的这首是否已收藏（爱心）。 */
    val liked: Boolean = false,
    /** 这组歌的来历（歌单名 / 「待播清单」），待播清单页副标题用。 */
    val sourceName: String = "",
    /** 本次已确认收藏了这首的平台（长按爱心「只在一家收藏」的勾）。 */
    val likedOn: Set<me.rrmm.yinduo.model.Platform> = emptySet(),
    /** 这首在它自己平台上的评论总数（胶囊评论键旁的数字）。 */
    val commentCount: Int = 0,
    /** 副歌起点（进度条上的小白点）；只有汽水的歌有。 */
    val chorusMs: Long? = null,
    /** 实际在用的平台（换源后跟着变）；还没取到流 = null。 */
    val usingPlatform: me.rrmm.yinduo.model.Platform? = null,
    /** 这首是手动指定的来源（换源面板「切换」）。 */
    val manualSource: Boolean = false,
    /** 点爱心后各家的同步状态：syncing / ok / missing / 其他 = 失败原因。 */
    val likeStates: Map<me.rrmm.yinduo.model.Platform, String> = emptyMap(),
    val likeTarget: Boolean? = null,
    /** 放不了时顶上的横幅（标题, 原因）。 */
    val fail: Pair<String, String>? = null,
) {
    val current: Song? get() = queue.getOrNull(index)
}

/**
 * 播放队列在 App 这边管：每首歌开播前才去平台换地址（地址有时效），
 * 换好后只把这一首交给 PlaybackService 的 ExoPlayer。
 * 播完 / 失败自动跳下一首；拿不到地址的歌（版权或会员）直接跳过并提示。
 */
class PlayerController(private val context: Context, private val repo: MusicRepository) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _ui = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = _ui
    /** iOS 默认按 Hi-Res 取（平台给不到自动降档）。 */
    var quality: Quality = Quality.HIRES

    init {
        repo.qishui.setAudioCacheDir(java.io.File(context.cacheDir, "qishui-audio"))
        Downloads.init(context, repo)
        WarmCache.init(context)
        FxState.load(context)
        _ui.value = _ui.value.copy(playMode = PlayMode.of(context.getSharedPreferences("yd_settings", Context.MODE_PRIVATE).getString("playMode", null)))
    }

    private var controller: MediaController? = null
    private var loadJob: Job? = null
    private var skipStreak = 0
    private val streamRetry = StreamRetry()
    /** 上次把新歌交给播放服务的时刻：控制器的状态要晚一拍才跟上。 */
    private var switchedAt = 0L

    private var connecting = false
    private var ticking = false

    /** 每次打开界面都会调；连着就什么都不做，服务停过就重连并把当前这首装回去。 */
    fun connect() {
        platformsChanged()
        if (connecting || controller?.isConnected == true) return
        connecting = true
        // 通知栏 / 锁屏 / 耳机线控的上一首、下一首：播放器里只装着当前这一首，切歌要回到这里的队列来做
        PlaybackService.onSkip = { step -> if (step > 0) next() else previous() }
        PlaybackService.onQuit = { release() }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            connecting = false
            val c = runCatching { future.get() }.getOrElse { android.util.Log.w("YinDuo", "连不上播放服务 ${it.javaClass.simpleName}"); return@addListener }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { _ui.value = _ui.value.copy(playing = isPlaying) }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED && c.currentMediaItem?.mediaId == _ui.value.current?.key) {
                        // 单曲循环：这首放完从头再来（iOS replayCurrent）
                        if (_ui.value.playMode == PlayMode.REPEAT_ONE) { c.seekTo(0); c.play() } else next()
                    }
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    if (c.currentMediaItem?.mediaId != _ui.value.current?.key) return
                    val song = _ui.value.current ?: return
                    val again = streamRetry.allow(song.key, android.os.SystemClock.elapsedRealtime())
                    android.util.Log.i("YinDuo", "断流 ${song.key} ${error.errorCodeName} 位置=${c.currentPosition} ${if (again) "重取接着放" else "重取超限，跳下一首"}")
                    // 地址失效 / 网断了：丢掉备好的地址重新取，接着当前位置放（iOS onStreamFailed）
                    if (again) { prepared.remove(prepKey(song))?.job?.cancel(); load(resumeMs = c.currentPosition.coerceAtLeast(0), keepMeta = true, autoplay = c.playWhenReady) }
                    else { toast("「${song.name}」播放中断，放下一首"); next() }
                }
            })
            val cur = _ui.value.current
            if (cur != null && c.currentMediaItem == null) {
                android.util.Log.i("YinDuo", "重连播放服务，接回 ${cur.key} 位置=${_ui.value.positionMs}")
                load(resumeMs = _ui.value.positionMs, keepMeta = true, autoplay = prefs.getBoolean("autoPlayOnLaunch", true))
            } else if (!c.isPlaying) startIfIdle()
        }, ContextCompat.getMainExecutor(context))
        if (ticking) return
        ticking = true
        scope.launch {
            while (isActive) {
                controller?.let { c ->
                    // 正在换歌（播放器里还是上一首）时不更新进度，也不判断过渡
                    if (c.currentMediaItem?.mediaId != _ui.value.current?.key || android.os.SystemClock.elapsedRealtime() - switchedAt < 250) return@let
                    _ui.value = _ui.value.copy(positionMs = c.currentPosition.coerceAtLeast(0),
                        durationMs = c.duration.takeIf { it > 0 } ?: _ui.value.current?.durationMs ?: 0)
                    crossfadeTick(c)
                    carLyricTick(c)
                    warmTick(c)
                }
                delay(if (fastTick || _ui.value.lyrics.any { it.words.isNotEmpty() }) 50 else 250)
            }
        }
    }

    fun playQueue(all: List<Song>, from: Int, name: String = "") {
        if (all.isEmpty()) return
        // 判死的不进队列；点的那首本身判死就不放，说明原因
        val first = from.coerceIn(0, all.lastIndex)
        val keep = OfflineRules.keepInQueue(all.map { Offline.state(it) }, first)
        if (keep == null) {
            _ui.value = _ui.value.copy(fail = "「${all[first].name}」放不了" to (Offline.state(all[first]).note ?: "没有可用音源"))
            return
        }
        val songs = keep.first.map { all[it] }; val start = keep.second
        skipStreak = 0
        feed = null; feedGen++
        orderBeforeShuffle = null
        var queue = songs; var at = start.coerceIn(0, songs.lastIndex)
        if (_ui.value.playMode == PlayMode.SHUFFLE) {
            // 随机模式下点开新列表：点的那首先放，其余打乱（记下原顺序，切回顺序可还原）
            val rest = songs.toMutableList(); val first = rest.removeAt(at)
            orderBeforeShuffle = rest.map { it.key }
            queue = listOf(first) + rest.shuffled(); at = 0
        }
        _ui.value = _ui.value.copy(queue = queue, index = at, feedScene = null, feedLoading = false, sourceName = name)
        load()
    }

    // ---------------- 播放方式 / 待播清单（iOS SongPlayer.setPlayMode / playNext / removeFromQueue / moveQueue / clearUpcoming） ----------------
    private val prefs = context.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)
    private var orderBeforeShuffle: List<String>? = null

    /** 切播放方式。随机 = 把当前这首后面的打乱；切回顺序 = 还原原来的先后。 */
    fun setPlayMode(m: PlayMode) {
        val s = _ui.value
        if (m == s.playMode) return
        val was = s.playMode
        prefs.edit().putString("playMode", m.raw).apply()
        var queue = s.queue
        if (m == PlayMode.SHUFFLE && s.index in queue.indices && s.index + 1 < queue.size) {
            val rest = queue.drop(s.index + 1)
            orderBeforeShuffle = rest.map { it.key }
            queue = queue.take(s.index + 1) + rest.shuffled()
        } else if (was == PlayMode.SHUFFLE && orderBeforeShuffle != null && s.index in queue.indices && s.index + 1 < queue.size) {
            val order = orderBeforeShuffle!!
            val rank = HashMap<String, Int>().apply { order.forEachIndexed { i, k -> putIfAbsent(k, i) } }
            val rest = queue.drop(s.index + 1).withIndex().sortedBy { rank[it.value.key] ?: (order.size + it.index) }.map { it.value }
            queue = queue.take(s.index + 1) + rest
        }
        if (m != PlayMode.SHUFFLE) orderBeforeShuffle = null
        _ui.value = _ui.value.copy(playMode = m, queue = queue, message = m.title)
        prefetchAhead()
    }

    /** 插到当前这首后面（别处已有就挪过来，队列里不出重复）。返回给用户看的一句话。 */
    fun playNext(song: Song): String {
        val s = _ui.value
        if (s.current?.key == song.key) return "「${song.name}」正在播放"
        val empty = s.queue.isEmpty() || s.index !in s.queue.indices
        val n = PlayQueueEdit.playNext(song, PlayQueueEdit.State(s.queue, s.index)) { it.key }
        _ui.value = s.copy(queue = n.items, index = n.index)
        if (empty) {
            feed = null; feedGen++
            _ui.value = _ui.value.copy(feedScene = null, sourceName = "待播清单")
            load()
            return "开始播放「${song.name}」"
        }
        prefetchAhead()
        return "「${song.name}」下一首播放"
    }

    /** 删一首（正在放的那首不能删）。 */
    fun removeFromQueue(i: Int) {
        val s = _ui.value
        val n = PlayQueueEdit.remove(i, PlayQueueEdit.State(s.queue, s.index)) ?: return
        _ui.value = s.copy(queue = n.items, index = n.index)
        prefetchAhead()
    }

    /** 拖动排序；正在放的那首跟着挪，不打断播放。to 同 SwiftUI onMove 的 toOffset。 */
    fun moveQueue(from: Int, to: Int) {
        val s = _ui.value
        val n = PlayQueueEdit.move(listOf(from), to, PlayQueueEdit.State(s.queue, s.index)) { it.key }
        _ui.value = s.copy(queue = n.items, index = n.index)
        prefetchAhead()
    }

    /** 清空当前这首后面的（推荐流也停，不再自动续）。 */
    fun clearUpcoming() {
        val s = _ui.value
        val n = PlayQueueEdit.clearAfter(PlayQueueEdit.State(s.queue, s.index))
        feed = null; feedGen++
        _ui.value = s.copy(queue = n.items, index = n.index, feedScene = null)
    }

    /** 直接跳到队列里第 i 首。 */
    fun jump(i: Int) {
        val s = _ui.value
        if (i !in s.queue.indices) return
        skipStreak = 0
        _ui.value = s.copy(index = i); load()
    }

    val isFeed: Boolean get() = feed != null

    // ---------------- 收藏（iOS SongPlayer.toggleLike / like(only:)） ----------------
    private var likeJob: Job? = null

    /** 点爱心：先变色，再同步到 platforms 里所有已登录平台；全失败就变回去。 */
    fun toggleLike(platforms: List<me.rrmm.yinduo.model.Platform>) {
        val song = _ui.value.current ?: return
        val target = !_ui.value.liked
        _ui.value = _ui.value.copy(liked = target, likeTarget = target, likeStates = platforms.filter(repo::isLoggedIn).associateWith { "syncing" })
        scope.launch {
            val r = repo.like(song, target, platforms)
            val same = _ui.value.current?.key == song.key
            if (same) _ui.value = _ui.value.copy(likeStates = likeStatesOf(r))
            android.util.Log.i("YinDuo", "收藏 ${song.key} 目标=$target 成功=${r.ok.map { it.tag }} 没有这首=${r.missing.map { it.tag }} 失败=${r.failed.mapKeys { it.key.tag }}")
            if (r.ok.isEmpty()) {
                if (same) _ui.value = _ui.value.copy(liked = !target)
                toast("收藏失败：" + likeNote(r))
            } else {
                // iOS AggPlayback.like：每次都报各家结果；记下哪几家成了（长按菜单打勾用）
                toast(likeNote(r))
                if (same) _ui.value = _ui.value.copy(likedOn = if (target) _ui.value.likedOn + r.ok else _ui.value.likedOn - r.ok.toSet())
            }
        }
    }

    private fun likeStatesOf(r: MusicRepository.LikeSync): Map<me.rrmm.yinduo.model.Platform, String> =
        r.ok.associateWith { "ok" } + r.missing.associateWith { "missing" } + r.failed

    /** 换源面板「重试 / 全部重试」：只重试失败的那几家（iOS AggPlayback.retry）。 */
    fun retryLike(only: List<me.rrmm.yinduo.model.Platform>? = null) {
        val song = _ui.value.current ?: return
        val target = _ui.value.likeTarget ?: return
        val ps = only ?: _ui.value.likeStates.filter { it.value != "ok" && it.value != "missing" && it.value != "syncing" }.keys.toList()
        if (ps.isEmpty()) return
        _ui.value = _ui.value.copy(likeStates = _ui.value.likeStates + ps.associateWith { "syncing" })
        scope.launch {
            val r = repo.like(song, target, ps)
            android.util.Log.i("YinDuo", "收藏重试 ${song.key} ${ps.map { it.tag }} 成功=${r.ok.map { it.tag }} 失败=${r.failed.mapKeys { it.key.tag }}")
            if (_ui.value.current?.key != song.key) return@launch
            _ui.value = _ui.value.copy(likeStates = _ui.value.likeStates + likeStatesOf(r),
                likedOn = if (target) _ui.value.likedOn + r.ok else _ui.value.likedOn - r.ok.toSet())
        }
    }

    // ---------------- 换源（iOS AggPlayback.switchTo / restoreAuto）：接着当前进度重取 ----------------
    fun switchSource(p: me.rrmm.yinduo.model.Platform) { val s = _ui.value.current ?: return; repo.manualSource[s.key] = p; reloadCurrent() }
    fun restoreAuto() { val s = _ui.value.current ?: return; repo.manualSource.remove(s.key); reloadCurrent() }
    fun reloadCurrent() { load(resumeMs = (controller?.currentPosition ?: 0).coerceAtLeast(0), keepMeta = true) }

    // ---------------- 睡眠定时用（iOS fadeGain / songRemaining / pause） ----------------
    var fadeGain: Float = 1f
        set(v) { field = v; applyVolume() }

    // ---------------- 切歌过渡（iOS CrossfadeCore / SongPlayer.crossfadeTick） ----------------
    /** 设置 → 播放 →「切歌过渡」，每次切歌现读。 */
    private val crossfade: CrossfadeChoice get() = CrossfadeChoice.of(prefs.getInt(CrossfadeChoice.KEY, CrossfadeChoice.DEFAULT.raw))
    /** 自然过渡提前起的下一首：这次叠放的秒数，load 用掉就清。 */
    private var naturalSec = 0.0
    private var fastTick = false
    private var preloadKey: String? = null
    private fun applyVolume() { controller?.volume = fadeGain.coerceIn(0f, 1f) }

    /** 快放完时：剩 12 秒先让空着的播放器缓冲下一首，剩 N 秒起下一首，两首叠着过渡。 */
    private fun crossfadeTick(c: MediaController) {
        val dur = c.duration.takeIf { it > 0 }?.div(1000.0) ?: 0.0
        val remaining = dur - c.currentPosition.coerceAtLeast(0) / 1000.0
        fastTick = dur > 0 && remaining < 12
        if (!fastTick || !c.isPlaying) return
        val s = _ui.value
        if (s.playMode == PlayMode.REPEAT_ONE) return
        val next = s.queue.getOrNull(s.index + 1) ?: return
        val ready = isReady(next)
        if (ready && crossfade.naturalSeconds > 0 && preloadKey != prepKey(next)) {
            preloadKey = prepKey(next)
            peek(next)?.let { PlaybackService.instance?.preload(itemOf(next, it)) }
        }
        val sec = CrossfadePlan.naturalStart(remaining, dur, crossfade.naturalSeconds, sleepFading = fadeGain < 0.999f, nextReady = ready) ?: return
        android.util.Log.i("YinDuo", "切歌过渡 自然 ${"%.2f".format(sec)}s 剩=${"%.2f".format(remaining)}s")
        naturalSec = sec
        _ui.value = s.copy(index = s.index + 1); load()
    }

    private fun itemOf(song: Song, got: MusicRepository.Played): MediaItem {
        val meta = MediaMetadata.Builder().setTitle(song.name).setArtist(song.artistText)
            .setAlbumTitle(song.album).setArtworkUri(song.cover?.let(Uri::parse))
            .setExtras(Bundle().apply { putString("key", song.key) }).build()
        return MediaItem.Builder().setUri(got.stream.url).setMediaId(song.key)
            .setCustomCacheKey("${got.song.key}:${got.stream.quality}").setMediaMetadata(meta).build()
    }

    // ---------------- 预取（iOS prefetchAhead / prepare） ----------------
    private class Prepared(val job: kotlinx.coroutines.Deferred<Result<MusicRepository.Played?>>, val at: Long)
    private val prepared = HashMap<String, Prepared>()
    /** 音质、手动换源、自动换平台任何一样变了，之前备好的就不算数。 */
    private fun prepKey(s: Song) = "${s.key}|${quality.value}|${repo.manualSource[s.key]?.tag}|${repo.autoSwitch}|${litOrder().joinToString(",") { it.tag }}"
    /** 播放地址会过期，备好超过 10 分钟的重新取。 */
    private fun fresh(p: Prepared) = android.os.SystemClock.elapsedRealtime() - p.at < 600_000

    private fun prepareSong(s: Song): Prepared {
        val k = prepKey(s)
        prepared[k]?.let { if (fresh(it)) return it else it.job.cancel() }
        return Prepared(scope.async { runCatching { fetch(s) } }, android.os.SystemClock.elapsedRealtime()).also { prepared[k] = it }
    }

    /** 预取已经拿到手的结果；还在取 / 没取到 = null。 */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun peek(s: Song): MusicRepository.Played? =
        prepared[prepKey(s)]?.takeIf { fresh(it) && it.job.isCompleted && !it.job.isCancelled }?.job?.getCompleted()?.getOrNull()
    /** 不用等网络就能换上：本地下载 / 秒开缓存 / 预取好的地址。 */
    private fun isReady(s: Song) = Downloads.localFile(s) != null ||
        repo.manualSource[s.key] == null && WarmCache.has(s, litPlatforms()) || peek(s) != null

    /** 当前这首装上后，先把后面两首的地址取好（省电只取一首）；窗口外的停掉。 */
    private fun prefetchAhead() {
        val s = _ui.value
        val ahead = (1..(if (me.rrmm.yinduo.ui2.LiveSettings.saver) 1 else 2)).mapNotNull { s.queue.getOrNull(s.index + it) }
            .filter { Downloads.localFile(it) == null && !WarmCache.has(it, litPlatforms()) }
        ahead.forEach { n ->
            val job = prepareSong(n).job
            scope.launch { job.join(); if (!job.isCancelled) android.util.Log.i("YinDuo", "预取 ${n.key} ${if (job.await().getOrNull() != null) "已备好" else "没取到"}") }
        }
        val keep = (ahead + listOfNotNull(s.current)).map { prepKey(it) }.toSet()
        prepared.keys.filter { it !in keep }.forEach { prepared.remove(it)?.job?.cancel() }
    }

    /** 去平台取地址；本家退出 / 关掉的直接找别家，并记下「改用 / 判死」。 */
    private suspend fun fetch(s: Song): MusicRepository.Played? {
        val off = Offline.offReason(s.platform); val at = Offline.gen
        try {
            val got = repo.resolve(s, quality, litOrder(), off)
            if (off != null && got != null) Offline.markRerouted(s, got.platform, at)
            return got
        } catch (e: OfflineUnavailable) {
            if (e.settled) Offline.markBlocked(s, e.message.orEmpty(), at)
            throw e
        }
    }

    /** 平台登录 / 退出 / 开关一变（iOS platformsChanged）：灭掉的不再当音源，判死的移出队列，汽水灭了推荐流停。 */
    fun platformsChanged() {
        val lit = litOrder()
        if (!Offline.sync(repo, lit, Platform.entries.filter { repo.isLoggedIn(it) }.toSet())) return
        android.util.Log.i("YinDuo", "平台变化 亮着=${lit.joinToString(",") { it.tag }}")
        repo.manualSource.entries.removeIf { it.value !in lit }
        skipStreak = 0
        val s = _ui.value
        // 正在放的这首本来就借着亮着的别家：直接记「改用」，别显示成「已关闭」
        val cur = s.current; val using = s.usingPlatform
        if (cur != null && using != null && using != cur.platform && using in lit && Offline.offReason(cur.platform) != null)
            Offline.markRerouted(cur, using, Offline.gen)
        if (s.current != null) {
            val (kept, at) = OfflineRules.pruneQueue(s.queue.map { Offline.state(it) }, s.index)
            if (kept.size != s.queue.size) _ui.value = s.copy(queue = kept.map { s.queue[it] }, index = at)
        }
        if (feed != null && Platform.QISHUI !in lit) {
            feed = null; feedGen++; feedJob?.cancel()
            _ui.value = _ui.value.copy(feedScene = null, feedLoading = false)
            toast(Offline.offReason(Platform.QISHUI)?.let { "$it，推荐流已停" } ?: "推荐流已停")
        }
        // 正在取的这首走的是刚灭掉的平台：重新选源
        if (loadJob?.isActive == true && _ui.value.current?.let { Offline.offReason(it.platform) } != null) load()
        prefetchAhead()
    }

    /** 取流：备好的直接用；备的时候失败了就现取一次。 */
    private suspend fun obtain(s: Song): MusicRepository.Played? {
        val p = prepared[prepKey(s)]?.takeIf { fresh(it) }
        val got = p?.job?.let { j -> j.join(); if (j.isCancelled) null else j.await().getOrNull() }
        prepared.remove(prepKey(s))
        return got ?: fetch(s)
    }

    // ---------------- 秒开 / 启动起播（iOS startFusionIfIdle + WarmCache） ----------------
    /** 正在放的网络流：放够 10 秒就把整首存进秒开缓存。本地下载 / 秒开缓存 / 试听片段不记。 */
    private class NetStream(val song: Song, val platform: Platform, val quality: String, val url: String, val cacheKey: String)
    private var netStream: NetStream? = null
    /** 正在放的这份音频（iOS loadedAudioFile）：下载时已经整首在本地就直接存它。试听片段不算。 */
    private var loaded: Pair<String, Downloads.Playing>? = null
    fun loadedAudio(song: Song): Downloads.Playing? = loaded?.takeIf { it.first == song.key && _ui.value.current?.key == song.key }?.second
    private var warmCheckAt = 0L

    /** 已登录且没在设置里关掉的平台。 */
    private fun litPlatforms(): Set<Platform> {
        val off = prefs.getString("music.aggregate.disabledProviders", "")!!.split(',').toSet()
        return Platform.entries.filter { repo.isLoggedIn(it) && it.tag !in off }.toSet()
    }

    /** 借音源时问哪几家、同音质先用谁：设置里开着的平台，按用户排的顺序。 */
    private fun litOrder(): List<Platform> {
        val lit = litPlatforms()
        val all = listOf("qishui", "netease", "qq", "kugou", "bodian")
        val saved = prefs.getString("music.aggregate.providerOrder", "")!!.split(',').filter { it in all }.distinct()
        return (saved + all.filter { it !in saved }).mapNotNull { Platform.fromTag(it) }.filter { it in lit }
    }

    private fun warmTick(c: MediaController) {
        val n = netStream ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - warmCheckAt < 2000 || c.currentPosition < WarmRules.MIN_PLAYED_MS) return
        warmCheckAt = now
        val s = _ui.value
        if (s.current?.key != n.song.key || s.lyrics.isEmpty() && c.currentPosition < 30_000) return
        netStream = null
        scope.launch { WarmCache.remember(context, n.song, n.platform, n.quality, s.lyrics, n.url, n.cacheKey) }
    }

    /** 打开 App：先从秒开缓存起一首，后面接汽水推荐流；推荐拉不到就接剩下的缓存。「打开时自动播放」关 = 装上但不出声。 */
    private fun startIfIdle() {
        if (_ui.value.queue.isNotEmpty()) return
        val auto = prefs.getBoolean("autoPlayOnLaunch", true)
        val lit = litPlatforms()
        val pick = WarmCache.startPick(lit)
        val scene = me.rrmm.yinduo.qishui.QishuiApi.DEFAULT_SCENE.takeIf { Platform.QISHUI in lit }
        android.util.Log.i("YinDuo", "启动起播 ${pick?.key ?: "没有秒开缓存"} 自动播放=$auto 接推荐=${scene != null}")
        feedGen++; val gen = feedGen
        if (pick != null) {
            _ui.value = _ui.value.copy(queue = listOf(pick), index = 0, sourceName = "上次听的")
            load(autoplay = auto)
        }
        feedJob?.cancel()
        feedJob = scope.launch {
            var got = false
            if (scene != null) {
                feed = repo.qishui.feedState(scene)
                _ui.value = _ui.value.copy(feedScene = scene)
                got = extendFeed(gen, replace = pick == null, quiet = true, autoplay = auto)
                if (gen != feedGen) return@launch
                if (!got) { feed = null; _ui.value = _ui.value.copy(feedScene = null) }
            }
            if (!got && pick != null) {
                val have = _ui.value.queue.map { it.key }.toSet()
                val more = WarmCache.startBackup(litPlatforms(), pick.key).filter { it.key !in have }
                android.util.Log.i("YinDuo", "启动起播 推荐没拉到，接缓存 ${more.size} 首")
                if (more.isNotEmpty()) { _ui.value = _ui.value.copy(queue = _ui.value.queue + more); prefetchAhead() }
            }
        }
    }

    // ---------------- 车载蓝牙歌词（iOS NowPlaying.carLyricTick，键 carLyrics） ----------------
    private var carOn = false
    private var carLine = -1
    private var carKey: String? = null

    /** 开着时把正在唱的那句放到系统「歌名」位，歌手位放「歌名 - 歌手」；换句才刷新。只改元数据，不打断播放。 */
    private fun carLyricTick(c: MediaController) {
        val s = _ui.value; val song = s.current ?: return
        val on = prefs.getBoolean("carLyrics", false)
        if (!on && !carOn) return
        val item = c.currentMediaItem ?: return
        if (item.mediaId != song.key) return
        val line = if (on) s.lyrics.indexOfLast { it.startMs <= c.currentPosition + 150 && it.text.isNotBlank() } else -1
        if (on == carOn && line == carLine && carKey == song.key) return
        if (on && carOn && !c.isPlaying) return
        carOn = on; carLine = line; carKey = song.key
        val lit = s.lyrics.getOrNull(line)?.text
        val meta = item.mediaMetadata.buildUpon().setTitle(lit ?: song.name)
            .setArtist(if (lit == null) song.artistText else if (song.artistText.isEmpty()) song.name else "${song.name} - ${song.artistText}").build()
        c.replaceMediaItem(c.currentMediaItemIndex, item.buildUpon().setMediaMetadata(meta).build())
    }

    fun pause() { controller?.pause() }
    /** 这首还剩几秒；没在放 = null。 */
    val songRemaining: Double? get() = controller?.takeIf { it.isPlaying && it.duration > 0 }?.let { (it.duration - it.currentPosition) / 1000.0 }

    /** 长按爱心：只在某一家收藏 / 取消。 */
    fun likeOnly(p: me.rrmm.yinduo.model.Platform, target: Boolean) {
        val song = _ui.value.current ?: return
        scope.launch {
            val r = repo.like(song, target, listOf(p))
            val same = _ui.value.current?.key == song.key
            android.util.Log.i("YinDuo", "只在一家收藏 ${song.key} ${p.tag} 目标=$target 成功=${r.ok.isNotEmpty()} 没有这首=${r.missing.isNotEmpty()} 失败=${r.failed.isNotEmpty()}")
            if (r.ok.isNotEmpty() && same) {
                val on = if (target) _ui.value.likedOn + p else _ui.value.likedOn - p
                _ui.value = _ui.value.copy(likedOn = on, liked = on.isNotEmpty())
            }
            val full = me.rrmm.yinduo.ui2.PlatformBrand.name(p.tag)
            toast(when {
                r.ok.isNotEmpty() -> if (target) "已在${full}收藏" else "已在${full}取消收藏"
                r.missing.isNotEmpty() -> "${full}没有这首"
                else -> "${full}收藏失败：" + (r.failed.values.firstOrNull() ?: "未知原因")
            })
        }
    }

    private fun likeNote(r: MusicRepository.LikeSync): String =
        me.rrmm.yinduo.data.likeSummary(r.liked, r.ok.map { it.tag }, r.missing.map { it.tag }, r.failed.mapKeys { it.key.tag },
            me.rrmm.yinduo.ui2.PlatformBrand::short)

    // ---------------- 汽水推荐流（iOS SongPlayer.playFeed / extendFeed） ----------------
    private var feed: me.rrmm.yinduo.qishui.QishuiApi.FeedState? = null
    private var feedGen = 0
    /** 上一次拉推荐报的错；null = 没报错（可能只是没给歌）。 */
    private var feedError: String? = null
    private var feedJob: Job? = null

    /** 开一条推荐流：先拉一批，播到只剩 3 首时自动续。 */
    fun playFeed(scene: me.rrmm.yinduo.qishui.QishuiApi.Scene) {
        if (!repo.qishui.isLoggedIn) { toast("听歌模式要先登录汽水音乐"); return }
        val s = _ui.value
        if (s.feedScene?.id == scene.id && (s.feedLoading || s.queue.isNotEmpty())) { if (!s.playing) toggle(); return }
        feedGen++; val gen = feedGen
        val oldFeed = feed; val oldScene = s.feedScene.takeIf { !s.feedLoading }
        feed = repo.qishui.feedState(scene)
        feedJob?.cancel()
        _ui.value = s.copy(feedScene = scene, feedLoading = true)
        feedJob = scope.launch {
            val got = extendFeed(gen, replace = true)
            if (gen != feedGen) return@launch
            _ui.value = _ui.value.copy(feedLoading = false)
            if (!got) {
                // 没拉到：还在放原来的队列，状态也退回原来的，别显示成正在听这个模式
                feed = if (oldScene != null) oldFeed else null
                _ui.value = _ui.value.copy(feedScene = oldScene)
                if (feedError == null) toast("汽水没给「${scene.title}」的推荐，换个模式试试")
            }
        }
    }

    /** 拉下一批接到队尾；replace = 新开的流，替换整个队列并从第一首起播。 */
    private suspend fun extendFeed(gen: Int, replace: Boolean = false, quiet: Boolean = false, autoplay: Boolean = true): Boolean {
        feedError = null
        val cursor = feed ?: return false
        if (!cursor.hasMore) return false
        val have = if (replace) emptySet() else _ui.value.queue.filter { it.platform == me.rrmm.yinduo.model.Platform.QISHUI }.map { it.id }.toSet()
        val (songs, next) = try { repo.qishui.nextFeed(cursor, have) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { if (gen == feedGen) feedError = e.message ?: "网络错误"; if (gen == feedGen && !quiet) toast("推荐拉取失败：${e.message}"); return false }
        if (gen != feedGen) return false
        feed = next
        if (songs.isEmpty()) return false
        if (replace) {
            skipStreak = 0
            _ui.value = _ui.value.copy(queue = songs, index = 0); load(autoplay = autoplay)
        } else {
            _ui.value = _ui.value.copy(queue = _ui.value.queue + songs)
        }
        return true
    }

    private fun maybeExtendFeed() {
        val s = _ui.value
        if (feed == null || s.feedScene == null || s.queue.size - s.index > 3 || feedJob?.isActive == true) return
        val gen = feedGen
        feedJob = scope.launch { extendFeed(gen) }
    }

    /** 报错原因说人话：断网 / 超时不把 Java 异常原文甩给用户 */
    private fun friendlyWhy(e: Exception): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException -> "网络连不上"
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "网络超时"
        is javax.net.ssl.SSLException -> "网络不稳定"
        else -> e.message?.takeIf { it.isNotBlank() && it.length <= 60 } ?: "取不到音频"
    }

    // ---------------- 空队列点播放 / 翻专辑架提前续歌（iOS playFusionFromIdle / browseAhead） ----------------
    /** 融合推荐的歌：第 0 批 = 融合日推 + 新歌热播，之后每批一张歌单 / 电台 / 榜单；null = 没有更多批了。界面层接上。 */
    var fusionFill: (suspend (Int) -> List<Song>?)? = null
    private var idleJob: Job? = null
    private var browseJob: Job? = null
    private var browseAt = 0
    private var fillTurn = 0
    private var fillGen = -1
    private var altTurn = 0
    /** 翻专辑架时离队尾不到这么多张就先续一批 */
    private val browseLead = 12

    fun toggle() {
        if (_ui.value.queue.isEmpty()) { playIdle(); return }
        controller?.let { if (it.isPlaying) it.pause() else it.play() }
    }

    /** 队列空着点播放 = 放融合推荐：登了汽水走默认推荐流，只登了别家就放各家日推 + 新歌热播。 */
    private fun playIdle() {
        if (_ui.value.feedLoading || idleJob?.isActive == true) return
        val lit = litPlatforms()
        android.util.Log.i("YinDuo", "空队列点播放 亮着=${lit.joinToString(",") { it.tag }}")
        if (lit.isEmpty()) { toast("请先登录音乐平台"); return }
        toast("正在拉取「融合推荐」…")
        if (Platform.QISHUI in lit) { playFeed(me.rrmm.yinduo.qishui.QishuiApi.DEFAULT_SCENE); return }
        val gen = feedGen
        idleJob = scope.launch {
            val songs = fusionFill?.invoke(0).orEmpty().filter { Offline.state(it).note == null }
            if (gen != feedGen || _ui.value.queue.isNotEmpty()) return@launch   // 等的时候已经放了别的：不抢播
            if (songs.isEmpty()) toast("推荐没拉到，请重试") else playQueue(songs, 0, "融合推荐")
        }
    }

    /** 专辑架翻到第 i 张：离队尾不够 browseLead 张就先续，不等播到最后几首。 */
    fun browseAhead(i: Int) {
        browseAt = i
        if (feed == null || browseJob?.isActive == true || _ui.value.queue.lastIndex - i >= browseLead) return
        val gen = feedGen
        browseJob = scope.launch {
            // 一批可能全是重复的：最多连拉 6 次，够看就停
            repeat(6) {
                feedJob?.join()
                if (gen != feedGen || feed == null || _ui.value.queue.lastIndex - browseAt >= browseLead) return@launch
                val before = _ui.value.queue.size
                val job = scope.launch { extendFeed(gen, quiet = true) }
                feedJob = job; job.join()
                if (gen != feedGen) return@launch
                if (_ui.value.queue.size == before && !padFeed(gen)) return@launch
            }
        }
    }

    /** 这条推荐流给不出新歌了：先垫融合推荐，垫完换「新鲜 / 熟悉」接着拉。用户自己挑的场景不串味，只重开它自己。 */
    private suspend fun padFeed(gen: Int): Boolean {
        val scene = _ui.value.feedScene ?: return false
        val auto = scene.id == me.rrmm.yinduo.qishui.QishuiApi.DEFAULT_SCENE.id
        if (fillGen != gen) { fillGen = gen; fillTurn = 0 }
        while (auto) {
            val batch = fusionFill?.invoke(fillTurn) ?: break
            if (gen != feedGen) return false
            fillTurn++
            val have = _ui.value.queue.mapTo(HashSet()) { me.rrmm.yinduo.ui2.TodayState.songKey(it) }
            val add = batch.filter { Offline.state(it).note == null && have.add(me.rrmm.yinduo.ui2.TodayState.songKey(it)) }.take(browseLead)
            if (add.isEmpty()) continue
            android.util.Log.i("YinDuo", "专辑架续歌 第 $fillTurn 批垫 ${add.size} 首")
            _ui.value = _ui.value.copy(queue = _ui.value.queue + add)
            return true
        }
        val all = if (auto) runCatching { repo.qishui.listeningScenes() }.getOrDefault(emptyList()) else emptyList()
        if (gen != feedGen) return false
        val alts = listOf("fresh", "familiar").mapNotNull { id -> all.firstOrNull { it.id == id } } + scene
        feed = repo.qishui.feedState(alts[altTurn++ % alts.size])
        return true
    }

    fun seekTo(ms: Long) { controller?.seekTo(ms) }

    fun next() {
        val s = _ui.value
        if (s.queue.isEmpty()) return
        // 推荐流放到队尾：先续一批再往下，不绕回第一首
        if (s.feedScene != null && s.index >= s.queue.lastIndex) {
            val gen = feedGen
            feedJob?.cancel()
            feedJob = scope.launch { extendFeed(gen); if (gen == feedGen && _ui.value.index < _ui.value.queue.lastIndex) { _ui.value = _ui.value.copy(index = _ui.value.index + 1); load() } }
            return
        }
        _ui.value = s.copy(index = (s.index + 1) % s.queue.size); load()
    }

    /** iOS previousSong(strict:)：第一首、或（非 strict 且已放超过 5 秒）回到开头；否则上一首。播放键下滑是 strict。 */
    fun previous(strict: Boolean = false) {
        val s = _ui.value
        if (s.queue.isEmpty()) return
        if (s.index <= 0 || (!strict && (controller?.currentPosition ?: 0) > 5000)) { seekTo(0); controller?.play(); return }
        skipStreak = 0
        _ui.value = s.copy(index = s.index - 1); load()
    }

    fun consumeMessage() { _ui.value = _ui.value.copy(message = null) }
    private fun toast(msg: String) { _ui.value = _ui.value.copy(message = msg) }

    private var fxJob: Job? = null
    private var catalogJob: Job? = null

    /** 音效目录对所有平台的歌都生效，拉一次就够；按曲智能音效只有汽水的歌有。汽水没登录 / 关着不拉（iOS 同规则）。 */
    private fun loadEffects(song: Song?) {
        fxJob?.cancel(); FxState.setSmart(null)
        if (!QishuiTuner.available || Platform.QISHUI !in litPlatforms()) return
        if (FxState.ui.value.catalog == null && catalogJob?.isActive != true) catalogJob = scope.launch {
            val c = try { repo.qishui.effectCatalog() } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("YinDuo", "汽水音效 目录没拿到 ${e.javaClass.simpleName} ${e.message}"); null }
            android.util.Log.i("YinDuo", "汽水音效 目录 ${c?.visible?.joinToString(",") { it.key }} 外放=${c?.speaker != null}")
            if (c != null) FxState.setCatalog(c)
        }
        if (song?.platform == Platform.QISHUI) fxJob = scope.launch {
            val fx = try { repo.qishui.intelligentEffect(song.id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            android.util.Log.i("YinDuo", "汽水音效 按曲调校 ${song.key} ${fx?.length ?: "没有"}")
            if (_ui.value.current?.key == song.key) FxState.setSmart(fx)
        }
    }

    private fun load(resumeMs: Long = 0, keepMeta: Boolean = false, autoplay: Boolean = true) {
        val song = _ui.value.current ?: return
        maybeExtendFeed()
        loadJob?.cancel()
        val manual = repo.manualSource[song.key] != null
        val natural = naturalSec; naturalSec = 0.0; preloadKey = null
        val fade = if (keepMeta || resumeMs > 0 || !autoplay) 0.0 else if (natural > 0) natural else crossfade.manualSeconds
        if (!keepMeta && natural <= 0 && !isReady(song)) PlaybackService.instance?.fadeOutForSwitch(fade)
        if (keepMeta) _ui.value = _ui.value.copy(quality = null, trial = false, manualSource = manual, fail = null)
        else {
            _ui.value = _ui.value.copy(lyrics = emptyList(), positionMs = 0, durationMs = song.durationMs, quality = null, trial = false, liked = false,
                likedOn = emptySet(), commentCount = 0, chorusMs = null, usingPlatform = null, manualSource = manual, likeStates = emptyMap(), likeTarget = null, fail = null)
            if (song.platform == Platform.QISHUI) scope.launch {
                val at = try { repo.qishui.chorusStart(song.id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
                android.util.Log.i("YinDuo", "副歌起点 ${song.key} ${at ?: "没有"}")
                if (_ui.value.current?.key == song.key) _ui.value = _ui.value.copy(chorusMs = at)
            }
            loadEffects(song)
            likeJob?.cancel()
            likeJob = scope.launch {
                launch {
                    val n = runCatching { repo.comments(song, song.platform, true, 0).total }.getOrDefault(0)
                    if (_ui.value.current?.key == song.key) _ui.value = _ui.value.copy(commentCount = n)
                }
                val l = repo.isLiked(song)
                if (_ui.value.current?.key == song.key) _ui.value = _ui.value.copy(liked = l, likedOn = if (l) setOf(song.platform) else emptySet())
            }
        }
        loadJob = scope.launch {
            var why: String? = null
            var off = false
            // 已下载的歌：最先用本地文件（iOS PlatformSources.local），断网也能放
            val local = Downloads.localFile(song)?.let { f ->
                val it = Downloads.item(song)
                android.util.Log.i("YinDuo", "取流 ${song.key} 用本地下载 档=${it?.quality} 格式=${it?.format}")
                MusicRepository.Played(me.rrmm.yinduo.model.StreamInfo(android.net.Uri.fromFile(f).toString(), it?.quality ?: "", false),
                    Platform.fromTag(it?.platform ?: "") ?: song.platform, song)
            }
            // 秒开缓存：换音质 / 换源重取（keepMeta）和手动指定来源的不走
            val warm = if (local == null && !keepMeta && !manual) WarmCache.find(song, litPlatforms()) else null
            val warmed = warm?.let { (e, f) ->
                android.util.Log.i("YinDuo", "取流 ${song.key} 用秒开缓存 档=${e.quality} 来源=${e.platform.tag}")
                MusicRepository.Played(me.rrmm.yinduo.model.StreamInfo(Uri.fromFile(f).toString(), e.quality, false), e.platform, song)
            }
            val got = if (local != null) local else if (warmed != null) warmed else try { obtain(song) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                android.util.Log.i("YinDuo", "放不了 ${song.key} 原始原因=${e.javaClass.simpleName}: ${e.message}")
                why = friendlyWhy(e); off = e is OfflineUnavailable; null
            }
            if (got == null) {
                // iOS SongPlayer：横幅说清哪首、为什么；等 1.5 秒再跳，判死的一次跳过，连续放不了到上限就停
                val reason = why ?: "各家都取不到音频"
                val name = "「${song.name}」放不了"
                skipStreak++
                if (off) {
                    _ui.value = _ui.value.copy(fail = name to "$reason，正在查后面几首…")
                    val u = _ui.value
                    Offline.settleAll(u.queue.drop(u.index + 1).take(8))
                    if (_ui.value.current?.key != song.key) return@launch
                }
                val at = _ui.value.index; val q = _ui.value.queue
                val d = OfflineRules.afterFailure(at, q.size, skipStreak) { Offline.state(q[it]) is RowState.Blocked }
                android.util.Log.i("YinDuo", "放不了横幅 $name：$reason 连续=$skipStreak 决定=$d")
                when (d) {
                    is OfflineRules.Skip.Stop -> {
                        _ui.value = _ui.value.copy(fail = "连续 $skipStreak 首放不了，已停下" to reason)
                        skipStreak = 0; controller?.pause()
                    }
                    is OfflineRules.Skip.Next -> {
                        val n = d.index - at - 1
                        _ui.value = _ui.value.copy(fail = name to "$reason，${if (n > 0) "跳过 $n 首同样放不了的，" else ""}放下一首")
                        delay(1500)
                        val i = _ui.value.queue.indexOfFirst { it.key == q[d.index].key }
                        if (_ui.value.current?.key == song.key && i >= 0) { _ui.value = _ui.value.copy(index = i); load() }
                    }
                    is OfflineRules.Skip.End -> if (_ui.value.feedScene != null) {
                        _ui.value = _ui.value.copy(fail = name to "$reason，跳下一首")
                        delay(1500)
                        if (_ui.value.current?.key == song.key) next()
                    } else {
                        _ui.value = _ui.value.copy(fail = name to "$reason。后面没有能放的了")
                        controller?.pause()
                    }
                }
                return@launch
            }
            val stream = got.stream
            skipStreak = 0
            android.util.Log.i("YinDuo", "取流 ${song.key} 要=${quality.value} 得=${stream.quality} 试听=${stream.trial} 来源=${got.platform.tag}${if (manual) "（手动）" else ""}")
            if (stream.trial) toast("《${song.name}》平台只给试听片段，登录会员账号可听完整版")
            _ui.value = _ui.value.copy(quality = stream.quality, trial = stream.trial, usingPlatform = got.platform)
            netStream = if (local == null && warmed == null && !stream.trial && !stream.url.startsWith("file") && !stream.url.startsWith("qishui-stream"))
                NetStream(song, got.platform, stream.quality, stream.url, "${got.song.key}:${stream.quality}") else null
            loaded = if (local != null || stream.trial) null
                else song.key to Downloads.Playing(got.platform, stream.quality, warm?.second?.takeIf { warmed != null }, "${got.song.key}:${stream.quality}")
            val item = itemOf(song, got)
            switchedAt = android.os.SystemClock.elapsedRealtime()
            PlaybackService.instance?.start(item, resumeMs, fade, autoplay)
                ?: controller?.run { setMediaItem(item, resumeMs); prepare(); if (autoplay) play() else pause() }
            prefetchAhead()
            // 汽水的边解密流：只留当前这首和前后预取窗口里的，别的停掉（iOS StreamingAudio.keep）
            val keepUi = _ui.value
            me.rrmm.yinduo.qishui.QishuiStreams.keep((keepUi.index - 1..keepUi.index + 2).mapNotNull { keepUi.queue.getOrNull(it)?.key }.toSet())
            if (keepMeta) return@launch
            val lines = warm?.first?.lyrics?.takeIf { it.isNotEmpty() } ?: runCatching { repo.lyrics(song) }.getOrDefault(emptyList())
            if (_ui.value.current?.key == song.key) _ui.value = _ui.value.copy(lyrics = lines)
        }
    }

    fun release() { controller?.release(); controller = null; me.rrmm.yinduo.qishui.QishuiStreams.clear(); _ui.value = _ui.value.copy(playing = false) }
}
