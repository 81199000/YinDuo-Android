package me.rrmm.yinduo.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import me.rrmm.yinduo.qishui.QishuiStream
import me.rrmm.yinduo.qishui.QishuiStreams
import java.io.IOException

/**
 * 汽水加密歌「边下边解边放」的播放数据源（iOS StreamingAudio + EffectPlayer.availableFrames）。
 * qishui-stream://<token> 走 [QishuiStream]：只读已经解好的那段，没写到的地方等着；
 * 别的地址（网络流 / 已下载的 file://）原样交给 DefaultDataSource（带播放缓存）。
 */
@UnstableApi
class StreamSource(private val base: DataSource) : DataSource {
    private var delegate: DataSource? = null
    private var stream: QishuiStream? = null
    private var position = 0L
    private var remaining = 0L
    private var uri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) = base.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        close()
        uri = dataSpec.uri
        val token = QishuiStreams.tokenOf(dataSpec.uri)
        if (token == null) {
            delegate = base
            return base.open(dataSpec)
        }
        val s = QishuiStreams.get(token) ?: throw IOException("汽水流不见了 ${dataSpec.uri}")
        val total = s.totalBytes().toLong()
        if (total <= 0) throw IOException("汽水流还没开始 ${dataSpec.uri}")
        val rest = (total - dataSpec.position).coerceAtLeast(0)
        val wanted = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(rest, dataSpec.length) else rest
        if (wanted <= 0) throw IOException("汽水流位置超出范围 ${dataSpec.position}/$total")
        s.attach()
        stream = s
        position = dataSpec.position
        remaining = wanted
        return wanted
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val s = stream
        if (s == null) {
            val d = delegate ?: throw IOException("StreamSource 没打开")
            return d.read(buffer, offset, length)
        }
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val n = s.readAt(position.toInt(), buffer, offset, want)
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        stream?.detach()
        stream = null
        delegate?.let { runCatching { it.close() } }
        delegate = null
        uri = null
        remaining = 0
    }
}
