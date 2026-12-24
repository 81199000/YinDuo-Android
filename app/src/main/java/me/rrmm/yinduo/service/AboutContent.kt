package me.rrmm.yinduo.service

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

// 关于页各分组（「我们的其他 App」等）从官网拉：https://oneduo.app/about/about.json，和抖多 / 果多同一份。
// 官网改了，下次打开关于页就是新的，不用发版。拉不到用上次存的，再没有用内置的。

data class AboutItem(
    val id: String, val kind: String, val title: String, val subtitle: String, val icon: String, val url: String,
    val uid: String, val secUid: String,
) {
    val usable: Boolean get() = title.isNotEmpty() && when (kind) {
        "douyin" -> uid.isNotEmpty() || secUid.isNotEmpty()
        "app", "link" -> url.startsWith("https://")
        else -> false
    }
    val iconUrl: String? get() = when { icon.isEmpty() -> null; icon.startsWith("https://") -> icon; else -> AboutContent.BASE + icon }
}

data class AboutSection(val id: String, val title: String, val footer: String, val items: List<AboutItem>)

/** 解析和筛选的纯规则，AboutRulesTest 直接测。 */
object AboutRules {
    private fun JSONObject.text(k: String) = if (isNull(k)) "" else optString(k)
    private fun JSONObject.strings(k: String) = optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
    private fun JSONObject.rows(k: String) = optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
    private fun JSONObject.shows(app: String) = strings("only").let { it.isEmpty() || app in it } && app !in strings("hide")

    /** 该给这个 App 看的分组；自己那行、缺字段和不认识的行、空组都去掉。不是合法 JSON 就返回空。 */
    fun parse(text: String, app: String): List<AboutSection> = runCatching {
        JSONObject(text).rows("sections").filter { it.shows(app) }.map { s ->
            AboutSection(s.text("id"), s.text("title"), s.text("footer"), s.rows("items").filter { it.shows(app) && it.text("id") != app }.map { o ->
                AboutItem(o.text("id"), o.text("kind"), o.text("title"), o.text("subtitle"), o.text("icon"), o.text("url"), o.text("uid"), o.text("sec_uid"))
            }.filter { it.usable })
        }.filter { it.items.isNotEmpty() }
    }.getOrDefault(emptyList())
}

object AboutContent {
    const val BASE = "https://oneduo.app/about/"
    private const val APP = "yinduo-android"
    private const val CACHE = "aboutContent"
    private const val FETCHED = "aboutFetchedAt"

    var sections by mutableStateOf(AboutRules.parse(BUILTIN, APP)); private set
    private var loaded = false

    /** 先显示上次存的，再去官网拉；5 分钟内拉过就不重复拉。 */
    suspend fun refresh(c: Context) {
        val sp = c.applicationContext.getSharedPreferences("yd_services", Context.MODE_PRIVATE)
        if (!loaded) {
            loaded = true
            AboutRules.parse(sp.getString(CACHE, "").orEmpty(), APP).ifEmpty { null }?.let { sections = it }
        }
        val now = System.currentTimeMillis()
        if (now - sp.getLong(FETCHED, 0) in 0..300_000L) return
        val text = YinDuoRemote.get(BASE + "about.json") ?: return
        val fresh = AboutRules.parse(text, APP)
        Log.i("YinDuo", "关于页 ${fresh.map { it.id }}")
        // 官网那份写坏了或删空了就不覆盖
        if (fresh.isEmpty()) return
        sections = fresh
        sp.edit().putLong(FETCHED, now).putString(CACHE, text).apply()
    }
}

internal const val BUILTIN = """{"sections":[{"id":"family","title":"我们的其他 App","items":[
{"id":"douduo","kind":"app","title":"抖多 DouDuo","subtitle":"第三方抖音客户端","icon":"douduo.png","url":"https://github.com/81199000/DouDuo"},
{"id":"guoduo","kind":"app","title":"果多 GuoDuo","subtitle":"红果短剧客户端","icon":"guoduo.png","url":"https://github.com/81199000/GuoDuo"},
{"id":"guoduo-tv","kind":"app","title":"果多 TV","subtitle":"安卓电视版","icon":"guoduo.png","url":"https://github.com/81199000/GuoDuo-TV"},
{"id":"oneduo","kind":"app","title":"一键签 OneDuo","subtitle":"电脑一键签名装机","icon":"oneduo.png","url":"https://github.com/81199000/OneDuo"},
{"id":"download","kind":"link","title":"全部下载","subtitle":"oneduo.app","icon":"oneduo.png","url":"https://oneduo.app"}]}]}"""
