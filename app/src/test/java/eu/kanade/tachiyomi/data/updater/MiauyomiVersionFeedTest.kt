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
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0","versionCode":83,"assets":"invalid"}""",
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0","versionCode":83,"assets":{"evil.apk":{"size":10,"sha256":"${"a".repeat(64)}"}}}""",
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0","versionCode":83,"assets":{"Miauyomi-v1.0.0.apk":{"size":0,"sha256":"${"a".repeat(64)}"}}}""",
            """{"schema":1,"app":"miauyomi","tag":"v1.0.0","versionCode":83,"assets":{"Miauyomi-v1.0.0.apk":{"size":10,"sha256":"not-hex"}}}""",
            "<html>Not found</html>",
        ).forEach { MiauyomiVersionFeed.parse(it) shouldBe null }
    }

    @Test
    fun `parses optional official APK assets metadata`() {
        val digest = "a".repeat(64)
        val parsed = MiauyomiVersionFeed.parse(
            """{"schema":1,"app":"miauyomi","tag":"v2.0.17","versionCode":100,"assets":{"Miauyomi-arm64-v8a-v2.0.17.apk":{"size":12345,"sha256":"$digest"}}}""",
        )
        parsed shouldBe MiauyomiVersionFeed.Release(
            tag = "v2.0.17",
            versionCode = 100,
            assets = mapOf("Miauyomi-arm64-v8a-v2.0.17.apk" to MiauyomiVersionFeed.AssetInfo(12345L, digest)),
        )
    }
}
