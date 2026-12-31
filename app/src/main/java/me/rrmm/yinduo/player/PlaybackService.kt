package me.rrmm.yinduo.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import me.rrmm.yinduo.MainActivity

/**
 * 后台播放服务：通知栏媒体卡片、锁屏、耳机线控、蓝牙按键都由 MediaSession 自动接管。
 * 播放地址由 PlayerController 解析好后以 MediaItem 传进来；这里负责播、缓存和切歌过渡。
 * 两个播放器轮流当「当前」（iOS EffectPlayer 的 decks）：切歌时旧的渐弱、新的同时渐入，MediaSession 只对着当前那个。
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    companion object {
        @Volatile var onSkip: ((Int) -> Unit)? = null
        /** 没在放时从最近任务划掉：让 PlayerController 松手，服务才停得下来。 */
        @Volatile var onQuit: (() -> Unit)? = null
        /** 同进程直接调；只在主线程用。 */
        @Volatile var instance: PlaybackService? = null; private set
    }
    private var session: MediaSession? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    /** 睡眠定时的总音量，乘在每个播放器自己的渐变增益上。 */
    private var master = 1f
    private lateinit var decks: List<Deck>
    private lateinit var active: Deck
    private val idle: Deck get() = decks.first { it !== active }

    private inner class Deck {
        lateinit var sink: FxSink
        var bufferFrames = 0
        var gain = 1f; private set
        /** 开始出声时从 0 渐入的秒数。 */
        var pendingIn = 0.0
        /** 正在为切歌渐弱。 */
        var retiring = false
        private var ramp: Runnable? = null
        val player: ExoPlayer = build(this)
        val exposed = Exposed(this)

        fun set(g: Float) { gain = g; apply() }
        fun apply() { player.volume = (master * gain).coerceIn(0f, 1f) }
        fun cancelRamp() { ramp?.let(main::removeCallbacks); ramp = null }

        /** 从当前增益按等功率曲线走到 to。 */
        fun rampTo(to: Float, sec: Double, done: () -> Unit = {}) {
            cancelRamp()
            val from = gain; val t0 = android.os.SystemClock.elapsedRealtime()
            ramp = object : Runnable {
                override fun run() {
                    val p = (android.os.SystemClock.elapsedRealtime() - t0) / (sec * 1000)
                    set(CrossfadeCurve.value(from.toDouble(), to.toDouble(), p).toFloat())
                    if (p < 1) main.postDelayed(this, 10) else { ramp = null; done() }
                }
            }.also { it.run() }
        }

        /** 音频焦点只能由当前这个拿着，两个都拿会互相挤停。 */
        fun focus(on: Boolean) = player.setAudioAttributes(attrs, on)
        fun put(item: MediaItem, at: Long) { player.setMediaItem(item, at); player.prepare() }
        fun holds(item: MediaItem) = player.playerError == null && player.playbackState != Player.STATE_IDLE &&
            player.currentMediaItem?.let { it.mediaId == item.mediaId && it.localConfiguration?.uri == item.localConfiguration?.uri } == true
        fun clear() { cancelRamp(); pendingIn = 0.0; retiring = false; player.pause(); player.stop(); player.clearMediaItems(); set(1f) }
    }

    private fun build(d: Deck): ExoPlayer {
        // 网络流走边听边存；file://（已下载的歌）由 DefaultDataSource 直接读本地，不再拷进播放缓存
        val cached = DefaultDataSource.Factory(this, MediaCache.source(this))
        // 汽水加密歌边下边解边放：qishui-stream:// 由 StreamSource 读正在写的那份，别的地址照旧
        val sources = object : androidx.media3.datasource.DataSource.Factory {
            override fun createDataSource(): androidx.media3.datasource.DataSource = StreamSource(cached.createDataSource())
        }
        // 音频链上接汽水音效和 10 段均衡器（音质 / 音效面板的「均衡器」）
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean):
                androidx.media3.exoplayer.audio.AudioSink = FxSink(androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build()).also { d.sink = it }
        }.setEnableAudioFloatOutput(true)   // 24bit 的歌不降成 16bit
        return ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
            .setAudioAttributes(attrs, false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().apply {
                // 送进音轨到真正出声隔着一整个缓冲，鱼池节拍要按它往后推
                addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                    override fun onAudioTrackInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, c: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
                        d.bufferFrames = c.bufferSize / (Pcm.bytes(c.encoding) * Integer.bitCount(c.channelConfig).coerceAtLeast(1))
                        if (d === active) me.rrmm.yinduo.pond.PondBeat.bufferFrames = d.bufferFrames
                    }
                })
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying && d === active && d.pendingIn > 0) { val sec = d.pendingIn; d.pendingIn = 0.0; d.rampTo(1f, sec) }
                    }
                    override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) {
                        if (d !== active) return
                        stopInterruptionWatch()
                        if (!on && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) watchInterruption()
                        // 暂停：还在渐弱的上一首一起停；渐弱到一半又点播放：渐回来
                        if (!on) idle.let { if (it.player.playWhenReady) it.clear() }
                        else if (d.retiring) { d.retiring = false; d.rampTo(1f, CrossfadeChoice.SHORT_SECONDS) }
                    }
                })
            }
    }

    // 队列在 PlayerController 里，播放器只装当前这一首；系统那边的「上一首 / 下一首」要自己接出去，
    // 不然通知栏、锁屏、蓝牙耳机上的切歌键都是灰的 / 按了没反应。
    private inner class Exposed(d: Deck) : androidx.media3.common.ForwardingPlayer(d.player) {
        private val extra = Player.Commands.Builder().addAll(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).build()
        override fun getAvailableCommands() = super.getAvailableCommands().buildUpon().addAll(extra).build()
        override fun isCommandAvailable(command: Int) = extra.contains(command) || super.isCommandAvailable(command)
        override fun hasNextMediaItem() = true
        override fun hasPreviousMediaItem() = true
        override fun seekToNext() = skip(1)
        override fun seekToNextMediaItem() = skip(1)
        override fun seekToPrevious() = skip(-1)
        override fun seekToPreviousMediaItem() = skip(-1)
        override fun setVolume(volume: Float) { master = volume; decks.forEach { it.apply() } }
        override fun getVolume() = master
        private fun skip(step: Int) { android.util.Log.i("YinDuo", "系统切歌键 ${if (step > 0) "下一首" else "上一首"}"); onSkip?.invoke(step) }
    }

    override fun onCreate() {
        super.onCreate()
        EqState.load(this); FxState.load(this)
        decks = List(2) { Deck() }
        active = decks[0]
        active.focus(true); idle.sink.feeds = false
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, active.exposed).setSessionActivity(open).build()
        instance = this
    }

    // ---------------- 短打断后续播 ----------------
    private var interruptionWatch: Runnable? = null
    private fun stopInterruptionWatch() { interruptionWatch?.let(main::removeCallbacks); interruptionWatch = null }

    private fun watchInterruption() {
        val am = getSystemService(android.media.AudioManager::class.java)
        fun outputs() = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet()
        val rule = ShortInterruption(android.os.SystemClock.elapsedRealtime()); val before = outputs(); val song = active.player.currentMediaItem?.mediaId
        android.util.Log.i("YinDuo", "声音被别的 App 拿走，等它结束")
        interruptionWatch = object : Runnable {
            override fun run() {
                val busy = am.isMusicActive || am.mode != android.media.AudioManager.MODE_NORMAL || am.activeRecordingConfigurations.isNotEmpty()
                when (rule.tick(android.os.SystemClock.elapsedRealtime(), busy)) {
                    ShortInterruption.Next.WAIT -> main.postDelayed(this, ShortInterruption.STEP)
                    ShortInterruption.Next.GIVE_UP -> { interruptionWatch = null; session?.let { onUpdateNotification(it, false) }; android.util.Log.i("YinDuo", "打断超过一分钟，不自动续播") }
                    ShortInterruption.Next.RESUME -> {
                        interruptionWatch = null
                        // 等的时候拔了耳机就不外放
                        val ok = outputs().containsAll(before) && active.player.currentMediaItem?.mediaId == song
                        if (ok) active.player.play() else session?.let { onUpdateNotification(it, false) }
                        android.util.Log.i("YinDuo", "打断结束 续播=$ok 在放=${active.player.playWhenReady}")
                    }
                }
            }
        }.also { main.postDelayed(it, ShortInterruption.STEP) }
    }

    /** 等打断结束的这一分钟留在前台：退下去以后，系统不让后台的 App 再拿声音。 */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) =
        super.onUpdateNotification(session, startInForegroundRequired || interruptionWatch != null)

    // ---------------- 切歌过渡 ----------------

    /** 提前把下一首装进空着的播放器缓冲好，不出声。 */
    fun preload(item: MediaItem) {
        val d = idle
        if (d.player.playWhenReady || d.holds(item)) return
        d.clear(); d.put(item, 0)
    }

    /** 装一首并开始。fade > 0：旧歌在 fade 秒内渐弱、新歌同时渐入；0 = 硬切。 */
    fun start(item: MediaItem, at: Long, fade: Double, autoplay: Boolean) {
        val old = active; val next = idle
        if (fade <= 0 && !next.holds(item)) {
            next.clear(); old.cancelRamp(); old.pendingIn = 0.0; old.retiring = false; old.set(1f)
            old.put(item, at); old.player.playWhenReady = autoplay
            return
        }
        val audible = old.player.isPlaying; val ready = next.holds(item) && !next.player.playWhenReady
        if (ready) { if (at > 0) next.player.seekTo(at) } else { next.clear(); next.put(item, at) }
        active = next
        old.sink.feeds = false; next.sink.feeds = true
        me.rrmm.yinduo.pond.PondBeat.bufferFrames = next.bufferFrames
        old.focus(false); next.focus(true)
        next.pendingIn = if (autoplay) fade else 0.0
        next.set(if (next.pendingIn > 0) 0f else 1f)
        next.player.playWhenReady = autoplay
        session?.player = next.exposed
        if (audible && fade > 0) { old.retiring = true; old.rampTo(0f, fade) { old.clear() } } else old.clear()
        android.util.Log.i("YinDuo", "切歌过渡 ${"%.2f".format(fade)}s 上一首${if (audible) "同时渐弱" else "已停"} 下一首${if (ready) "已缓冲" else "现缓冲"}")
    }

    /** 手动切歌但下一首还没取好：先渐弱再停，不一下掐断。 */
    fun fadeOutForSwitch(sec: Double) {
        val d = active
        if (sec <= 0 || !d.player.isPlaying) { d.player.pause(); return }
        d.pendingIn = 0.0; d.retiring = true
        d.rampTo(0f, sec) { if (d === active && d.retiring) d.player.pause() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) { onQuit?.invoke(); stopSelf() }
    }

    override fun onDestroy() {
        instance = null
        stopInterruptionWatch()
        session?.release(); session = null
        decks.forEach { it.cancelRamp(); it.player.release() }
        super.onDestroy()
    }
}
