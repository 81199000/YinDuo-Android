package me.rrmm.yinduo.qishui

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class QishuiAudioException(message: String) : Exception(message)

/**
 * 汽水加密音频（spade_a / play_auth）的解密，照 iOS QishuiAudio.swift 移植：
 * - play_auth 先 base64，再异或还原出 16 字节 AES-128 密钥；
 * - 音频是 CENC 式 MP4：moov 里的 enca 条目 + senc 里的每采样 IV / 子采样表；
 * - 样本数据用 AES-128-CTR（128 位大端计数器）解密，再把 enca 改回原始格式名（fLaC / mp4a）。
 *
 * 只在日志里输出密钥长度 / md5 前 6 位，绝不输出密钥、Cookie 或 sessionid。
 */
object QishuiAudio {
    private val KEY_PREFIX = byteArrayOf(0xfa.toByte(), 0x55)

    fun key(playAuth: String): ByteArray {
        val data = try {
            Base64.getDecoder().decode(playAuth.trim())
        } catch (e: IllegalArgumentException) {
            throw QishuiAudioException("invalid play_auth")
        }
        if (data.size < 3) throw QishuiAudioException("invalid play_auth")
        val padding = ((data[0].toInt() and 0xff) xor (data[1].toInt() and 0xff) xor (data[2].toInt() and 0xff)) - 48
        if (padding < 0 || padding > data.size - 2) throw QishuiAudioException("invalid play_auth")
        val encoded = data.copyOfRange(1, data.size - padding)
        val decoded = ByteArray(encoded.size)
        for (i in encoded.indices) {
            val previous = if (i < 2) KEY_PREFIX[i].toInt() and 0xff else encoded[i - 2].toInt() and 0xff
            var value = ((encoded[i].toInt() and 0xff) xor previous) - Integer.bitCount(i) - 21
            if (value < 0) value += 255
            if (value !in 0..255) throw QishuiAudioException("invalid play_auth")
            decoded[i] = value.toByte()
        }
        if (decoded.isEmpty()) throw QishuiAudioException("invalid play_auth")
        val marker = decoded[0].toInt() and 0xff
        if (marker <= 0 || marker >= 128) throw QishuiAudioException("invalid play_auth")
        val skip = Character.digit(marker.toChar(), 36)
        if (skip < 0 || decoded.size - skip != 33) throw QishuiAudioException("invalid play_auth")
        val hex = String(decoded, 1, 32, Charsets.US_ASCII)
        if (hex.length != 32 || hex.any { Character.digit(it, 16) < 0 }) throw QishuiAudioException("invalid play_auth")
        val key = ByteArray(16)
        for (offset in 0 until 32 step 2) {
            val hi = Character.digit(hex[offset], 16)
            val lo = Character.digit(hex[offset + 1], 16)
            key[offset / 2] = ((hi shl 4) or lo).toByte()
        }
        return key
    }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private interface Access {
        val length: Long
        fun read(offset: Long, count: Int): ByteArray
    }

    private class FileAccess(private val file: RandomAccessFile) : Access {
        override val length: Long = file.length()
        override fun read(offset: Long, count: Int): ByteArray {
            val out = ByteArray(count)
            file.seek(offset)
            file.readFully(out)
            return out
        }
    }

    private data class Box(val type: String, val start: Long, val payloadStart: Long, val end: Long) {
        val payloadLength: Long get() = end - payloadStart
    }

    private fun u64(bytes: ByteArray, offset: Int = 0, count: Int = 4): Long {
        var v = 0L
        for (i in 0 until count) v = (v shl 8) or (bytes[offset + i].toLong() and 0xff)
        return v
    }

    private fun readU64(access: Access, offset: Long, count: Int = 4): Long =
        u64(access.read(offset, count), 0, count)

    private fun ascii(access: Access, offset: Long, count: Int): String =
        String(access.read(offset, count), Charsets.US_ASCII)

    private fun boxes(access: Access, start: Long, end: Long): List<Box> {
        val out = ArrayList<Box>()
        var cursor = start
        while (cursor < end) {
            val remaining = end - cursor
            if (remaining < 8 || out.size >= 8192) throw QishuiAudioException("invalid mp4 box")
            var size = readU64(access, cursor)
            var header = 8L
            if (size == 1L) {
                if (remaining < 16) throw QishuiAudioException("invalid mp4 box")
                size = readU64(access, cursor + 8, 8)
                header = 16
            } else if (size == 0L) {
                size = remaining
            }
            if (size < header || size > remaining) throw QishuiAudioException("invalid mp4 box")
            val boxEnd = cursor + size
            val type = ascii(access, cursor + 4, 4)
            out += Box(type, cursor, cursor + header, boxEnd)
            cursor = boxEnd
        }
        return out
    }

