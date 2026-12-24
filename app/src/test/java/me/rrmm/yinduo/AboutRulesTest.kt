package me.rrmm.yinduo

import me.rrmm.yinduo.service.AboutRules
import me.rrmm.yinduo.service.BUILTIN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutRulesTest {
    private val app = "yinduo-android"

    @Test fun builtinHasNoDouyin() {
        val s = AboutRules.parse(BUILTIN, app)
        assertEquals(listOf("family"), s.map { it.id }); assertEquals(5, s[0].items.size)
        assertFalse(BUILTIN.contains("102071606"))
    }

    @Test fun siteDecidesWhatShows() {
        val s = AboutRules.parse("""{"sections":[
            {"id":"a","only":["guoduo"],"items":[{"id":"l","kind":"link","title":"t","url":"https://a.b"}]},
            {"id":"b","title":"新分组","footer":"说明","items":[
              {"id":"yinduo-android","kind":"app","title":"自己","url":"https://a.b"},
              {"id":"m","kind":"link","title":"藏","url":"https://a.b","hide":["yinduo-android"]},
              {"id":"n","kind":"link","title":"明文","url":"http://a.b"},
              {"id":"o","kind":"banner","title":"不认识","url":"https://a.b"},
              {"id":"p","kind":"app","title":"新 App","icon":"x.png","subtitle":null,"url":"https://a.b"}]}]}""", app)
        assertEquals(listOf("b"), s.map { it.id }); assertEquals(listOf("p"), s[0].items.map { it.id })
        assertEquals("https://oneduo.app/about/x.png", s[0].items[0].iconUrl); assertEquals("", s[0].items[0].subtitle)
    }

    @Test fun brokenContentIsEmpty() {
        assertTrue(AboutRules.parse("<html>", app).isEmpty()); assertTrue(AboutRules.parse("{}", app).isEmpty())
    }
}
