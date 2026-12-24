package me.rrmm.yinduo.qishui

import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 汽水「边下边解密」（照 iOS 版的 QishuiStreamDecryptor 移植）：
 * 密文按顺序一段段喂进来，吐出同样长度的明文（偏移一一对应，直接顺序写盘）。
 * 汽水文件是 fast-start（moov 在 mdat 前、不加密）：先攒够 mdat 之前的头，
 * 解析出每个采样的大小 / IV / 子采样，之后每凑齐一个采样就解一个；mdat 之后的尾巴原样吐。
 * moov 在 mdat 后面的文件不支持（抛 [NotStreamable]，调用方退回整首下载）。
 * 不是线程安全的：只在下载那一条线程里顺序用。
 */
class QishuiStreamDecryptor(private val key: ByteArray) {
    /** 文件不是 fast-start（moov 在 mdat 后面），没法边下边解。 */
    class NotStreamable : Exception()

    private var buf = ByteArray(0)
    private var begin = 0   // 还没消化的密文起点（解析完头之后 = 下一个采样的起点）
    private var end = 0     // buf 里有效数据终点

    /** 已消化的密文字节数（= 已吐出的明文字节数）。 */
    var consumed = 0; private set
    var sampleCount = 0; private set
    var samplesDone = 0; private set

    private var parsed = false
    private var sizes = IntArray(0)
    private var ivs = arrayOf<ByteArray>()
    private var subs = arrayOf<IntArray>()
    private var mediaStart = 0

    /** 头已经解析好（可以按采样算进度了）。 */
    val headerReady: Boolean get() = parsed

    /** 已解好的采样比例（0…1）；采样时长固定，等于已可播的时长比例。 */
    val progress: Double get() = if (sampleCount > 0) samplesDone.toDouble() / sampleCount else 0.0

