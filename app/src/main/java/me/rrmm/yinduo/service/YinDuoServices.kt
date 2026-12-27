package me.rrmm.yinduo.service

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rrmm.yinduo.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// 音多自家服务（iOS YinDuoServices.swift）：版本更新 / 通知 / 打开链接。关于页的分组内容在 AboutContent.kt。
// 请求只带版本号 UA，不带任何账号信息。

object YinDuoRemote {
    /** 更新清单，挂在 GitHub 最新发行页上（附件直链，不占接口次数）：{version, versionCode, url, sha256, size, notes}。 */
    const val UPDATE = "https://github.com/81199000/YinDuo-Android/releases/latest/download/latest.json"
    const val NOTICES = "https://dl.oneduo.app/oneduo/notices.json"
    val UA = "YinDuo-Android/${BuildConfig.VERSION_NAME}"

    /** 200 才返回正文，其余（断网、404……）一律 null。 */
    suspend fun get(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val h = URL(url).openConnection() as HttpURLConnection
            try {
                h.connectTimeout = 8_000; h.readTimeout = 12_000
                h.setRequestProperty("User-Agent", UA); h.setRequestProperty("Cache-Control", "no-cache")
                if (h.responseCode == 200) h.inputStream.use { it.readBytes().decodeToString() } else null
            } finally { h.disconnect() }
        }.getOrNull()
    }
}

object YinDuoAbout {
    const val SITE = "https://oneduo.app"

    private fun view(c: Context, url: String): Boolean = try {
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: ActivityNotFoundException) { false }

    /** 关于页的一行：官网配了抖音卡就拉起抖音主页（没装开网页版），其余打开链接。 */
    fun openItem(c: Context, i: AboutItem) {
        if (i.kind != "douyin") return open(c, i.url)
        if (i.uid.isNotEmpty() && view(c, "snssdk1128://user/profile/${i.uid}")) return
        if (i.secUid.isNotEmpty()) view(c, "https://www.douyin.com/user/${i.secUid}")
    }

    /** 通知 / 关于里的链接：只放行网页和抖音；抖音拉不起就开官网。 */
    fun open(c: Context, url: String) {
        when (Uri.parse(url).scheme?.lowercase()) {
            "http", "https" -> view(c, url)
            "snssdk1128" -> if (!view(c, url)) view(c, SITE)
        }
    }
}

/** 版本比较和通知筛选的纯规则，ServiceRulesTest 直接测。 */
object ServiceRules {
    const val IOS_APP = "yinduo"
    const val ANDROID_APP = "yinduo-android"

    /** 1.2.10 > 1.2.9：按段比数字。 */
    fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /** "<0.11.0" / "<=…" / ">=…" / ">…" / "=…"，空格隔开 = 同时满足；空 = 不限。 */
    fun matches(rule: String?, version: String): Boolean {
        for (part in rule.orEmpty().split(' ').filter { it.isNotBlank() }) {
            val op = listOf("<=", ">=", "<", ">", "=").firstOrNull { part.startsWith(it) } ?: continue
            val v = part.removePrefix(op)
            val gt = newer(version, v); val lt = newer(v, version); val eq = !gt && !lt
            if (!when (op) { "<=" -> lt || eq; ">=" -> gt || eq; "<" -> lt; ">" -> gt; else -> eq }) return false
        }
        return true
    }

    /** 发给音多（或全部 App）的都收。只写了 iOS 版本条件的是给 iOS 某些版本看的，两端版本号不通用，安卓不收。 */
    fun applies(n: Notice, version: String): Boolean {
        if (n.apps.isNotEmpty() && IOS_APP !in n.apps && ANDROID_APP !in n.apps) return false
        if (ANDROID_APP !in n.versions && IOS_APP in n.versions) return false
        return matches(n.versions[ANDROID_APP], version)
    }

    fun parseNotices(text: String): List<Notice> {
        val a = runCatching { JSONObject(text).getJSONArray("notices") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i -> runCatching { Notice.of(a.getJSONObject(i)) }.getOrNull() }
    }

    fun parseRelease(text: String): Release? = runCatching {
        val o = JSONObject(text)
        Release(o.optString("versionName").ifEmpty { o.getString("version") }, o.getInt("versionCode"), o.getString("url"), o.optString("notes"),
            o.optString("sha256").lowercase(), o.optLong("size"))
    }.getOrNull()?.takeIf { it.version.firstOrNull()?.isDigit() == true && it.url.startsWith("https://") }
}

