package me.rrmm.yinduo

import me.rrmm.yinduo.qishui.QishuiAudio
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 造一份汽水式（fast-start + CENC 式逐采样加密）的 m4a，给边解密的测试用。 */
object QishuiFixtures {
    const val AUTH = "kL0dxVO+G/JSvhvxYo0ex2SLHPJivCvxer4y706RA+5Ol1mA"

    class Built(val file: ByteArray, val headLen: Int, val key: ByteArray, val plain: ByteArray)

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

    fun build(sampleCount: Int, sampleSize: Int, subsample: Boolean): Built {
        val key = QishuiAudio.key(AUTH)
        val ivs = Array(sampleCount) { i -> ByteArray(16) { j -> (0x10 + i * 3 + j).toByte() } }
        val clear = 4
        val enc = if (subsample) sampleSize - clear else sampleSize
        val cipherSamples = ArrayList<ByteArray>()
        val plainSamples = ArrayList<ByteArray>()
        val sencParts = ArrayList<ByteArray>()
        for (i in 0 until sampleCount) {
            val plainPart = ByteArray(enc) { j -> ((i * 31 + j * 7 + 3) and 0xff).toByte() }
            val head = ByteArray(clear) { j -> (0xA0 + i + j).toByte() }
            cipherSamples += if (subsample) join(head, ctr(key, ivs[i], plainPart)) else ctr(key, ivs[i], plainPart)
            plainSamples += if (subsample) join(head, plainPart) else plainPart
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
        val file = join(movie, box("mdat", join(*cipherSamples.toTypedArray())))

        // 整首解密出来的参考结果
        val dir = Files.createTempDirectory("qs-fixture").toFile()
        val expected = try {
            val src = File(dir, "in.m4a")
            val dst = File(dir, "out.m4a")
            src.writeBytes(file)
            QishuiAudio.decryptFile(src, dst, key)
            dst.readBytes()
        } finally {
            dir.deleteRecursively()
        }
        return Built(file, movie.size + 8, key, expected)
    }
}
