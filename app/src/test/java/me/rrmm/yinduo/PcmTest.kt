package me.rrmm.yinduo

import androidx.media3.common.C
import me.rrmm.yinduo.player.Pcm
import me.rrmm.yinduo.pond.PondBeatRing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 高解析输出：PCM 和浮点互转不能丢位、不能变号、不能溢出回绕。 */
class PcmTest {
    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    private fun put24(b: ByteBuffer, v: Int) { b.put(v.toByte()); b.put((v shr 8).toByte()); b.put((v shr 16).toByte()) }

    @Test fun keepsAll24Bits() {
        val values = intArrayOf(0, 1, -1, 255, -256, 65_537, 8_388_607, -8_388_608)
        val src = le(values.size * 3); values.forEach { put24(src, it) }; src.flip()
        val dst = le(values.size * 4)
        Pcm.toFloat(src, C.ENCODING_PCM_24BIT, dst, values.size)
        values.forEachIndexed { i, v -> assertEquals(v, (dst.getFloat(i * 4) * 8388608f).toInt()) }
        assertEquals("不能动传进来的读写位置", values.size * 3, src.remaining())
    }

    @Test fun shortRoundTripIsExact() {
        val values = shortArrayOf(0, 1, -1, 12345, -12345, Short.MAX_VALUE, Short.MIN_VALUE)
        val src = le(values.size * 2); values.forEach { src.putShort(it) }; src.flip()
        val work = le(values.size * 4)
        Pcm.toFloat(src, C.ENCODING_PCM_16BIT, work, values.size)
        Pcm.toShortInPlace(work, values.size)
        values.forEachIndexed { i, v -> assertEquals(v, work.getShort(i * 2)) }
    }

    @Test fun overloadClampsInsteadOfWrapping() {
        val work = le(8).putFloat(1.5f).putFloat(-1.5f)
        Pcm.toShortInPlace(work, 2)
        assertEquals(Short.MAX_VALUE, work.getShort(0)); assertEquals(Short.MIN_VALUE, work.getShort(2))
    }

    @Test fun readsFromCurrentPosition() {
        val src = le(9); put24(src, 111); put24(src, 4_194_304); put24(src, -4_194_304); src.flip().position(3)
        val dst = le(8)
        Pcm.toFloat(src, C.ENCODING_PCM_24BIT, dst, 2)
        assertEquals(0.5f, dst.getFloat(0), 0f); assertEquals(-0.5f, dst.getFloat(4), 0f)
    }

    @Test fun int32AndHighResFlags() {
        val src = le(8).putInt(1 shl 30).putInt(Int.MIN_VALUE); src.flip()
        val dst = le(8)
        Pcm.toFloat(src, C.ENCODING_PCM_32BIT, dst, 2)
        assertEquals(0.5f, dst.getFloat(0), 0f); assertEquals(-1f, dst.getFloat(4), 0f)
        assertFalse(Pcm.highRes(C.ENCODING_PCM_16BIT))
        assertTrue(Pcm.highRes(C.ENCODING_PCM_24BIT)); assertTrue(Pcm.highRes(C.ENCODING_PCM_FLOAT))
    }

    @Test fun workBufferGrowsBackAfterShortBlock() {
        var work = Pcm.room(ByteBuffer.allocateDirect(0), 4096)
        work.position(0).limit(2048)   // 上一块按 16bit 收短了
        work = Pcm.room(work, 4096)
        val src = le(2048); repeat(1024) { src.putShort(it.toShort()) }; src.flip()
        Pcm.toFloat(src, C.ENCODING_PCM_16BIT, work, 1024)
        assertEquals(1023 / 32768f, work.getFloat(1023 * 4), 0f)
        assertEquals(ByteOrder.LITTLE_ENDIAN, work.order())
    }

    @Test fun gaplessTrimmedSongsStay16Bit() {
        assertTrue(Pcm.keepFloat(C.ENCODING_PCM_FLOAT, 0, 0)); assertTrue(Pcm.keepFloat(C.ENCODING_PCM_24BIT, 0, 0))
        assertFalse(Pcm.keepFloat(C.ENCODING_PCM_FLOAT, 1024, 0)); assertFalse(Pcm.keepFloat(C.ENCODING_PCM_FLOAT, 0, 576))
        assertFalse(Pcm.keepFloat(C.ENCODING_PCM_16BIT, 0, 0))
    }

    @Test fun pondRingReadsFloat() {
        val b = le(16).putFloat(0.5f).putFloat(0f).putFloat(-0.5f).putFloat(-0.5f); b.flip()
        val r = PondBeatRing(); r.write(b, 2, 96000, now = 1.0, float = true)
        val out = FloatArray(2); r.read(out, 0)
        assertEquals(0.25f, out[0], 1e-6f); assertEquals(-0.5f, out[1], 1e-6f)
        assertEquals(16, b.remaining()); assertEquals(2L, r.head().written)
    }
}
