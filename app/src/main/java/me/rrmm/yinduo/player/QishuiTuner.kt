package me.rrmm.yinduo.player

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.nio.ByteBuffer

/** 汽水音效内核（src/main/cpp/qishuituner，与 iOS Packages/QishuiTuner 同一份 C 代码）。 */
object QishuiTuner {
    val available: Boolean = runCatching { System.loadLibrary("qishuituner") }.isSuccess
    /** 运行时的全局初始化不能两个播放线程同时做。 */
    @Synchronized fun create(): Long = if (available) nNew() else 0L

    @JvmStatic private external fun nNew(): Long
    @JvmStatic external fun nFree(h: Long)
    @JvmStatic external fun nBroken(h: Long): Boolean
    @JvmStatic external fun nReset(h: Long)
    /** json = UTF-8，末尾带 0。返回 0 = 成功。 */
    @JvmStatic external fun nLoad(h: Long, json: ByteArray, rate: Int, channels: Int): Int
    /** buf = 直接内存里的交错 float，原地处理。返回 0 = 成功。 */
    @JvmStatic external fun nProcess(h: Long, buf: ByteBuffer, frames: Int, channels: Int): Int
}

/** 一个汽水音效；json 是汽水下发的原始参数，原样交给内核。 */
data class FxPreset(val key: String, val json: String) {
    val title get() = NAMES[key]?.first ?: key
    val subtitle get() = NAMES[key]?.second ?: ""

    private companion object {
        val NAMES = mapOf(
            "intelligent" to ("智能音效" to "跟随曲风智能适配"), "360_all" to ("360 环绕 Pro" to "多角度超大声场体验"),
            "bass_enhance" to ("超重低音" to "澎湃低音带来更多震撼"), "voice_clean" to ("清澈人声" to "更具穿透力的人声体验"),
            "voice_clean_v2" to ("清澈人声" to "更具穿透力的人声体验"), "stereo_enhance" to ("3D 音效" to "足不出户享受现场"),
            "hifi_live" to ("HIFI 现场" to "亲临最 high 音乐现场"), "vibrant_electronic" to ("动感电音" to "独具一格电子音乐风格"),
            "rock" to ("摇滚音效" to "再现饱含激情音乐节奏"), "vinyl" to ("复古黑胶" to "老唱片的温暖质感"))
    }
}

/** 汽水下发的全部音效（iOS YDEffectCatalog）。 */
data class FxCatalog(val visible: List<FxPreset>, val speaker: String?) {
    companion object {
        private val ORDER = listOf("intelligent", "360_all", "bass_enhance", "voice_clean", "stereo_enhance", "hifi_live", "vibrant_electronic", "rock", "vinyl")

        /** settings v3 的回包 → 音效目录；没有 audio_effect 返回 null。 */
        fun parse(body: JSONObject): FxCatalog? {
            val data = body.optJSONObject("data")
            val settings = data?.optJSONObject("settings") ?: data ?: body
            val raw = settings.optJSONObject("audio_effect") ?: return null
            fun one(key: String) = (raw.opt(key) as? String)?.takeIf { t -> runCatching { JSONObject(t) }.isSuccess }
            val order = settings.optJSONObject("luna_pc_common_server_params")?.optJSONObject("audio_effect")?.optJSONArray("visible")
                ?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } } ?: ORDER
            return FxCatalog(order.mapNotNull { k -> one(k)?.let { FxPreset(k, it) } }, one("speaker"))
        }
    }
}

/**
 * 汽水音效的当前状态，界面和播放服务（同一进程）共用。规则照 iOS SongPlayer.applyEffects：
 * 同一时间只跑一套；选了音效就只跑音效，没选、外放时才跑「外放增强」；智能音效优先用这首歌单独调校的参数。
 */
