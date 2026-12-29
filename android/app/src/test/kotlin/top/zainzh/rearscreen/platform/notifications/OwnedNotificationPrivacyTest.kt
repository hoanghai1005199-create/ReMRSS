package top.zainzh.rearscreen.platform.notifications

import org.junit.Assert.assertEquals
import org.junit.Test

class OwnedNotificationPrivacyTest {
    @Test fun redactionLeavesAppIdentityToThePresentationAndRestoresOnlyUnhiddenFields() {
        assertEquals("" to "本周报表已更新", redactNotificationContent("私密标题", "本周报表已更新", true, false))
        assertEquals("账单提醒" to "", redactNotificationContent("账单提醒", "账户余额为私密信息", false, true))
        assertEquals("" to "", redactNotificationContent("私密标题", "私密正文", true, true))
        assertEquals("标题" to "正文", redactNotificationContent("标题", "正文", false, false))
    }
}
