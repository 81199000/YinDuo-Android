package me.rrmm.yinduo.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import me.rrmm.yinduo.pond.PondBeat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PCM 和浮点互转（纯计算，单测直接跑）。都是小端、交错声道。 */
object Pcm {
    fun highRes(encoding: Int) = encoding == C.ENCODING_PCM_24BIT || encoding == C.ENCODING_PCM_32BIT || encoding == C.ENCODING_PCM_FLOAT
    /** 有首尾裁剪信息的（AAC / MP3）要留给 DefaultAudioSink 裁，只能走 16bit。 */
    fun keepFloat(encoding: Int, delay: Int, padding: Int) = highRes(encoding) && delay <= 0 && padding <= 0
    fun bytes(encoding: Int) = when (encoding) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_24BIT -> 3; else -> 4 }

    /** 复用工作缓冲：上一块可能更短，limit 停在小值，必须先放开，不然这一块写到一半就越界。 */
    fun room(buf: ByteBuffer, bytes: Int): ByteBuffer =
        if (buf.capacity() < bytes) ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN) else buf.apply { clear() }

    /** 不动 src 的读写位置。 */
    fun toFloat(src: ByteBuffer, encoding: Int, dst: ByteBuffer, samples: Int) {
        val p = src.position()
        for (i in 0 until samples) dst.putFloat(i * 4, when (encoding) {
            C.ENCODING_PCM_16BIT -> src.getShort(p + i * 2) / 32768f
            C.ENCODING_PCM_24BIT -> { val o = p + i * 3
                ((src.get(o).toInt() and 0xff) or ((src.get(o + 1).toInt() and 0xff) shl 8) or (src.get(o + 2).toInt() shl 16)) / 8388608f }
            C.ENCODING_PCM_32BIT -> (src.getInt(p + i * 4) / 2147483648.0).toFloat()
            else -> src.getFloat(p + i * 4)
        })
    }

    /** 原地把前 samples 个浮点压成 16bit。 */
    fun toShortInPlace(buf: ByteBuffer, samples: Int) {
        for (i in 0 until samples) buf.putShort(i * 2, (buf.getFloat(i * 4) * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
    }
}

/**
 * 包在 DefaultAudioSink 外面的音效链：汽水音效 → 均衡器 → 音轨，顺便给鱼池喂节拍。
 * 高解析（24 / 32bit、浮点）的歌整条链保持浮点送进音轨。DefaultAudioSink 开了浮点输出就会跳过自定义处理器，
 * 所以音效不能挂在它里面。它走浮点时也不裁 AAC / MP3 首尾的空白，所以带裁剪信息的有损歌一律以 16bit 送进去。
 */
@UnstableApi
class FxSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val fx = TunerStage()
    private val eq = EqStage()
    /** 只有当前那首喂鱼池节拍，渐弱中的上一首不喂。 */
    @Volatile var feeds = true
    private var encoding = C.ENCODING_INVALID
    /** 这首歌以浮点送进音轨。 */
    private var high = false
    private var channels = 2
    private var rate = 44100
    private var work: ByteBuffer = ByteBuffer.allocateDirect(0)
    /** 已处理好、音轨还没收完的那一块：下游收不下时会拿同一块再来，不能重复处理。 */
    private var source: ByteBuffer? = null
    private var ready: ByteBuffer? = null

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        encoding = if (inputFormat.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_RAW) inputFormat.pcmEncoding else C.ENCODING_INVALID
        val hi = Pcm.highRes(encoding)
        high = Pcm.keepFloat(encoding, inputFormat.encoderDelay, inputFormat.encoderPadding)
        super.configure(if (hi) inputFormat.buildUpon().setPcmEncoding(if (high) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT).build() else inputFormat, specifiedBufferSize, outputChannels)
        rate = inputFormat.sampleRate; channels = inputFormat.channelCount.coerceAtLeast(1)
        fx.configure(rate, channels); eq.configure(rate, channels)
        android.util.Log.i("YinDuo", "输出 解码=${name(encoding)} 送音轨=${if (high) "浮点" else if (hi) "16bit" else name(encoding)} 采样率=$rate 声道=$channels")
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (encoding != C.ENCODING_PCM_16BIT && !Pcm.highRes(encoding)) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (source !== buffer || ready == null) { ready = render(buffer); source = buffer }
        val out = ready!!
        if (!super.handleBuffer(out, presentationTimeUs, encodedAccessUnitCount)) return false
        buffer.position(buffer.limit())
        source = null; ready = null
        return true
    }

    private fun render(buffer: ByteBuffer): ByteBuffer {
        val tune = fx.prepare(); val equalize = eq.prepare()
        // 不用转换也没有音效：原数据直接过
        if (!tune && !equalize && encoding == (if (high) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT)) { feed(buffer, high); return buffer.duplicate().order(buffer.order()) }
        val samples = buffer.remaining() / Pcm.bytes(encoding)
        work = Pcm.room(work, samples * 4)
        Pcm.toFloat(buffer, encoding, work, samples)
        if (tune && !fx.process(work, samples / channels)) Pcm.toFloat(buffer, encoding, work, samples)
        if (equalize) eq.process(work, samples)
        if (!high) Pcm.toShortInPlace(work, samples)
        work.position(0).limit(samples * if (high) 4 else 2)
        feed(work, high)
        return work
    }

    /** 鱼池节拍：只把样本拷进环，频谱在鱼池帧里算（iOS EffectPlayer 的输出 tap）。 */
    private fun feed(b: ByteBuffer, float: Boolean) { if (feeds && PondBeat.enabled) PondBeat.ring.write(b, channels, rate, float = float) }

    override fun flush() { source = null; ready = null; fx.flush(); super.flush() }
    override fun reset() { source = null; ready = null; fx.release(); super.reset() }
    override fun release() { fx.release(); super.release() }

    private fun name(e: Int) = when (e) { C.ENCODING_PCM_16BIT -> "16bit"; C.ENCODING_PCM_24BIT -> "24bit"; C.ENCODING_PCM_32BIT -> "32bit"; C.ENCODING_PCM_FLOAT -> "浮点"; else -> "直通" }
}
