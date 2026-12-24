package me.rrmm.yinduo

import me.rrmm.yinduo.ui2.Area
import me.rrmm.yinduo.ui2.DeviceForm
import me.rrmm.yinduo.ui2.DockLayout
import me.rrmm.yinduo.ui2.ListenGeo
import me.rrmm.yinduo.ui2.StageLayout
import org.junit.Assert.*
import org.junit.Test

/** 折叠屏排布：小米 18 Fold 外屏约 467x685dp，内屏约 946x669dp。 */
class StageLayoutTest {
    /** 黑胶伸出 1/3 时的最高点。 */
    private fun vinylTop(g: ListenGeo) = g.cy - g.side / 2 - g.side * 0.92f / 3

    @Test fun outerLyricsClearAlbum() {
        assertFalse(DeviceForm.candybar(false, 467f, 685f)); assertFalse(DeviceForm.candybar(true, 400f, 900f)); assertTrue(DeviceForm.candybar(false, 411f, 914f))
        val old = ListenGeo(467f, 685f)
        assertTrue("旧排法后两句压在专辑上", old.focusY + 62 > vinylTop(old))
        val g = ListenGeo(467f, 685f, ListenGeo.Pose.STAGE); val dock = DockLayout(467f, 685f, 0f, 0f, candybar = false)
        assertTrue(vinylTop(g) >= 0)
        assertTrue("当前句在专辑和歌名下面", g.focusY - 22 > g.cy + g.side / 2 + 40)
        assertTrue("后两句在胶囊上面", g.focusY + 62 + 46 + 12 < dock.bottom - dock.collapsedH)
    }
    @Test fun splits() {
        val top = StageLayout(669f, 946f, StageLayout.hinge(669f, 946f, Area(0f, 473f, 669f, 473f), true))
        assertTrue(top.horizontalFold); assertEquals(473f, top.lyrics.bottom, 0f); assertEquals(473f, top.pond.top, 0f)
        val side = StageLayout(946f, 669f, StageLayout.hinge(946f, 669f, null, true))
        assertTrue(side.sideFold); assertEquals(473f, side.pond.right, 0f); assertEquals(473f, side.lyrics.left, 0f)
        assertNull(StageLayout.hinge(946f, 669f, Area(473f, 0f, 473f, 669f), false))
        assertNull("外屏不分", StageLayout.hinge(467f, 685f, null, true))
        assertTrue(StageLayout.halfAngle(90f)); assertFalse(StageLayout.halfAngle(170f)); assertFalse(StageLayout.halfAngle(0f))
    }
    @Test fun foldHalfFits() {
        val g = ListenGeo(669f, 473f, ListenGeo.Pose.FOLD)
        assertTrue(g.focusY + 62 + 46 + 16 <= 473f); assertTrue(g.slotW in 160f..613f)
        val dock = DockLayout(669f, 946f, 0f, 0f, candybar = false, area = 473f)
        assertTrue("面板不越过折痕", dock.bottom - dock.maxReachH >= 473f - 14)
    }
    /** 内屏横着展开才拆成两个胶囊（iOS WideDock），其余形态都是一个。 */
    @Test fun wideDockSplits() {
        val d = DockLayout(946f, 669f, 0f, 0f, candybar = false)
        assertTrue(d.wide); assertEquals(41f, d.cornerR, 0f)
        // RectF 在本机单测里是空壳，只验宽度
        assertEquals("左 + 14 + 右 = 全宽", d.fullW, d.stripW + 14 + d.dockW(0f), 0.5f)
        assertTrue(d.stripW > 400f); assertTrue(d.dockW(0f) in 420f..560f)
        assertEquals("面板拉开长回全宽", d.fullW, d.dockW(d.progress(d.expandedH)), 0.5f)
        assertEquals(d.fullW, d.stripW(1f), 0.5f)
        assertTrue("铺开不超出屏幕", d.stripH(40, 1f) <= d.bottom - 8)
        for (o in listOf(DockLayout(669f, 946f, 0f, 0f, false), DockLayout(467f, 685f, 0f, 0f, false), DockLayout(685f, 467f, 0f, 0f, false),
            DockLayout(473f, 669f, 0f, 0f, false), DockLayout(411f, 914f, 0f, 0f, true))) {
            assertFalse(o.wide); assertEquals(0f, o.stripW, 0f); assertEquals(o.fullW, o.capsuleW, 0f)
        }
    }
}
