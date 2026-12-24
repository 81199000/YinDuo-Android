package me.rrmm.yinduo

import me.rrmm.yinduo.player.FxCatalog
import me.rrmm.yinduo.player.FxUi
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FxStateTest {
    private val fx = JSONObject().put("rock", "{\"a\":1}").put("vinyl", "{\"b\":2}").put("intelligent", "{\"c\":3}").put("speaker", "{\"s\":1}").put("bass_enhance", "坏的")
    private fun body(settings: JSONObject) = JSONObject().put("data", JSONObject().put("settings", settings))

    @Test fun parsesInServerOrder() {
        val server = JSONObject("""{"audio_effect":{"visible":["vinyl","bass_enhance","rock"]}}""")
        val c = FxCatalog.parse(body(JSONObject().put("audio_effect", fx).put("luna_pc_common_server_params", server)))!!
        assertEquals(listOf("vinyl", "rock"), c.visible.map { it.key })
        assertEquals("复古黑胶", c.visible[0].title); assertEquals("{\"s\":1}", c.speaker)
        assertEquals(listOf("intelligent", "rock", "vinyl"), FxCatalog.parse(body(JSONObject().put("audio_effect", fx)))!!.visible.map { it.key })
        assertNull(FxCatalog.parse(body(JSONObject())))
    }

    /** 同一时间只跑一套：选了音效不叠外放增强；戴耳机不跑外放增强。 */
    @Test fun onlyOneRuns() {
        val u = FxUi(catalog = FxCatalog.parse(body(JSONObject().put("audio_effect", fx))))
        assertNull(u.json)
        assertEquals("{\"s\":1}", u.copy(speakerBoost = true).json)
        assertNull(u.copy(speakerBoost = true, onSpeaker = false).json)
        assertEquals("{\"a\":1}", u.copy(key = "rock", speakerBoost = true, smart = "S").json)
        assertEquals("{\"c\":3}", u.copy(key = "intelligent").json)
        assertEquals("S", u.copy(key = "intelligent", smart = "S").json)
    }
}
