package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiPrivateUpdatesTest {
    @Test
    fun `only accepts a newer stable numeric release`() {
        MiauyomiPrivateUpdates.isNewer("v1.14.3", "1.14.2") shouldBe true
        MiauyomiPrivateUpdates.isNewer("v1.15.0", "1.14.20") shouldBe true
        MiauyomiPrivateUpdates.isNewer("v1.14.2", "1.14.2") shouldBe false
        MiauyomiPrivateUpdates.isNewer("v1.14.1", "1.14.2") shouldBe false
        MiauyomiPrivateUpdates.isNewer("v1.14.3-beta.1", "1.14.2") shouldBe false
        MiauyomiPrivateUpdates.isNewer("v1.14.3", "1.14.2-preview") shouldBe false
        MiauyomiPrivateUpdates.isNewer("r3000", "1.14.2") shouldBe false
    }
}
