package me.rrmm.yinduo

import me.rrmm.yinduo.service.Notice
import me.rrmm.yinduo.service.ServiceRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceRulesTest {
    private fun n(apps: List<String> = emptyList(), versions: Map<String, String> = emptyMap()) =
        Notice("1", "t", "b", null, null, null, true, apps, versions)

    @Test fun versionsCompareByNumber() {
        assertTrue(ServiceRules.newer("1.2.10", "1.2.9"))
        assertFalse(ServiceRules.newer("1.2", "1.2.0"))
        assertTrue(ServiceRules.matches(">=0.1.0 <0.2.0", "0.1.5"))
        assertFalse(ServiceRules.matches(">=0.1.0 <0.2.0", "0.2.0"))
        assertTrue(ServiceRules.matches(null, "0.1.0"))
    }

    @Test fun noticesFilterByAppAndPlatformVersion() {
        assertTrue(ServiceRules.applies(n(), "0.1.0"))
        assertTrue(ServiceRules.applies(n(listOf("yinduo")), "0.1.0"))
        assertFalse(ServiceRules.applies(n(listOf("douduo")), "0.1.0"))
        assertFalse(ServiceRules.applies(n(listOf("yinduo"), mapOf("yinduo" to "<0.11.0")), "0.1.0"))
        assertTrue(ServiceRules.applies(n(listOf("yinduo"), mapOf("yinduo-android" to "<0.2.0")), "0.1.0"))
    }

    @Test fun badNoticeIsSkippedNotFatal() {
        val list = ServiceRules.parseNotices("""{"notices":[{"id":"a"},{"id":"b","title":"t","body":"x","popup":false}]}""")
        assertEquals(listOf("b"), list.map { it.id }); assertFalse(list[0].popup)
        assertTrue(ServiceRules.parseNotices("<html>").isEmpty())
    }

    @Test fun releaseNeedsHttpsAndVersion() {
        assertNotNull(ServiceRules.parseRelease("""{"version":"0.2.0","versionCode":2,"url":"https://x/a.apk","notes":""}"""))
        assertNull(ServiceRules.parseRelease("""{"version":"0.2.0","versionCode":2,"url":"http://x/a.apk"}"""))
        assertNull(ServiceRules.parseRelease("not json"))
    }
}
