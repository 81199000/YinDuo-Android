package me.rrmm.yinduo

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import me.rrmm.yinduo.qishui.QishuiAudio
import me.rrmm.yinduo.qishui.QishuiAudioException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiAudioTest {
    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { i -> text.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun hex(data: ByteArray): String = data.joinToString("") { "%02x".format(it) }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).putInt(payload.size + 8).array())
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun join(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    @Test fun keyDerivation() {
        val auth = "kL0dxVO+G/JSvhvxYo0ex2SLHPJivCvxer4y706RA+5Ol1mA"
        assertArrayEquals(hex("2b7e151628aed2a6abf7158809cf4f3c"), QishuiAudio.key(auth))
        assertTrue(runCatching { QishuiAudio.key("AAAA") }.exceptionOrNull() is QishuiAudioException)
        assertTrue(runCatching { QishuiAudio.key("not base64!!") }.exceptionOrNull() is QishuiAudioException)
        assertTrue(runCatching { QishuiAudio.key("") }.exceptionOrNull() is QishuiAudioException)
    }

    @Test fun decryptCencMp4AndRestoreOriginalFormat() {
        val key = QishuiAudio.key("kL0dxVO+G/JSvhvxYo0ex2SLHPJivCvxer4y706RA+5Ol1mA")
        val iv = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff")
        val encrypted = hex("874d6191b620e3261bef6864990db6ce")
        val plaintext = hex("6bc1bee22e409f96e93d7e117393172a")

        val size = box("stsz", hex("000000000000001000000001"))
        val sample = box("senc", join(hex("0000000000000001"), iv))
        val trackEncryption = box("tenc", hex("0000000000000110"))
        val protection = box("sinf", join(box("frma", "fLaC".toByteArray()), box("schi", trackEncryption)))
        val entry = box("enca", join(ByteArray(28), protection))
        val description = box("stsd", join(hex("0000000000000001"), entry))
        val movie = box("moov", box("trak", box("mdia", box("minf", box("stbl", join(description, size, sample))))))
        val sourceBytes = join(box("mdat", encrypted), movie)

        val dir = Files.createTempDirectory("qishui-audio-test").toFile()
        try {
            val source = File(dir, "input.m4a")
            val output = File(dir, "output.m4a")
            source.writeBytes(sourceBytes)
            QishuiAudio.decryptFile(source, output, key)
            val actual = output.readBytes()
            assertArrayEquals(box("mdat", plaintext), actual.copyOfRange(0, 24))
            val text = String(actual, Charsets.ISO_8859_1)
            assertFalse(text.contains("enca"))
            assertTrue(text.contains("fLaC"))
            assertEquals(setOf("input.m4a", "output.m4a"), dir.list()!!.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun decryptSubsampleEncryptedMp4() {
        val key = QishuiAudio.key("kL0dxVO+G/JSvhvxYo0ex2SLHPJivCvxer4y706RA+5Ol1mA")
        val iv = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff")
        val encrypted = hex("874d6191b620e3261bef6864990db6ce")
        val plaintext = hex("6bc1bee22e409f96e93d7e117393172a")
        val clearHead = hex("aabbccdd")
        val clearTail = hex("eeff0011")
        val samplePlain = join(clearHead, plaintext, clearTail)
        val sampleCipher = join(clearHead, encrypted, clearTail)

        val size = box("stsz", hex("000000000000001800000001"))
        // flags = 2（带子采样表）, 1 个采样, IV 16 字节, 1 段：2 字节明文长度 + 4 字节密文长度
        val sample = box("senc", join(hex("0000000200000001"), iv, hex("0001000400000010")))
        val trackEncryption = box("tenc", hex("0000000000000110"))
        val protection = box("sinf", join(box("frma", "mp4a".toByteArray()), box("schi", trackEncryption)))
        val entry = box("enca", join(ByteArray(28), protection))
        val description = box("stsd", join(hex("0000000000000001"), entry))
        val movie = box("moov", box("trak", box("mdia", box("minf", box("stbl", join(description, size, sample))))))
        val sourceBytes = join(movie, box("mdat", sampleCipher))

        val dir = Files.createTempDirectory("qishui-sub-test").toFile()
        try {
            val source = File(dir, "input.m4a")
            val output = File(dir, "output.m4a")
            source.writeBytes(sourceBytes)
            QishuiAudio.decryptFile(source, output, key)
            val actual = output.readBytes()
            val mediaStart = movie.size + 8
            assertArrayEquals(samplePlain, actual.copyOfRange(mediaStart, mediaStart + samplePlain.size))
            val text = String(actual, Charsets.ISO_8859_1)
            assertFalse(text.contains("enca"))
            assertTrue(text.contains("mp4a"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun decryptRejectsBadInputWithoutLeavingPartialFile() {
        val dir = Files.createTempDirectory("qishui-bad-test").toFile()
        try {
            val source = File(dir, "input.m4a")
            val output = File(dir, "output.m4a")
            source.writeBytes(ByteArray(64))
            assertTrue(runCatching {
                QishuiAudio.decryptFile(source, output, ByteArray(16))
            }.exceptionOrNull() is QishuiAudioException)
            assertFalse(output.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
