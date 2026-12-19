package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiVersionFeedTest {
    @Test
    fun `accepts the official stable manifest`() {
        MiauyomiVersionFeed.parse("""{"schema":1,"app":"miauyomi","tag":"v1.14.2","versionCode":82}""") shouldBe
            MiauyomiVersionFeed.Release("v1.14.2", 82)
    }

    @Test
    fun `rejects previews, other apps and invalid responses`() {
        listOf(
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0-beta.1","versionCode":83}""",
            """{"schema":1,"app":"miauboxd","tag":"v1.14.2"}""",
            """{"schema":"1","app":"miauyomi","tag":"v1.14.2"}""",
            """{"schema":1,"app":"miauyomi","tag":{"value":"v1.14.2"}}""",
            """{"schema":1,"app":"miauyomi","tag":"v1/14/2","versionCode":83}""",
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0","versionCode":"83"}""",
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0","versionCode":0}""",
            "<html>Not found</html>",
        ).forEach { MiauyomiVersionFeed.parse(it) shouldBe null }
    }
}