data class FxUi(val key: String = "", val speakerBoost: Boolean = false, val onSpeaker: Boolean = true,
                val catalog: FxCatalog? = null, val smart: String? = null) {
    val preset: FxPreset? get() = if (key.isEmpty()) null else catalog?.visible?.firstOrNull { it.key == key }
    /** 现在该交给内核的参数；null = 直通原声。 */
    val json: String? get() = when {
        key == "intelligent" && smart != null -> smart
        preset != null -> preset!!.json
        speakerBoost && onSpeaker -> catalog?.speaker
        else -> null
    }
}

object FxState {
    private val _ui = MutableStateFlow(FxUi())
    val ui: StateFlow<FxUi> = _ui
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val sp = sp(ctx)
        _ui.update { it.copy(key = sp.getString("qishuiFX", "") ?: "", speakerBoost = sp.getBoolean("speakerFX", false)) }
        val am = ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun route() { val s = onSpeaker(am); _ui.update { it.copy(onSpeaker = s) } }
        route()
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>) = route()
            override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>) = route()
        }, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    /** 点一个音效；再点一次关掉。 */
    fun select(ctx: Context, key: String) {
        _ui.update { it.copy(key = if (it.key == key) "" else key) }
        sp(ctx).edit().putString("qishuiFX", _ui.value.key).apply()
    }
    fun setSpeaker(ctx: Context, on: Boolean) {
        _ui.update { it.copy(speakerBoost = on) }
        sp(ctx).edit().putBoolean("speakerFX", on).apply()
    }
    fun setCatalog(c: FxCatalog) = _ui.update { it.copy(catalog = c) }
    fun setSmart(json: String?) = _ui.update { it.copy(smart = json) }

    private fun sp(ctx: Context) = ctx.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)
    private fun onSpeaker(am: AudioManager): Boolean {
        val ear = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET)
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in ear }
    }
}

/** 接在均衡器前面的汽水音效（iOS 链路：音效 → 外放增强 → 均衡器），由 [FxSink] 调。没选音效时原样直通。固定 128 帧（约 3ms）延迟。 */
class TunerStage {
    private var rate = 44100
    private var channels = 2
    private var handle = 0L
    private var json: String? = null
    private var stale = true
    private var on = false

    fun configure(sampleRate: Int, ch: Int) {
        if (sampleRate != rate || ch != channels) { rate = sampleRate; channels = ch; stale = true }
    }

    /** 跳转 / 换歌：内核里的尾音要清。 */
    fun flush() { if (handle != 0L) QishuiTuner.nReset(handle) }

    fun release() {
        if (handle != 0L) QishuiTuner.nFree(handle)
        handle = 0L; on = false; stale = true
    }

    private fun reload(next: String?) {
        json = next; stale = false; on = false
        if (next == null) { android.util.Log.i("YinDuo", "汽水音效 关"); return }
        if (channels !in 1..8) return
        if (handle != 0L && QishuiTuner.nBroken(handle)) { QishuiTuner.nFree(handle); handle = 0L }
        if (handle == 0L) handle = QishuiTuner.create()
        if (handle == 0L) return
        val t0 = System.nanoTime()
        val rc = QishuiTuner.nLoad(handle, next.toByteArray() + 0, rate, channels)
        on = rc == 0
        android.util.Log.i("YinDuo", "汽水音效 载入 rc=$rc 采样率=$rate 声道=$channels 参数=${next.length}字 用时=${(System.nanoTime() - t0) / 1000}us")
    }

    /** 这一块要不要处理；false = 原声直通。 */
    fun prepare(): Boolean {
        val want = FxState.ui.value.json
        if (stale || want != json) reload(want)
        return on
    }

    /** 原地处理；失败返回 false，调用方退回原声。 */
    fun process(buf: ByteBuffer, frames: Int): Boolean {
        if (QishuiTuner.nProcess(handle, buf, frames, channels) == 0) return true
        on = false
        android.util.Log.w("YinDuo", "汽水音效 处理失败，退回原声")
        return false
    }
}
