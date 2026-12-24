package me.rrmm.yinduo.qq

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CdnRaceTest {
    private var clock = 0L
    private fun race(now: (() -> Long)? = null, grace: Long = 200) = CoroutineScope(Dispatchers.IO + SupervisorJob()).let {
        if (now == null) CdnRace(it, graceMs = grace) else CdnRace(it, graceMs = grace, coolMs = 1000, now = now)
    }
    private val urls = listOf("a", "b", "slow").map { "https://$it/F000x.flac?k=1" }

    @Test fun refusedFileDoesNotWaitForStalledHost() = runBlocking {
        val r = race(); val t0 = System.nanoTime()
        val out = r.race(urls) { if ("slow" in it) { Thread.sleep(3000); 2 } else 1 }
        assertNull(out.winner); assertEquals(setOf("F000x.flac"), out.refused); assertEquals(setOf("slow"), out.stalled)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1500)
        assertEquals(listOf("https://a/"), r.excluding(listOf("https://a/", "https://slow/")))
    }

    @Test fun lateWinnerWithinGraceStillWins() = runBlocking {
        // 宽限给足：这条只看「宽限内答复的算数」，不能让机器忙不忙决定成败
        assertEquals(urls[2], race(grace = 2_000).race(urls) { if ("slow" in it) { Thread.sleep(60); 0 } else 1 }.winner)
    }

    @Test fun oneRefusalIsNotEnough() = runBlocking {
        val out = race().race(urls) { if ("//a/" in it) 1 else { Thread.sleep(500); 2 } }
        assertTrue(out.refused.isEmpty()); assertTrue(out.stalled.isEmpty())
    }

    @Test fun duplicateCandidatesDoNotHang() = runBlocking {
        assertNull(race().race(listOf(urls[0], urls[0])) { 1 }.winner)
    }

    @Test fun allSlowKeepsEveryHost() = runBlocking {
        val r = race(); r.race(urls) { if ("slow" in it) { Thread.sleep(1500); 2 } else 1 }
        assertEquals(listOf("https://slow/"), r.excluding(listOf("https://slow/")))
    }
}