class Release(val version: String, val code: Int, val url: String, val notes: String, val sha256: String = "", val size: Long = 0)

data class Notice(
    val id: String, val title: String, val body: String, val date: String?, val url: String?, val action: String?,
    val popup: Boolean, val apps: List<String>, val versions: Map<String, String>,
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("body", body).put("date", date).put("url", url)
        .put("action", action).put("popup", popup).put("apps", JSONArray(apps)).put("versions", JSONObject(versions))

    companion object {
        private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifEmpty { null }
        fun of(o: JSONObject): Notice {
            val apps = o.optJSONArray("apps"); val vs = o.optJSONObject("versions")
            return Notice(o.getString("id"), o.getString("title"), o.getString("body"), o.str("date"), o.str("url"), o.str("action"),
                o.optBoolean("popup", true), (0 until (apps?.length() ?: 0)).map { apps!!.getString(it) },
                vs?.keys()?.asSequence()?.associateWith { vs.getString(it) } ?: emptyMap())
        }
    }
}

object YinDuoUpdate {
    var latest by mutableStateOf<Release?>(null); private set
    var checking by mutableStateOf(false); private set
    var checked by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    val hasUpdate: Boolean get() = (latest?.code ?: 0) > BuildConfig.VERSION_CODE

    suspend fun check() {
        if (checking) return
        checking = true; failed = false
        try {
            val r = YinDuoRemote.get(YinDuoRemote.UPDATE)?.let { ServiceRules.parseRelease(it) }
            if (r == null) failed = true else latest = r
            Log.i("YinDuo", "更新 线上=${r?.version ?: "查不到"} 本机=${BuildConfig.VERSION_NAME}")
        } finally { checking = false; checked = true }
    }

    val status: String get() = when {
        checking -> "正在检查…"
        hasUpdate -> "发现新版 ${latest?.version}"
        failed -> "暂时查不到，稍后再试"
        checked -> "已是最新版本"
        else -> "启动时自动检查"
    }
}

object YinDuoNotices {
    var items by mutableStateOf<List<Notice>>(emptyList()); private set
    var popup by mutableStateOf<Notice?>(null)
    private var read by mutableStateOf<Set<String>>(emptySet())
    private lateinit var app: Context
    private val sp get() = app.getSharedPreferences("yd_services", Context.MODE_PRIVATE)

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        read = ids("yinduoNoticeRead").toSet()
        items = ServiceRules.parseNotices(sp.getString("yinduoNoticeCache", "").orEmpty())
    }

    private fun ids(k: String) = sp.getString(k, "").orEmpty().split(',').filter { it.isNotEmpty() }
    private fun save(k: String, v: List<String>) = sp.edit().putString(k, v.distinct().takeLast(200).joinToString(",")).apply()

    val unread: Int get() = items.count { it.id !in read }
    fun isRead(n: Notice) = n.id in read
    fun markRead(n: Notice) = mark(listOf(n.id))
    fun markAllRead() = mark(items.map { it.id })
    private fun mark(new: List<String>) { save("yinduoNoticeRead", ids("yinduoNoticeRead") + new); read = read + new }

    /** 拉通知；没弹过、没读过的最新一条弹一次。 */
    suspend fun refresh() {
        val text = YinDuoRemote.get(YinDuoRemote.NOTICES) ?: return
        items = ServiceRules.parseNotices(text).filter { ServiceRules.applies(it, BuildConfig.VERSION_NAME) }
        sp.edit().putString("yinduoNoticeCache", JSONObject().put("notices", JSONArray(items.map { it.json() })).toString()).apply()
        val shown = ids("yinduoNoticeShown")
        Log.i("YinDuo", "通知 ${items.size} 条 未读 $unread")
        if (popup == null) items.firstOrNull { it.popup && it.id !in shown && it.id !in read }?.let {
            save("yinduoNoticeShown", shown + it.id); popup = it
        }
    }
}

/** 启动 / 回前台（隔 30 分钟以上）各查一次。 */
object YinDuoServices {
    private var lastRun = 0L
    suspend fun run(c: Context) {
        YinDuoNotices.init(c)
        val now = SystemClock.elapsedRealtime()
        if (lastRun != 0L && now - lastRun < 30 * 60_000) return
        lastRun = now
        YinDuoUpdate.check(); YinDuoNotices.refresh()
    }
}
