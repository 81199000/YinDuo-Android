package me.rrmm.yinduo.player

import android.content.Context
import android.os.StatFs
import android.util.Log
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 缓存上限 / 清理缓存（照 iOS App/Settings/StorageSettings.swift 的 CacheLimit）。
 * 缓存 = cacheDir：边听边存（Media3 SimpleCache，media/）、汽水解密后的音频（qishui-audio/）、封面、WebView 等。
 * 超上限先删最久没动过的散文件，还超再清边听边存；刚动过（120 秒内）的文件不删，防止删到正在播的。
 */
@UnstableApi
object CacheLimit {
    const val KEY = "cacheLimitMB"
    /** 0 = 不限制 */
    val OPTIONS = listOf(512, 1024, 2048, 5120, 0)
    const val DEFAULT_MB = 1024
    private const val INTERVAL_MS = 300_000L
    private const val BUSY_WINDOW_MS = 120_000L
    private const val MEDIA_DIR = "media"

    private fun sp(c: Context) = c.getSharedPreferences("yd_settings", Context.MODE_PRIVATE)
    fun storedMB(c: Context) = sp(c).getInt(KEY, DEFAULT_MB)
    fun setStoredMB(c: Context, mb: Int) = sp(c).edit().putInt(KEY, mb).apply()
    fun limitBytes(c: Context): Long? = storedMB(c).takeIf { it > 0 }?.let { it.toLong() shl 20 }

    fun title(mb: Int) = when {
        mb == 0 -> "不限制"
        mb % 1024 == 0 -> "${mb / 1024} GB"
        else -> "$mb MB"
    }

    data class Usage(val cache: Long, val downloads: Long, val app: Long, val free: Long?)

    private fun files(dir: File): List<File> = dir.walkTopDown().filter { it.isFile }.toList()
    fun bytes(dir: File): Long = files(dir).sumOf { it.length() }
    fun cacheBytes(c: Context): Long = bytes(c.cacheDir)

    fun usage(c: Context): Usage {
        val apk = runCatching { File(c.applicationInfo.sourceDir).length() }.getOrDefault(0L)
        val free = runCatching { StatFs(c.filesDir.path).availableBytes }.getOrNull()
        // 下载的歌只统计、不清理（iOS CacheLimit.downloadsDir）
        return Usage(cacheBytes(c), files(File(c.filesDir, "YinDuoOffline")).filter { it.name != "index.json" }.sumOf { it.length() }, apk, free)
    }

    /** 边听边存走 SimpleCache 自己的接口清（账和文件一起清），不能直接删目录。 */
    private fun clearMediaCache(c: Context) {
        val cache = MediaCache.get(c)
        for (key in cache.keys.toList()) runCatching { cache.removeResource(key) }
    }

    private fun scattered(c: Context, now: Long): List<File> {
        val media = File(c.cacheDir, MEDIA_DIR).canonicalPath + File.separator
        return files(c.cacheDir).filter { !it.canonicalPath.startsWith(media) && now - it.lastModified() > BUSY_WINDOW_MS }
    }

    /** 全部清掉（刚在写的除外）。 */
    suspend fun clearAll(c: Context) = withContext(Dispatchers.IO) {
        clearMediaCache(c)
        runCatching { coil.Coil.imageLoader(c).diskCache?.clear() }
        val now = System.currentTimeMillis()
        for (f in scattered(c, now)) f.delete()
    }

    private val running = Mutex()

    /** 超上限：先删最久没动过的散文件（汽水解密音频 / 封面 / 临时文件），还超就清边听边存。 */
    suspend fun enforce(c: Context) = withContext(Dispatchers.IO) {
        val limit = limitBytes(c) ?: return@withContext
        if (!running.tryLock()) return@withContext
        try {
            val used = cacheBytes(c)
            if (used <= limit) return@withContext
            var need = used - limit
            for (f in scattered(c, System.currentTimeMillis()).sortedBy { it.lastModified() }) {
                if (need <= 0) break
                val n = f.length()
                if (f.delete()) need -= n
            }
            if (need > 0) clearMediaCache(c)
            Log.i("YinDuo", "缓存上限 ${limit shr 20}MB：清前 ${used shr 20}MB，散文件清完还超 ${maxOf(0, need) shr 20}MB")
        } finally { running.unlock() }
    }

    private var started = false

    /** 启动后 15 秒查一次，之后每 5 分钟查一次。 */
    fun startMonitoring(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            delay(15_000)
            while (true) {
                runCatching { enforce(app) }
                delay(INTERVAL_MS)
            }
        }
    }
}
