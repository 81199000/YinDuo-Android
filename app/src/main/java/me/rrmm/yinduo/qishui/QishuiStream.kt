package me.rrmm.yinduo.qishui

import android.util.Log
import me.rrmm.yinduo.net.Http
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 汽水加密歌「边下边解边放」（照 iOS StreamingAudio）：
 * 按顺序下载密文 → 边解边顺序写进临时文件（明文字节和密文一一对应）→
 * 播放器（player.StreamSource）只读已经写好的那段，攒够约 3 秒就出声，不用等整首下完。
 * 下完把临时文件改名成正式缓存（下次直接整首放）；切走取消时删掉半成品。
 * 同一个 token 只下一次，多处（预热 / 正在放）共用。
 */
class QishuiStream internal constructor(
    val token: String,
    /** 对应的歌（跨平台唯一键，跟 [me.rrmm.yinduo.model.Song.key] 一致）；清理时按它认。 */
    val songKey: String,
    private val url: String,
    reportedSize: Int,
    private val durationMs: Int,
    private val key: ByteArray,
    private val dir: File,
    private val finalFile: File,
    private val pool: java.util.concurrent.Executor,
) {
    companion object {
        private const val MAX_BYTES = 512L * 1024 * 1024
    }

    private val lock = Object()
    private val streamFile = File(dir, ".$token.stream")
    @Volatile private var scheduled = false
    /** 接口报的字节数：只在响应没给 Content-Length 时兜底（实测接口值可能偏小，不能当准）。 */
    private val sizeHint = if (reportedSize in 1..Int.MAX_VALUE && reportedSize.toLong() <= MAX_BYTES) reportedSize else 0

    private var decryptor: QishuiStreamDecryptor? = null
    private var raf: RandomAccessFile? = null
    private var total = 0
    private var written = 0
    private var received = 0
    private var complete = false
    private var failure: Throwable? = null
    private var cancelled = false
    private var readers = 0

    /** 还在被播放器读的个数（数据源 open / close 加减）。 */
    val readerCount: Int get() = synchronized(lock) { readers }

    val dead: Boolean get() = synchronized(lock) { cancelled || failure != null }

    fun totalBytes(): Int = synchronized(lock) { total }
    fun writtenBytes(): Int = synchronized(lock) { written }

    internal fun start() {
        if (scheduled) return
        scheduled = true
        if (streamFile.exists()) streamFile.delete()
        pool.execute {
            try {
                run()
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    // ---------------- 下载 ----------------

    private fun run() {
        var retries = 0
        while (true) {
            if (isCancelled()) return
            try {
                downloadOnce()
                return
            } catch (e: QishuiStreamDecryptor.NotStreamable) {
                fail(e); return
            } catch (e: QishuiAudioException) {
                fail(e); return
            } catch (e: IOException) {
                if (isCancelled()) return
                retries++
                Log.i("YinDuo", "汽水流 断 $songKey 第${retries}次 已收=$received 总=$total ${e.message}")
                if (retries > 4) { fail(e); return }
                try { Thread.sleep(1000L * retries) } catch (i: InterruptedException) { return }
            }
        }
    }

    private fun downloadOnce() {
        val from = synchronized(lock) { received }
        val rb = Request.Builder().url(url).header("User-Agent", QishuiApi.BROWSER_UA)
        if (from > 0) rb.header("Range", "bytes=$from-")
        val client = Http.client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
        client.newCall(rb.build()).execute().use { r ->
            val code = r.code
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            if (code == 200 && from > 0) throw IOException("服务器不从断点接着给")
            val body = r.body ?: throw IOException("没有响应体")
            val len = r.header("Content-Length")?.toLongOrNull() ?: body.contentLength()
            val declared = if (code == 206) {
                r.header("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull()
                    ?: (if (len >= 0) from + len else -1L)
            } else len
            declareTotal(declared)
            val buf = ByteArray(64 * 1024)
            body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (isCancelled()) return
                    feed(buf, n)
                }
            }
        }
        finish()
    }

    private fun declareTotal(contentLength: Long) {
        val v = if (contentLength > 0) contentLength else sizeHint.toLong()
        if (v <= 0) return
        if (v > MAX_BYTES) throw IOException("音频太大 ${v}字节")
        synchronized(lock) {
            if (total == 0) {
                total = v.toInt()
                lock.notifyAll()
            } else if (total.toLong() != v) {
                Log.i("YinDuo", "汽水流 大小对不上 $songKey 之前=$total 现在=$v")
                throw IOException("音频大小对不上 $total / $v")
            }
        }
    }

    private fun feed(chunk: ByteArray, n: Int) {
        synchronized(lock) {
            if (cancelled) return
            val d = decryptor ?: QishuiStreamDecryptor(key).also { decryptor = it }
            val plain = d.feed(chunk, 0, n)
            received += n
            if (plain.isEmpty()) return
            val f = ensureFileLocked()
            f.seek(written.toLong())
            f.write(plain)
            written += plain.size
            lock.notifyAll()
        }
    }

    private fun ensureFileLocked(): RandomAccessFile {
        raf?.let { return it }
        if (!dir.exists()) dir.mkdirs()
        val f = RandomAccessFile(streamFile, "rw")
        f.setLength(0)
        raf = f
        return f
    }

    private fun finish() {
        var ok = false
        synchronized(lock) {
            if (cancelled) return
            var t = total
            if (t <= 0) { t = received; total = received; lock.notifyAll() }
            if (t <= 0 || received != t || written != t) {
                failure = IOException("没下完 写=$written 收=$received 总=$t")
                lock.notifyAll()
            } else {
                complete = true
                runCatching { raf?.fd?.sync() }
                if (finalFile.exists()) finalFile.delete()
                if (!streamFile.renameTo(finalFile)) {
                    streamFile.copyTo(finalFile, overwrite = true)
                    streamFile.delete()
                }
                ok = true
                lock.notifyAll()
            }
        }
        if (ok) Log.i("YinDuo", "汽水流 完成 $songKey ${writtenBytes() / 1024}KB") else fail(failure ?: IOException("没下完"))
    }

    private fun fail(t: Throwable) {
        synchronized(lock) {
            if (failure == null) failure = t
            lock.notifyAll()
        }
        if (t !is QishuiStreamDecryptor.NotStreamable) Log.i("YinDuo", "汽水流 失败 $songKey ${t.message}")
    }

    private fun isCancelled(): Boolean = synchronized(lock) { cancelled }

    // ---------------- 给取流 / 播放器 ----------------

    /** 攒够约 3 秒能放（或已经下完）；照 iOS StreamingAudio.ready，采样进度留 1 秒余量。 */
    private fun readyLocked(): Boolean {
        if (complete) return true
        if (total <= 0) return false
        val d = decryptor ?: return false
        if (!d.headerReady || written <= 0) return false
        if (durationMs > 0) return d.progress * durationMs - 1000.0 >= 3000.0
        return written >= 768 * 1024
    }

    /** 等到能开播；流失败了抛异常（调用方退回整首下载）。可被协程取消。 */
    suspend fun awaitReady() {
        while (true) {
            var state = 0
            var err: Throwable? = null
            synchronized(lock) {
                err = failure
                state = when {
                    failure != null -> 2
                    cancelled -> 3
                    readyLocked() -> 1
                    else -> 0
                }
            }
            when (state) {
                1 -> return
                2 -> throw IOException("汽水流失败：${err?.message}", err)
                3 -> throw IOException("汽水流已取消")
                else -> kotlinx.coroutines.delay(30)
            }
        }
    }

    /** 播放器数据源用：读 position 起的一段；写到哪给到哪，没写到就等着（失败 / 取消抛异常）。到末尾返回 -1。 */
    fun readAt(position: Int, buffer: ByteArray, offset: Int, length: Int): Int {
        synchronized(lock) {
            while (true) {
                failure?.let { throw IOException("汽水流失败：${it.message}", it) }
                if (cancelled) throw IOException("汽水流已取消")
                if (position < written) {
                    val f = raf ?: throw IOException("汽水流文件还没打开")
                    val n = minOf(length, written - position)
                    f.seek(position.toLong())
                    f.readFully(buffer, offset, n)
                    return n
                }
                if (complete) return -1
                lock.wait(200)
            }
        }
    }

    internal fun attach() = synchronized(lock) { readers++ }

    internal fun detach() = synchronized(lock) { if (readers > 0) readers-- }

    /** 没人要了：停止下载、关文件；没下完的半成品删掉，下完的留着当缓存。 */
    fun cancel() {
        synchronized(lock) {
            if (cancelled) return
            cancelled = true
            lock.notifyAll()
            runCatching { raf?.close() }
            raf = null
            if (!complete) streamFile.delete()
        }
    }
}

/** 汽水边下边解的流登记处（iOS StreamingAudio.registry + keep）。 */
object QishuiStreams {
    private val streams = ConcurrentHashMap<String, QishuiStream>()
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "qishui-stream").apply { isDaemon = true } }

    fun uri(token: String) = "qishui-stream://$token"

    fun tokenOf(uri: android.net.Uri): String? = if (uri.scheme == "qishui-stream") uri.authority else null

    fun get(token: String): QishuiStream? = streams[token]

    /** 开一条流（已经有活着的就共用）。 */
    fun start(token: String, songKey: String, url: String, size: Int, durationMs: Int, key: ByteArray, dir: File, finalFile: File): QishuiStream {
        synchronized(this) {
            streams[token]?.let { old ->
                if (!old.dead) return old
                streams.remove(token)
                old.cancel()
            }
            val s = QishuiStream(token, songKey, url, size, durationMs, key, dir, finalFile, pool)
            streams[token] = s
            s.start()
            return s
        }
    }

    /** 只留这些歌的流（当前 + 预取窗口）；别的且没有播放器在读的一律停掉（iOS StreamingAudio.keep）。 */
    fun keep(songKeys: Set<String>) {
        for ((k, s) in streams) {
            if (s.songKey in songKeys) continue
            if (s.readerCount > 0) continue
            if (streams.remove(k, s)) s.cancel()
        }
    }

    /** 不要了：从登记处拿掉并取消。 */
    fun discard(token: String, s: QishuiStream) {
        streams.remove(token, s)
        s.cancel()
    }

    fun clear() {
        for ((k, s) in streams) if (streams.remove(k, s)) s.cancel()
    }
}
