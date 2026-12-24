package me.rrmm.yinduo.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRetryTest {
    @Test fun twiceThenSkip() {
        val r = StreamRetry()
        assertTrue(r.allow("a", 0)); assertTrue(r.allow("a", 5_000)); assertFalse(r.allow("a", 9_000))
        assertTrue(r.allow("a", 10_000))
    }
    @Test fun oldTriesExpire() {
        val r = StreamRetry()
        assertTrue(r.allow("a", 0)); assertTrue(r.allow("a", 1_000)); assertTrue(r.allow("a", 31_000))
    }
    @Test fun otherSongStartsOver() {
        val r = StreamRetry()
        r.allow("a", 0); r.allow("a", 1); assertTrue(r.allow("b", 2)); assertTrue(r.allow("b", 3)); assertFalse(r.allow("b", 4))
    }
}
