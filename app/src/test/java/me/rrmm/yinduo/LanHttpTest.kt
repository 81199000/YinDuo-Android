package me.rrmm.yinduo

import me.rrmm.yinduo.lan.LanProtocol
import me.rrmm.yinduo.lan.LanRequest
import me.rrmm.yinduo.lan.LanResponse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 浏览器登录的 HTTP 解析 / 应答形状（照 iOS YDLanHTTP）。 */
class LanHttpTest {
    private fun parse(s: String) = LanRequest.parse(s.toByteArray())

    @Test fun parsesGetWithQuery() {
        val r = parse("GET /api/qr/poll?platform=qq&token=a%2Bb HTTP/1.1\r\nHost: x\r\n\r\n") as LanRequest.Parse.Done
        assertEquals("GET", r.request.method); assertEquals("/api/qr/poll", r.request.path)
        assertEquals("qq", r.request.query["platform"]); assertEquals("a+b", r.request.query["token"])
    }

    @Test fun waitsForBodyThenParsesJson() {
        val bodyJ = "{\"platform\":\"qq\",\"channel\":\"qqmusic\"}"; val head = "POST /api/qr HTTP/1.1\r\nContent-Type: application/json\r\nContent-Length: ${bodyJ.toByteArray().size}\r\n\r\n"
        assertEquals(LanRequest.Parse.NeedMore, parse(head + "{\"platform\""))
        val r = parse(head + bodyJ) as LanRequest.Parse.Done
        assertEquals("qqmusic", r.request.json.getString("channel"))
        assertEquals(LanRequest.Parse.NeedMore, parse("GET / HTTP/1.1\r\nHost"))
    }

    @Test fun rejectsBadRequests() {
        assertEquals(LanRequest.Parse.Bad, parse("HELLO\r\n\r\n"))
        assertEquals(LanRequest.Parse.Bad, parse("POST / HTTP/1.1\r\nContent-Length: 999999\r\n\r\n"))
        assertEquals(LanRequest.Parse.Bad, parse("POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"))
        assertEquals(LanRequest.Parse.Bad, parse("GET / HTTP/1.1\r\nX: " + "a".repeat(20000)))
    }

    @Test fun responseShapes() {
        val raw = String(LanResponse.json(200, LanResponse.poll("scanned")))
        assertTrue(raw.startsWith("HTTP/1.1 200 OK\r\n")); assertTrue(raw.contains("Access-Control-Allow-Origin: *"))
        val body = JSONObject(raw.substringAfter("\r\n\r\n"))
        assertEquals("scanned", body.getString("state")); assertTrue(body.isNull("nickname"))
        val qr = LanResponse.qr("t", "https://music.163.com/login?codekey=1", null, 100)
        assertTrue(qr.isNull("image")); assertEquals(100, qr.getLong("expiresAt"))
        assertTrue(String(LanResponse.json(200, qr)).contains("https://music.163.com/login"))   // 斜杠不转义
        val info = LanResponse.info("7", "Pixel", listOf(LanResponse.PlatformInfo("qq", "QQ", true, "小明")))
        assertEquals("音多", info.getString("app")); assertEquals("小明", info.getJSONArray("platforms").getJSONObject(0).getString("nickname"))
        assertEquals(listOf("qishui", "netease", "qq", "kugou", "bodian"), LanProtocol.platforms.map { it.first })
        assertTrue(String(LanResponse.preflight).startsWith("HTTP/1.1 204"))
    }
}
