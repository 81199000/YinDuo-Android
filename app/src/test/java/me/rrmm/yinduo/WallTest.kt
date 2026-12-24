package me.rrmm.yinduo

import me.rrmm.yinduo.pond.PondBedStore
import me.rrmm.yinduo.service.WallApi
import me.rrmm.yinduo.service.WallItem
import org.junit.Assert.assertEquals
import org.junit.Test

class WallTest {
    @Test fun bedShrinksLongSideOnly() {
        assertEquals(1536 to 2048, PondBedStore.fit(3000, 4000))
        assertEquals(2048 to 1024, PondBedStore.fit(4096, 2048))
        assertEquals(800 to 600, PondBedStore.fit(800, 600))
    }

    @Test fun badItemIsSkipped() {
        val l = WallItem.list("""{"ok":true,"items":[{"id":"x"},{"id":"a","name":"n","w":3,"h":4,"likes":2,"downloads":5,"img":"/i","thumb":"/t","liked":true}]}""")
        assertEquals(listOf("a"), l.map { it.id }); assertEquals(2, l[0].likes)
        assertEquals("https://oneduo.app/t", WallApi.url(l[0].thumb))
    }
}