    private fun findTopLevel(access: Access): Pair<Box, Box> {
        var cursor = 0L
        var movie: Box? = null
        var media: Box? = null
        while (cursor < access.length) {
            val remaining = access.length - cursor
            if (remaining < 8) throw QishuiAudioException("invalid mp4")
            var size = readU64(access, cursor)
            var header = 8L
            if (size == 1L) {
                if (remaining < 16) throw QishuiAudioException("invalid mp4")
                size = readU64(access, cursor + 8, 8)
                header = 16
            } else if (size == 0L) {
                size = remaining
            }
            if (size < header || size > remaining) throw QishuiAudioException("invalid mp4")
            val end = cursor + size
            val type = ascii(access, cursor + 4, 4)
            if (type == "moov" && movie == null) movie = Box(type, cursor, cursor + header, end)
            if (type == "mdat" && media == null) media = Box(type, cursor, cursor + header, end)
            cursor = end
        }
        return (movie ?: throw QishuiAudioException("missing moov")) to
            (media ?: throw QishuiAudioException("missing mdat"))
    }

    private fun sampleTable(access: Access, movie: Box): Box {
        var current = movie
        for (type in listOf("trak", "mdia", "minf", "stbl")) {
            val next = boxes(access, current.payloadStart, current.end).firstOrNull { it.type == type }
                ?: throw QishuiAudioException("missing $type")
            current = next
        }
        return current
    }

