package me.rrmm.yinduo

import me.rrmm.yinduo.tv.TvPondGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPondGateTest {
    private val mb = 1024L * 1024

    @Test fun onlyRoomyTvsGetThePond() {
        assertTrue(TvPondGate.fits(3880592L * 1024, 4, false))   // 小米 S Pro 85 实测值
        assertFalse(TvPondGate.fits(1900 * mb, 4, false))
        assertFalse(TvPondGate.fits(3800 * mb, 2, false))
        assertFalse(TvPondGate.fits(3800 * mb, 4, true))
    }
}
