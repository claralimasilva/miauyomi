package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiUpdateNotificationsTest {
    @Test
    fun `notify only new official version not already announced`() {
        MiauyomiUpdateNotifications.shouldNotify(85, 0, 86) shouldBe true
        MiauyomiUpdateNotifications.shouldNotify(85, 86, 86) shouldBe false
        MiauyomiUpdateNotifications.shouldNotify(85, 86, 87) shouldBe true
        MiauyomiUpdateNotifications.shouldNotify(86, 0, 85) shouldBe false
        MiauyomiUpdateNotifications.shouldNotify(86, 0, 86) shouldBe false
    }
}
