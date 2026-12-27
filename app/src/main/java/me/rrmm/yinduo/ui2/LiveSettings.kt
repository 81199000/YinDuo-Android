package me.rrmm.yinduo.ui2

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.res.ResourcesCompat
import me.rrmm.yinduo.R

/** 鱼池歌词位置（iOS LyricMode.simple，键 lyricMode2，值同 iOS rawValue）。 */
enum class LyricPlace(val raw: String, val title: String) {
    LID("lid", "顶部"), KARAOKE("karaoke", "中间"), OFF("off", "不显示");
    companion object { fun of(raw: String?) = entries.firstOrNull { it.raw == raw } ?: LID }
}

/** 歌词字体（iOS LyricFonts.picks，键 lyricFont）。苹方是苹果字体，安卓对应两款用系统黑体。 */
enum class LyricFont(val id: String, val title: String) {
    BRUSH("MaShanZheng-Regular", "马善政 · 毛笔"),
    WENKAI("LXGWWenKaiLite-Regular", "霞鹜文楷 · 书卷"),
    XIAOWEI("ZCOOLXiaoWei-Regular", "站酷小薇 · 秀气"),
    SYSTEM("PingFangSC-Regular", "系统黑体 · 常规"),
    LIGHT("PingFangSC-Light", "系统黑体 · 细");

    fun face(c: Context): Typeface = when (this) {
        BRUSH -> ResourcesCompat.getFont(c, R.font.mashanzheng)!!
        WENKAI -> ResourcesCompat.getFont(c, R.font.lxgwwenkai)!!
        XIAOWEI -> ResourcesCompat.getFont(c, R.font.zcoolxiaowei)!!
        SYSTEM -> Typeface.create("sans-serif", Typeface.NORMAL)
        LIGHT -> Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: BRUSH }
}

/** 改了立刻生效的设置（对应 iOS @AppStorage）：盯着 SharedPreferences，变了就刷新读它的界面。 */
object LiveSettings {
    var place by mutableStateOf(LyricPlace.LID); private set
    var font by mutableStateOf(LyricFont.BRUSH); private set
    var trans by mutableStateOf(false); private set
    var cover by mutableStateOf(true); private set
    var saver by mutableStateOf(false); private set
    var sfx by mutableStateOf(true); private set
    var beat by mutableStateOf(true); private set
    /** 鱼池歌词垫不垫水雾（iOS lyricBacking），目前只有电视读，默认不垫。 */
    var mist by mutableStateOf(false); private set
    var theme by mutableStateOf(""); private set
    /** 逗号分隔的鱼；null = 没改过，用池底自带的。 */
    var fish by mutableStateOf<String?>(null); private set
    const val PLACE = "lyricMode2"; const val FONT = "lyricFont"; const val SAVER = "powerSaver"; const val BACKING = "lyricBacking"
    const val SAVER_FPS = 30

    // SharedPreferences 只弱引用监听器，要自己留住
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun start(c: Context) {
        if (listener != null) return
        val app = c.applicationContext; val sp = YDPrefs.sp(app)
        fun read() {
            place = LyricPlace.of(sp.getString(PLACE, null)); font = LyricFont.of(sp.getString(FONT, null))
            trans = sp.getBoolean(YDPrefs.TRANS, false); cover = sp.getBoolean(YDPrefs.COVER, true)
            sfx = sp.getBoolean(me.rrmm.yinduo.pond.PondSfx.KEY, true); beat = sp.getBoolean(me.rrmm.yinduo.pond.PondBeat.KEY, true)
            mist = sp.getString(BACKING, null) == "mist"
            theme = sp.getString(YDPrefs.THEME, null).orEmpty(); fish = sp.getString(YDPrefs.FISH, null)
            saver = saverOn(app)
        }
        read()
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> read() }.also { sp.registerOnSharedPreferenceChangeListener(it) }
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(x: Context, i: android.content.Intent) { saver = saverOn(app) }
        }, android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
    }

    /** 省电：手动打开，或系统省电模式开着（iOS PowerSaver.on）。 */
    fun saverOn(c: Context) = YDPrefs.bool(c, SAVER, false) || c.getSystemService(PowerManager::class.java).isPowerSaveMode
}
