package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiPrivateUpdatesTest {
    @Test
    fun `independent version 1_0_0 upgrades the published fork without downgrading Android`() {
        val release = MiauyomiVersionFeed.Release(tag = "v1.0.0", versionCode = 83)
        release.isNewerThan(82) shouldBe true
        release.isNewerThan(83) shouldBe false
        release.isNewerThan(84) shouldBe false
        val previous = MiauyomiVersionFeed.Release("v1.14.2", 82)
        previous.isNewerThan(83) shouldBe false
        previous.isOlderThan(83) shouldBe true
        release.isOlderThan(83) shouldBe false
    }
}
