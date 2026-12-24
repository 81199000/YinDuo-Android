package me.rrmm.yinduo

import me.rrmm.yinduo.lyric.LyricParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricTranslationTest {
    @Test fun wordTimelineLaterThanLineTimelineStillGetsTranslation() {
        val lrc = "[00:12.799]Hello there\n[00:19.239]Good bye\n[00:50.000]Hello there"
        val yrc = "[14020,2000](14020,900,0)Hello (14920,900,0)there\n[21190,2000](21190,900,0)Good (22090,900,0)bye\n[52000,2000](52000,900,0)Hello (52900,900,0)there"
        val tr = "[00:12.799]一\n[00:19.239]二\n[00:50.000]三"
        assertEquals(listOf("一", "二", "三"), LyricParser.parse(lrc, yrc, tr).map { it.translation })
    }

    @Test fun plainLinesAndEmptyMarks() {
        val r = LyricParser.parse("[00:01.00]a\n[00:05.00]b", "", "[00:01.00]甲\n[00:05.00]//")
        assertEquals("甲", r[0].translation); assertNull(r[1].translation)
    }
}
