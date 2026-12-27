package me.rrmm.yinduo

import me.rrmm.yinduo.tv.TvAct
import me.rrmm.yinduo.tv.TvFacts
import me.rrmm.yinduo.tv.TvKey
import me.rrmm.yinduo.tv.TvKeys
import me.rrmm.yinduo.tv.TvLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvKeysTest {
    private val acts = ArrayList<TvAct>()
    private val keys = TvKeys(buttons = 4) { acts += it }
    private var now = 10_000L
    private var facts = TvFacts(count = 20, index = 5, positionMs = 60_000, durationMs = 240_000)

    private fun tap(k: TvKey) { keys.down(k, 0, now, facts); now += 80; keys.up(k, now); now += 80 }

    /** 按住：系统先等 400ms，再每 50ms 重复一次。 */
    private fun hold(k: TvKey, ms: Long, release: Boolean = true) {
        val t0 = now; var n = 0
        keys.down(k, n++, now, facts); now += 400
        while (now - t0 <= ms) { keys.down(k, n++, now, facts); now += 50 }
        if (release) keys.up(k, now)
    }
    private fun real() = acts.filter { it !is TvAct.Browse }

    @Test fun playingShortPress() {
        tap(TvKey.RIGHT); tap(TvKey.LEFT); tap(TvKey.OK)
        assertEquals(listOf(TvAct.Next, TvAct.Previous, TvAct.Toggle), acts)
        assertEquals(TvLayer.PLAYING, keys.state.layer)
    }

    @Test fun upWalksToPickerAndBackReturns() {
        tap(TvKey.UP); assertEquals(TvLayer.SHELF, keys.state.layer); assertEquals(5, keys.state.cursor)
        tap(TvKey.UP); assertEquals(TvLayer.PICKER, keys.state.layer)
        tap(TvKey.BACK); assertEquals(TvLayer.PLAYING, keys.state.layer)
        tap(TvKey.BACK); assertEquals(TvLayer.EXIT, keys.state.layer)
        tap(TvKey.BACK); assertEquals(TvLayer.PLAYING, keys.state.layer)
        assertTrue(real().isEmpty())
    }

    @Test fun holdingUpMovesOnlyOneLayer() { hold(TvKey.UP, 2000); assertEquals(TvLayer.SHELF, keys.state.layer) }

    @Test fun shelfPlaysOnlyOnOkAndDoesNotToggle() {
        tap(TvKey.UP); tap(TvKey.RIGHT); tap(TvKey.RIGHT); tap(TvKey.LEFT)
        assertEquals(6, keys.state.cursor); assertTrue(real().isEmpty())
        tap(TvKey.OK)
        assertEquals(listOf<TvAct>(TvAct.Jump(6)), real())
        assertEquals(TvLayer.PLAYING, keys.state.layer)
    }

    @Test fun holdingRightOpensShelfWithoutSkipping() {
        hold(TvKey.RIGHT, 1000)
        assertEquals(TvLayer.SHELF, keys.state.layer)
        assertTrue(keys.state.cursor in 8..14)
        assertTrue(real().isEmpty())
    }

    @Test fun shelfStopsAtBothEnds() {
        tap(TvKey.UP); hold(TvKey.RIGHT, 6000); assertEquals(19, keys.state.cursor)
        hold(TvKey.LEFT, 6000); assertEquals(0, keys.state.cursor)
    }

    @Test fun shelfTimesOutOnlyWhenReleased() {
        tap(TvKey.UP); keys.tick(now + 5000); assertEquals(TvLayer.SHELF, keys.state.layer)
        hold(TvKey.RIGHT, 500, release = false); keys.tick(now + 9000); assertEquals(TvLayer.SHELF, keys.state.layer)
        keys.up(TvKey.RIGHT, now); keys.tick(now + 6000); assertEquals(TvLayer.PLAYING, keys.state.layer)
        assertTrue(real().isEmpty())
    }

    @Test fun seekCommitsOnceOnRelease() {
        tap(TvKey.DOWN); assertEquals(TvLayer.PROGRESS, keys.state.layer)
        hold(TvKey.RIGHT, 1000, release = false)
        assertTrue(keys.state.seekMs!! > 70_000); assertTrue(acts.isEmpty())
        val want = keys.state.seekMs!!
        keys.up(TvKey.RIGHT, now)
        assertEquals(listOf<TvAct>(TvAct.Seek(want)), acts); assertNull(keys.state.seekMs)
    }

    @Test fun quickSeekTapsAddUpWhilePlayerPositionIsStale() {
        tap(TvKey.DOWN); tap(TvKey.RIGHT); tap(TvKey.RIGHT); tap(TvKey.RIGHT)
        assertEquals(listOf<TvAct>(TvAct.Seek(70_000), TvAct.Seek(80_000), TvAct.Seek(90_000)), acts)
    }

    @Test fun seekStaysInsideSong() {
        tap(TvKey.DOWN); hold(TvKey.RIGHT, 8000); hold(TvKey.LEFT, 12_000)
        assertEquals(listOf<TvAct>(TvAct.Seek(239_000), TvAct.Seek(0)), acts)
    }

    @Test fun backWhileSeekingCancels() {
        tap(TvKey.DOWN); hold(TvKey.RIGHT, 1000, release = false)
        tap(TvKey.BACK); keys.up(TvKey.RIGHT, now)
        assertTrue(acts.isEmpty()); assertEquals(TvLayer.PLAYING, keys.state.layer)
    }

    @Test fun buttonsRow() {
        tap(TvKey.DOWN); tap(TvKey.DOWN); assertEquals(TvLayer.BUTTONS, keys.state.layer)
        repeat(6) { tap(TvKey.RIGHT) }; assertEquals(3, keys.state.button)
        tap(TvKey.OK); assertEquals(listOf<TvAct>(TvAct.Press(3)), acts)
        tap(TvKey.UP); assertEquals(TvLayer.PROGRESS, keys.state.layer)
        keys.tick(now + 5000); assertEquals(TvLayer.PLAYING, keys.state.layer)
    }

    @Test fun holdingOkOpensMenuAndReleaseIsSwallowed() {
        hold(TvKey.OK, 1000, release = false)
        assertEquals(TvLayer.MENU, keys.state.layer)
        assertTrue(keys.up(TvKey.OK, now)); assertTrue(acts.isEmpty())
        // 之后菜单里的按键交给界面
        assertFalse(keys.down(TvKey.DOWN, 0, now, facts)); assertFalse(keys.up(TvKey.DOWN, now))
    }

    @Test fun emptyQueueGoesStraightToPicker() {
        facts = TvFacts(0, -1, 0, 0)
        tap(TvKey.DOWN); assertEquals(TvLayer.PLAYING, keys.state.layer)
        tap(TvKey.UP); assertEquals(TvLayer.PICKER, keys.state.layer)
    }
}
