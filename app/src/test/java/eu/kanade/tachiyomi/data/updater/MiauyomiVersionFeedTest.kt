package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiVersionFeedTest {
    @Test
    fun `accepts the official stable manifest`() {
        MiauyomiVersionFeed.parseTag("""{"schema":1,"app":"miauyomi","tag":"v1.14.2"}""") shouldBe "v1.14.2"
    }

    @Test
    fun `rejects previews, other apps and invalid responses`() {
        listOf(
            """{"schema":1,"app":"miauyomi","tag":"v1.14.3-beta.1"}""",
            """{"schema":1,"app":"miauboxd","tag":"v1.14.2"}""",
            """{"schema":"1","app":"miauyomi","tag":"v1.14.2"}""",
            """{"schema":1,"app":"miauyomi","tag":{"value":"v1.14.2"}}""",
            """{"schema":1,"app":"miauyomi","tag":"v1/14/2"}""",
            "<html>Not found</html>",
        ).forEach { MiauyomiVersionFeed.parseTag(it) shouldBe null }
    }
}