    /**
     * 把 [source]（汽水加密 m4a/mp4）解密到 [destination]，成功后原子替换目标文件。
     * 解密/校验失败时删除临时文件，不留半成品。
     */
    fun decryptFile(source: File, destination: File, key: ByteArray) {
        if (key.size != 16) throw QishuiAudioException("invalid key")
        RandomAccessFile(source, "r").use { raf ->
            val access = FileAccess(raf)
            if (access.length <= 0 || access.length > Int.MAX_VALUE) throw QishuiAudioException("invalid file size")
            val (movie, media) = findTopLevel(access)
            val table = sampleTable(access, movie)
            val children = boxes(access, table.payloadStart, table.end)
            val movieChildren = boxes(access, movie.payloadStart, movie.end)
            val sizes = children.firstOrNull { it.type == "stsz" } ?: throw QishuiAudioException("missing stsz")
            if (sizes.payloadLength < 12) throw QishuiAudioException("invalid stsz")
            val description = children.firstOrNull { it.type == "stsd" } ?: throw QishuiAudioException("missing stsd")
            if (description.payloadLength < 8) throw QishuiAudioException("invalid stsd")
            val encryption = (children + movieChildren).firstOrNull { it.type == "senc" } ?: throw QishuiAudioException("missing senc")
            if (encryption.payloadLength < 8) throw QishuiAudioException("invalid senc")

            val sizeOffset = sizes.payloadStart
            val fixedSize = readU64(access, sizeOffset + 4).toInt()
            val sampleCount = readU64(access, sizeOffset + 8)
            val encryptionPayloadStart = encryption.payloadStart
            val flags = readU64(access, encryptionPayloadStart) and 0x00ff_ffffL
            if ((flags and 0x00fffffdL) != 0L || sampleCount <= 0 || sampleCount > 4_194_304 ||
                sampleCount != readU64(access, encryptionPayloadStart + 4) ||
                (fixedSize == 0 && sampleCount > (sizes.payloadLength - 12) / 4)
            ) throw QishuiAudioException("invalid senc / stsz")
            var info = encryptionPayloadStart + 8

            val entries = boxes(access, description.payloadStart + 8, description.end)
            val entry = entries.firstOrNull { it.type == "enca" } ?: throw QishuiAudioException("missing enca")
            if (entry.payloadLength < 28) throw QishuiAudioException("invalid enca")
            val entryChildren = boxes(access, entry.payloadStart + 28, entry.end)
            val protection = (entryChildren + children).firstOrNull { it.type == "sinf" }
            val protectionChildren = protection?.let { boxes(access, it.payloadStart, it.end) }.orEmpty()
            val format = (protectionChildren + entryChildren).firstOrNull { it.type == "frma" && it.payloadLength >= 4 }
            val original = if (format != null) access.read(format.payloadStart, 4) else "mp4a".toByteArray(Charsets.US_ASCII)
            val scheme = protectionChildren.firstOrNull { it.type == "schi" }
            val trackEncryption = scheme?.let { s ->
                boxes(access, s.payloadStart, s.end).firstOrNull { it.type == "tenc" }
            }
            val ivLength = if (trackEncryption != null && trackEncryption.payloadLength >= 8)
                readU64(access, trackEncryption.payloadStart + 7, 1).toInt() else 8
            if (ivLength !in listOf(8, 16) || sampleCount > (encryption.end - info) / ivLength)
                throw QishuiAudioException("invalid tenc / senc")

            val folder = destination.absoluteFile.parentFile ?: throw QishuiAudioException("invalid destination")
            if (!folder.exists() && !folder.mkdirs()) throw QishuiAudioException("cannot create cache dir")
            val staging = File(folder, ".${destination.name}.${System.nanoTime()}.tmp")
            try {
                BufferedOutputStream(FileOutputStream(staging)).use { output ->
                    val typeOffset = entry.start + 4
                    fun copyRange(rangeStart: Long, rangeEnd: Long) {
                        var at = rangeStart
                        if (rangeEnd <= rangeStart) return
                        val buffer = ByteArray(64 * 1024)
                        while (at < rangeEnd) {
                            val n = minOf(buffer.size.toLong(), rangeEnd - at).toInt()
                            raf.seek(at)
                            raf.readFully(buffer, 0, n)
                            output.write(buffer, 0, n)
                            at += n
                        }
                    }
                    fun writeClear(rangeStart: Long, rangeEnd: Long) {
                        if (rangeEnd <= rangeStart) return
                        if (typeOffset in rangeStart until rangeEnd) {
                            copyRange(rangeStart, typeOffset)
                            output.write(original)
                            copyRange(typeOffset + 4, rangeEnd)
                        } else {
                            copyRange(rangeStart, rangeEnd)
                        }
                    }

                    writeClear(0, media.payloadStart)
                    var position = media.payloadStart
                    var total = 0L
                    val keySpec = SecretKeySpec(key, "AES")
                    for (sample in 0 until sampleCount.toInt()) {
                        val size = if (fixedSize > 0) fixedSize else readU64(access, sizeOffset + 12 + sample * 4L).toInt()
                        if (size <= 0 || size > media.end - position || ivLength > encryption.end - info)
                            throw QishuiAudioException("invalid sample")
                        val iv = ByteArray(16)
                        val ivBytes = access.read(info, ivLength)
                        System.arraycopy(ivBytes, 0, iv, 0, ivLength)
                        info += ivLength
                        val sampleEnd = position + size
                        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
                            init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
                        }
                        if (flags and 2L == 0L) {
                            val cipherText = access.read(position, size)
                            output.write(cipher.doFinal(cipherText))
                            position = sampleEnd
                        } else {
                            if (encryption.end - info < 2) throw QishuiAudioException("invalid subsample")
                            val count = readU64(access, info, 2).toInt()
                            info += 2
                            if (count > (encryption.end - info) / 6) throw QishuiAudioException("invalid subsample")
                            val sampleBytes = access.read(position, size)
                            var at = 0
                            for (i in 0 until count) {
                                val clear = readU64(access, info, 2).toInt()
                                val encrypted = readU64(access, info + 2, 4).toInt()
                                info += 6
                                if (clear > size - at || encrypted > size - at - clear)
                                    throw QishuiAudioException("invalid subsample")
                                if (clear > 0) output.write(sampleBytes, at, clear)
                                at += clear
                                if (encrypted > 0) output.write(cipher.update(sampleBytes, at, encrypted))
                                at += encrypted
                            }
                            if (at < size) output.write(sampleBytes, at, size - at)
                            position = sampleEnd
                        }
                        total += size
                    }
                    if (position != media.end || info != encryption.end || total != media.end - media.payloadStart)
                        throw QishuiAudioException("sample table mismatch")
                    writeClear(media.end, access.length)
                }
                if (destination.exists()) destination.delete()
                if (!staging.renameTo(destination)) {
                    staging.copyTo(destination, overwrite = true)
                    staging.delete()
                }
            } catch (e: Exception) {
                staging.delete()
                throw e
            }
        }
    }
}
