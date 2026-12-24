package me.rrmm.yinduo

import me.rrmm.yinduo.ui2.CdShelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CdShelfTest {
    private fun at(h: FloatArray, x: Float, y: Float): Pair<Float, Float> { val w = h[6] * x + h[7] * y + h[8]; return (h[0] * x + h[1] * y + h[2]) / w to (h[3] * x + h[4] * y + h[5]) / w }

    @Test fun openCoverStaysCentered() {
        val s = CdShelf(200f, 0f)
        val (x, y) = at(s.cover(0f), 100f, 100f)
        assertEquals(100f, x, 0.01f); assertEquals(100f, y, 0.01f); assertEquals(-15f, s.angle(0f), 0.01f)
        // 选中那张微侧，书脊只露一点；两侧斜到 60°
        assertEquals(-60f, s.angle(2f), 0.01f); assertEquals(60f, s.angle(-2f), 0.01f)
    }

    @Test fun spineTouchesCoverEdge() {
        // 书脊朝前那条棱要和封面靠外那条边重合，不然看着是裂开的
        for (k in listOf(0f, 0.6f, 1f)) for (d in listOf(-3f, -1f, 1f, 3f)) {
            val s = CdShelf(200f, k); val right = s.angle(d) <= 0
            val c = at(s.cover(d), if (right) 200f else 0f, 0f); val t = s.thickness
            val near = listOf(at(s.spine(d), 0f, 0f), at(s.spine(d), t, 0f)).minOf { kotlin.math.hypot(it.first - c.first, it.second - c.second) }
            assertTrue("k=$k d=$d 差 $near", near < 0.1f)
        }
    }

    @Test fun stackedRowIsOrderedAndCenterIsEdgeOn() {
        val s = CdShelf(200f, 1f)
        val xs = (-4..4).filter { it != 0 }.map { at(s.spine(it.toFloat()), s.thickness / 2, 100f).first }
        assertEquals(xs.sorted(), xs); assertEquals(90f, kotlin.math.abs(s.angle(0f)), 0.01f); assertFalse(s.coverShown(0f))
    }

    @Test fun pondShelfClearsDock() {
        for ((w, h) in listOf(411f to 914f, 360f to 740f, 393f to 852f)) {
            val dockTop = h - 103; val g = me.rrmm.yinduo.ui2.PondShelfGeo(w, h, dockTop)
            assertTrue("$w x $h 歌名要在胶囊上方", g.cy + g.side / 2 + 6 + 52 <= dockTop); assertTrue(g.cy - g.side > h * 0.3f)
        }
    }

    @Test fun dragStacksFirstThenMoves() {
        assertEquals(0f, CdShelf.stackAt(0f, 0f), 0f); assertEquals(1f, CdShelf.stackAt(-56f, 0f), 1e-4f); assertEquals(0.5f, CdShelf.stackAt(0f, 0.5f), 1e-4f)
        assertEquals(0f, CdShelf.shift(-50f, 0f, 46f, 3f, 10), 0f)
        assertEquals(1f, CdShelf.shift(-102f, 0f, 46f, 3f, 10), 1e-4f)
        assertEquals(0.2f, CdShelf.shift(-102f, 0f, 46f, 9f, 10), 1e-4f)   // 队尾带阻尼
    }
}