    /**
     * 喂一段密文，返回能吐出的明文（可能是空：头还没收齐，或者还没凑够一个采样）。
     * 输出长度 + 之前吐出的 = [consumed]。
     */
    fun feed(chunk: ByteArray, off: Int = 0, len: Int = chunk.size - off): ByteArray {
        append(chunk, off, len)
        val out = ByteArrayOutputStream(len + 128)
        if (!parsed) {
            val head = parseHeader() ?: return out.toByteArray()
            out.write(head)
        }
        var cipher: Cipher? = null
        var keySpec: SecretKeySpec? = null
        while (samplesDone < sampleCount) {
            val size = sizes[samplesDone]
            if (end - begin < size) break
            if (cipher == null) {
                cipher = Cipher.getInstance("AES/CTR/NoPadding")
                keySpec = SecretKeySpec(key, "AES")
            }
            cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(ivs[samplesDone]))
            val parts = subs[samplesDone]
            if (parts.isEmpty()) {
                out.write(cipher.doFinal(buf, begin, size))
            } else {
                var p = begin
                var i = 0
                while (i < parts.size) {
                    val clear = parts[i]
                    val enc = parts[i + 1]
                    if (clear > 0) out.write(buf, p, clear)
                    p += clear
                    if (enc > 0) out.write(cipher.update(buf, p, enc))
                    p += enc
                    i += 2
                }
                if (p < begin + size) out.write(buf, p, begin + size - p)
            }
            begin += size
            consumed += size
            samplesDone++
        }
        if (samplesDone == sampleCount && begin < end) {   // mdat 之后的尾巴原样
            out.write(buf, begin, end - begin)
            consumed += end - begin
            begin = end
        }
        if (begin == end) { begin = 0; end = 0 } else if (begin >= 1 shl 16) compact()
        return out.toByteArray()
    }

    // ---------------- 缓冲 ----------------

    private fun append(chunk: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        val have = end - begin
        if (end + len > buf.size) {
            val next = ByteArray(maxOf(have + len, buf.size * 2, 64 * 1024))
            System.arraycopy(buf, begin, next, 0, have)
            buf = next
            begin = 0
            end = have
        }
        System.arraycopy(chunk, off, buf, end, len)
        end += len
    }

    private fun compact() {
        val have = end - begin
        if (have > 0) System.arraycopy(buf, begin, buf, 0, have)
        begin = 0
        end = have
    }

    // ---------------- 头 ----------------

    private class Box(val type: String, val start: Int, val payloadStart: Int, val end: Int)

    private fun parseHeader(): ByteArray? {
        var cursor = 0
        var movie: Box? = null
        while (cursor + 8 <= end) {
            var size = readInt(buf, cursor)
            val type = String(buf, cursor + 4, 4, Charsets.US_ASCII)
            var header = 8
            if (size == 1) {
                if (cursor + 16 > end) return null
                size = readLong(buf, cursor + 8).toInt()
                header = 16
            }
            if (type == "mdat") {
                val m = movie ?: throw NotStreamable()
                val start = cursor + header
                if (end < start) return null
                return prepare(m, start, if (size == 0) Int.MAX_VALUE else size - header)
            }
            if (size < header) throw NotStreamable()
            if (type == "moov") {
                if (cursor + size > end) return null
                movie = Box(type, cursor, cursor + header, cursor + size)
            }
            cursor += size
        }
        return null
    }

    /** 头齐了：返回改好原始格式名的明文头（到 mdat 内容起点为止），并把 buf 截到 mdat 内容起点。 */
    private fun prepare(movie: Box, start: Int, mediaSize: Int): ByteArray {
        val bytes = buf.copyOfRange(0, start)
        var table = movie
        for (t in listOf("trak", "mdia", "minf", "stbl")) {
            table = boxes(bytes, table.payloadStart, table.end).firstOrNull { it.type == t }
                ?: throw QishuiAudioException("missing $t")
        }
        val kids = boxes(bytes, table.payloadStart, table.end)
        val movieKids = boxes(bytes, movie.payloadStart, movie.end)
        val sizeBox = kids.firstOrNull { it.type == "stsz" && it.end - it.payloadStart >= 12 }
            ?: throw QishuiAudioException("missing stsz")
        val desc = kids.firstOrNull { it.type == "stsd" && it.end - it.payloadStart >= 8 }
            ?: throw QishuiAudioException("missing stsd")
        val enc = (kids + movieKids).firstOrNull { it.type == "senc" && it.end - it.payloadStart >= 8 }
            ?: throw QishuiAudioException("missing senc")

        val sizeOffset = sizeBox.payloadStart
        val fixedSize = readInt(bytes, sizeOffset + 4)
        val count = readInt(bytes, sizeOffset + 8)
        var info = enc.payloadStart
        val flags = readInt(bytes, info) and 0x00ffffff
        if ((flags and 2.inv()) != 0 || count <= 0 || count > 4_194_304 || count != readInt(bytes, info + 4) ||
            (fixedSize == 0 && count > (sizeBox.end - sizeBox.payloadStart - 12) / 4)
        ) throw QishuiAudioException("invalid senc / stsz")
        info += 8

        val entries = boxes(bytes, desc.payloadStart + 8, desc.end)
        val entry = entries.firstOrNull { it.type == "enca" } ?: throw QishuiAudioException("missing enca")
        if (entry.end - entry.payloadStart < 28) throw QishuiAudioException("invalid enca")
        val entryKids = boxes(bytes, entry.payloadStart + 28, entry.end)
        val protection = (entryKids + kids).firstOrNull { it.type == "sinf" }
        val protKids = protection?.let { boxes(bytes, it.payloadStart, it.end) }.orEmpty()
        val format = (protKids + entryKids).firstOrNull { it.type == "frma" && it.end - it.payloadStart >= 4 }
        val original = if (format != null) bytes.copyOfRange(format.payloadStart, format.payloadStart + 4)
            else "mp4a".toByteArray(Charsets.US_ASCII)
        val scheme = protKids.firstOrNull { it.type == "schi" }
        val tenc = scheme?.let { s -> boxes(bytes, s.payloadStart, s.end).firstOrNull { it.type == "tenc" } }
        val ivLength = if (tenc != null && tenc.end - tenc.payloadStart >= 8)
            bytes[tenc.payloadStart + 7].toInt() and 0xff else 8
        if (ivLength != 8 && ivLength != 16) throw QishuiAudioException("invalid tenc / senc")
        if (count > (enc.end - info) / ivLength) throw QishuiAudioException("invalid senc")

        val sz = IntArray(count)
        val iv = ArrayList<ByteArray>(count)
        val sub = ArrayList<IntArray>(count)
        var total = 0L
        for (i in 0 until count) {
            val s = if (fixedSize > 0) fixedSize else readInt(bytes, sizeOffset + 12 + i * 4)
            if (s <= 0 || ivLength > enc.end - info) throw QishuiAudioException("invalid sample")
            val ivb = ByteArray(16)
            System.arraycopy(bytes, info, ivb, 0, ivLength)
            info += ivLength
            var parts = IntArray(0)
            if (flags and 2 != 0) {
                if (enc.end - info < 2) throw QishuiAudioException("invalid subsample")
                val n = readN(bytes, info, 2)
                info += 2
                if (n > (enc.end - info) / 6) throw QishuiAudioException("invalid subsample")
                val arr = IntArray(n * 2)
                var used = 0
                for (j in 0 until n) {
                    val c = readN(bytes, info, 2)
                    val e = readN(bytes, info + 2, 4)
                    info += 6
                    if (c > s - used || e > s - used - c) throw QishuiAudioException("invalid subsample")
                    used += c + e
                    arr[j * 2] = c
                    arr[j * 2 + 1] = e
                }
                parts = arr
            }
            sz[i] = s
            iv += ivb
            sub += parts
            total += s
        }
        if (info != enc.end) throw QishuiAudioException("sample table mismatch")
        if (mediaSize != Int.MAX_VALUE && total != mediaSize.toLong()) throw QishuiAudioException("sample table mismatch")
        if (total > Int.MAX_VALUE) throw QishuiAudioException("invalid size")

        val head = bytes.copyOf()
        System.arraycopy(original, 0, head, entry.start + 4, 4)

        sizes = sz
        ivs = iv.toTypedArray()
        subs = sub.toTypedArray()
        sampleCount = count
        mediaStart = start
        begin = start
        consumed = start
        parsed = true
        return head
    }

    private fun boxes(bytes: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var cursor = from
        while (cursor < to) {
            if (to - cursor < 8 || out.size >= 8192) throw QishuiAudioException("invalid mp4 box")
            var size = readInt(bytes, cursor)
            var header = 8
            if (size == 1) {
                if (to - cursor < 16) throw QishuiAudioException("invalid mp4 box")
                size = readLong(bytes, cursor + 8).toInt()
                header = 16
            } else if (size == 0) {
                size = to - cursor
            }
            if (size < header || size > to - cursor) throw QishuiAudioException("invalid mp4 box")
            out += Box(String(bytes, cursor + 4, 4, Charsets.US_ASCII), cursor, cursor + header, cursor + size)
            cursor += size
        }
        return out
    }
}

private fun readN(b: ByteArray, i: Int, n: Int): Int {
    var v = 0
    for (k in 0 until n) v = (v shl 8) or (b[i + k].toInt() and 0xff)
    return v
}

private fun readInt(b: ByteArray, i: Int): Int = readN(b, i, 4)

private fun readLong(b: ByteArray, i: Int): Long {
    var v = 0L
    for (k in 0 until 8) v = (v shl 8) or (b[i + k].toLong() and 0xff)
    return v
}
