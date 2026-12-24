package me.rrmm.yinduo

import me.rrmm.yinduo.qishui.QishuiSms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QishuiSmsTest {
    @Test fun mobile() {
        assertEquals("+86 13800000000", QishuiSms.mobile("138 0000 0000"))
        assertNull(QishuiSms.mobile("1380000000")); assertNull(QishuiSms.mobile("23800000000"))
    }
    @Test fun code() { assertEquals("123456", QishuiSms.code(" 123456 ")); assertNull(QishuiSms.code("123")) }
    @Test fun forms() {
        assertEquals("3731", QishuiSms.xor5("24"))
        assertEquals("2e3d3325", QishuiSms.xor5("+86 "))
        assertEquals("3731", QishuiSms.sendForm("+86 13800000000")["type"])
        assertEquals("343736313033", QishuiSms.loginForm("+86 13800000000", "123456")["code"])
    }
}
