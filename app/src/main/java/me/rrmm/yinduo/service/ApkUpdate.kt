package me.rrmm.yinduo.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 应用内更新：下载 → 核对大小和 SHA-256 → 交给系统安装器。电视没有浏览器，只能走这条。 */
object ApkUpdate {
    /** 正在下载的百分比；null = 没在下载 */
    var percent by mutableStateOf<Int?>(null); private set
    var note by mutableStateOf(""); private set
    private var ready by mutableStateOf<Pair<Int, File>?>(null)

    val status: String get() = when {
        percent != null -> "正在下载 $percent%"
        note.isNotEmpty() -> note
        ready != null -> "已经下好，按确定安装"
        else -> YinDuoUpdate.status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** 离开页面也接着下。 */
    fun start(c: Context) { scope.launch { go(c) } }

    /** 没查过就查，有新版就下，下好了就装。 */
    private suspend fun go(c: Context) {
        if (percent != null || YinDuoUpdate.checking) return
        note = ""
        if (!YinDuoUpdate.hasUpdate) { YinDuoUpdate.check(); if (!YinDuoUpdate.hasUpdate) return }
        val r = YinDuoUpdate.latest ?: return
        val had = ready?.takeIf { it.first == r.code && it.second.isFile }?.second
        val f = had ?: try {
            percent = 0
            withContext(Dispatchers.IO) { download(c.applicationContext, r) }
        } catch (e: IOException) {
            Log.w("YinDuo", "更新 下载失败 ${e.message}"); note = "下载失败，按确定重试"; return
        } finally { percent = null }
        ready = r.code to f
        install(c, f)
    }

    private fun download(app: Context, r: Release): File {
        if (r.sha256.length != 64 || r.size <= 0) throw IOException("清单缺校验值")
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "update-${r.code}.apk")
        dir.listFiles()?.forEach { if (it != out) it.delete() }
        if (out.isFile && out.length() == r.size && digest(out) == r.sha256) return out
        val h = URL(r.url).openConnection() as HttpURLConnection
        try {
            h.connectTimeout = 10_000; h.readTimeout = 20_000
            h.setRequestProperty("User-Agent", YinDuoRemote.UA)
            if (h.responseCode != 200) throw IOException("HTTP ${h.responseCode}")
            var got = 0L
            h.inputStream.use { i -> out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = i.read(buf); if (n <= 0) break
                    o.write(buf, 0, n); got += n
                    val p = (got * 100 / r.size).coerceIn(0, 100).toInt()
                    if (p != percent) percent = p
                }
            } }
        } finally { h.disconnect() }
        if (out.length() != r.size || digest(out) != r.sha256) { out.delete(); throw IOException("校验没通过") }
        return out
    }

    private fun digest(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n <= 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun install(c: Context, f: File) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            note = "请允许音多安装应用，回来再按一次确定"
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
            if (!launch(c, i) && !launch(c, Intent(Settings.ACTION_SETTINGS))) note = "请到系统设置里允许音多安装应用"
            return
        }
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.updates", f)
        val ok = launch(c, Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        Log.i("YinDuo", "更新 调起系统安装 ok=$ok ${f.name}")
        if (!ok) note = "打不开系统安装器"
    }

    private fun launch(c: Context, i: Intent) = runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}
