package me.rrmm.yinduo

import me.rrmm.yinduo.qishui.QishuiAudio
import me.rrmm.yinduo.qishui.QishuiStreamDecryptor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 汽水边下边解密（iOS QishuiStreamDecryptor 的移植）：分段喂密文，吐出的明文要和整首解密逐字节一致。 */
class QishuiStreamDecryptorTest {
    private val auth = "kL0dxVO+G/JSvhvxYo0ex2SLHPJivCvxer4y706RA+5Ol1mA"

    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { i -> text.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(hex("%08x".format(payload.size + 8)))
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun join(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun ctr(key: ByteArray, iv: ByteArray, input: ByteArray): ByteArray =
        Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }.doFinal(input)

    private class Built(val file: ByteArray, val headLen: Int, val key: ByteArray)

    /** 造一份 fast-start 的汽水式加密 m4a：moov 在前、mdat 里是逐采样加密的数据。 */
    private fun build(sampleCount: Int, sampleSize: Int, subsample: Boolean): Built {
        val key = QishuiAudio.key(auth)
        val ivs = Array(sampleCount) { i -> ByteArray(16) { j -> (0x10 + i * 3 + j).toByte() } }
        val clear = 4
        val enc = if (subsample) sampleSize - clear else sampleSize
        val cipherSamples = ArrayList<ByteArray>()
        val sencParts = ArrayList<ByteArray>()
        for (i in 0 until sampleCount) {
            val plainPart = ByteArray(enc) { j -> ((i * 31 + j * 7 + 3) and 0xff).toByte() }
            val head = ByteArray(clear) { j -> (0xA0 + i + j).toByte() }
            cipherSamples += if (subsample) join(head, ctr(key, ivs[i], plainPart)) else ctr(key, ivs[i], plainPart)
            sencParts += ivs[i]
            if (subsample) {
                sencParts += hex("0001")
                sencParts += hex("%04x".format(clear) + "%08x".format(enc))
            }
        }
        val flags = if (subsample) "00000002" else "00000000"
        val senc = box("senc", join(hex(flags + "%08x".format(sampleCount)), *sencParts.toTypedArray()))
        val stsz = box("stsz", hex("00000000" + "%08x".format(sampleSize) + "%08x".format(sampleCount)))
        val tenc = box("tenc", hex("0000000000000110"))
        val sinf = box("sinf", join(box("frma", "fLaC".toByteArray()), box("schi", tenc)))
        val entry = box("enca", join(ByteArray(28), sinf))
        val stsd = box("stsd", join(hex("0000000000000001"), entry))
        val movie = box("moov", box("trak", box("mdia", box("minf", box("stbl", join(stsd, stsz, senc))))))
        return Built(join(movie, box("mdat", join(*cipherSamples.toTypedArray()))), movie.size + 8, key)
    }

    private fun whole(b: Built): ByteArray {
        val dir = Files.createTempDirectory("qs-stream-test").toFile()
        try {
            val src = File(dir, "in.m4a")
            val dst = File(dir, "out.m4a")
            src.writeBytes(b.file)
            QishuiAudio.decryptFile(src, dst, b.key)
            return dst.readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun streamDecryptMatchesWholeFile() {
        for (subsample in listOf(false, true)) {
            val b = build(sampleCount = 3, sampleSize = 24, subsample = subsample)
            val expected = whole(b)
            val d = QishuiStreamDecryptor(b.key)
            assertFalse(d.headerReady)
            val out = ByteArrayOutputStream()
            val cuts = intArrayOf(1, 3, 7, 16, 64, 1000, 5)
            var at = 0
            var k = 0
            while (at < b.file.size) {
                val n = minOf(cuts[k % cuts.size], b.file.size - at)
                k++
                out.write(d.feed(b.file, at, n))
                at += n
            }
            assertTrue(d.headerReady)
            assertEquals(b.file.size, d.consumed)
            assertEquals(1.0, d.progress, 1e-9)
            assertArrayEquals("subsample=$subsample", expected, out.toByteArray())
        }
    }

    @Test fun progressFollowsDecodedSamples() {
        val b = build(sampleCount = 4, sampleSize = 24, subsample = false)
        val d = QishuiStreamDecryptor(b.key)
        // 头还没齐：吐不出东西
        assertTrue(d.feed(b.file, 0, b.headLen - 8).isEmpty())
        assertFalse(d.headerReady)
        // 头齐了：先吐改好格式名的头
        val head = d.feed(b.file, b.headLen - 8, 8)
        assertTrue(d.headerReady)
        assertEquals(b.headLen, head.size)
        assertEquals(0.0, d.progress, 1e-9)
        // 一个采样
        assertEquals(24, d.feed(b.file, b.headLen, 24).size)
        assertEquals(0.25, d.progress, 1e-9)
        assertEquals(b.headLen + 24, d.consumed)
        // 零头攒着，凑够下一个采样才吐
        assertTrue(d.feed(b.file, b.headLen + 24, 10).isEmpty())
        assertEquals(0.25, d.progress, 1e-9)
        assertEquals(24, d.feed(b.file, b.headLen + 34, 14).size)   // 攒够一个采样才一起吐
        assertEquals(0.5, d.progress, 1e-9)
    }

    @Test fun rejectsMoovAfterMdat() {
        val b = build(sampleCount = 2, sampleSize = 24, subsample = false)
        val movie = b.file.copyOfRange(0, b.headLen - 8)
        val late = join(box("mdat", b.file.copyOfRange(b.headLen, b.file.size)), movie)
        val d = QishuiStreamDecryptor(b.key)
        val err = runCatching { d.feed(late, 0, 64) }.exceptionOrNull()
        assertTrue("实际 $err", err is QishuiStreamDecryptor.NotStreamable)
    }

    @Test fun garbageHeaderIsNotReady() {
        val key = QishuiAudio.key(auth)
        val d = QishuiStreamDecryptor(key)
        val junk = ByteArray(256) { 0x41 }
        runCatching { d.feed(junk, 0, junk.size) }
        assertFalse(d.headerReady)
        assertEquals(0, d.consumed)
    }
}
