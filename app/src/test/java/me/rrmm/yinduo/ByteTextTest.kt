package me.rrmm.yinduo

import me.rrmm.yinduo.data.ByteText
import org.junit.Assert.assertEquals
import org.junit.Test

/** 期望值是在 Mac 上跑 ByteCountFormatter(.file) 得到的。 */
class ByteTextTest {
    @Test fun sameAsIos() {
        val want = mapOf(
            0L to "Zero KB", 1L to "1 byte", 500L to "500 bytes", 999L to "999 bytes", 1000L to "1 KB", 1500L to "2 KB",
            65_536L to "66 KB", 999_499L to "999 KB", 999_999L to "1 MB", 1_048_576L to "1 MB", 59_664_384L to "59.7 MB",
            480_000_000L to "480 MB", 503_316_480L to "503.3 MB", 562_954_240L to "563 MB", 999_950_000L to "1 GB",
            1_500_000_000L to "1.5 GB", 4_294_967_296L to "4.29 GB", 4_300_000_000L to "4.3 GB", 12_345_678_901L to "12.35 GB",
        )
        for ((b, s) in want) assertEquals("$b", s, ByteText.file(b))
    }
}
