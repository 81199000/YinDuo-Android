package me.rrmm.yinduo

import me.rrmm.yinduo.player.PlayQueueEdit
import me.rrmm.yinduo.player.PlayQueueEdit.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 待播清单纯规则（对应 iOS scripts/test-play-queue.sh）。 */
class PlayQueueEditTest {
    private val id: (String) -> String = { it }

    @Test fun playNextInsertsAfterCurrent() {
        assertEquals(State(listOf("a", "b", "x", "c"), 1), PlayQueueEdit.playNext("x", State(listOf("a", "b", "c"), 1), id))
    }
    @Test fun playNextMovesExistingWithoutDuplicate() {
        // 已在队列前面：挪走后当前那首下标前移
        assertEquals(State(listOf("b", "a", "c"), 0), PlayQueueEdit.playNext("a", State(listOf("a", "b", "c"), 1), id))
        assertEquals(State(listOf("a", "c", "b"), 0), PlayQueueEdit.playNext("c", State(listOf("a", "b", "c"), 0), id))
    }
    @Test fun playNextOnCurrentIsNoop() {
        val s = State(listOf("a", "b"), 1); assertEquals(s, PlayQueueEdit.playNext("b", s, id))
    }
    @Test fun playNextOnEmptyStartsQueue() {
        assertEquals(State(listOf("x"), 0), PlayQueueEdit.playNext("x", State(emptyList(), -1), id))
    }
    @Test fun removeKeepsCurrent() {
        assertNull(PlayQueueEdit.remove(1, State(listOf("a", "b", "c"), 1)))
        assertEquals(State(listOf("b", "c"), 0), PlayQueueEdit.remove(0, State(listOf("a", "b", "c"), 1)))
        assertEquals(State(listOf("a", "b"), 1), PlayQueueEdit.remove(2, State(listOf("a", "b", "c"), 1)))
    }
    @Test fun moveFollowsCurrent() {
        // 把正在放的 b 拖到最后
        assertEquals(State(listOf("a", "c", "b"), 2), PlayQueueEdit.move(listOf(1), 3, State(listOf("a", "b", "c"), 1), id))
        // 把 c 拖到最前，当前 b 后移一格
        assertEquals(State(listOf("c", "a", "b"), 2), PlayQueueEdit.move(listOf(2), 0, State(listOf("a", "b", "c"), 1), id))
    }
    @Test fun clearAfterKeepsUpToCurrent() {
        assertEquals(State(listOf("a", "b"), 1), PlayQueueEdit.clearAfter(State(listOf("a", "b", "c", "d"), 1)))
    }
    @Test fun upNextIsCapped() {
        assertEquals(1 until 21, PlayQueueEdit.upNext(0, 100))
        assertEquals(3 until 5, PlayQueueEdit.upNext(2, 5))
        assertEquals(true, PlayQueueEdit.upNext(4, 5).isEmpty())
    }
}
