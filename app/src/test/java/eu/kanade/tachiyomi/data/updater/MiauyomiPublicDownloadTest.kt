package eu.kanade.tachiyomi.data.updater

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiPublicDownloadTest {
    @Test
    fun `official APK metadata never needs a GitHub token`() {
        val source = miauyomiPublicMetadataRequest("claralimasilva/miauyomi", "v2.0.2")
        val mirror = miauyomiPublicMetadataRequest("claralimasilva/miauyomi-downloads", "v2.0.2")
        source.header("Authorization") shouldBe null
        mirror.header("Authorization") shouldBe null
        mirror.url.encodedPath shouldBe "/repos/claralimasilva/miauyomi-downloads/releases/tags/miauyomi-v2.0.2"
        miauyomiPublicAssetUrl("claralimasilva/miauyomi-downloads", "v2.0.2") shouldBe
            "https://github.com/claralimasilva/miauyomi-downloads/releases/download/miauyomi-v2.0.2/Miauyomi-v2.0.2.apk"
    }

    @Test
    fun `reject arbitrary repositories and beta tags`() {
        shouldThrow<IllegalArgumentException> {
            miauyomiPublicAssetUrl("other/repo", "v2.0.2")
        }
        shouldThrow<IllegalArgumentException> {
            miauyomiPublicMetadataRequest("claralimasilva/miauyomi", "v2.0.2-beta")
        }
    }
}
