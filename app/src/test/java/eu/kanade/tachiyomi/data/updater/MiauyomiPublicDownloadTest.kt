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

    @Test
    fun `prefer a published device ABI and only fall back to the official universal APK`() {
        val names = listOf("Miauyomi-v2.0.13.apk", "Miauyomi-arm64-v8a-v2.0.13.apk", "Miauyomi-x86-v2.0.13.apk")
        val chosen = miauyomiPreferredAssetName("v2.0.13", listOf("arm64-v8a", "armeabi-v7a"), names)
        chosen shouldBe "Miauyomi-arm64-v8a-v2.0.13.apk"
        miauyomiPublicAssetUrl("claralimasilva/miauyomi-downloads", "v2.0.13", chosen) shouldBe
            "https://github.com/claralimasilva/miauyomi-downloads/releases/download/miauyomi-v2.0.13/Miauyomi-arm64-v8a-v2.0.13.apk"
        miauyomiPreferredAssetName("v2.0.13", listOf("x86_64", "x86"), names) shouldBe "Miauyomi-x86-v2.0.13.apk"
        miauyomiPreferredAssetName("v2.0.13", listOf("unrecognized"), names) shouldBe "Miauyomi-v2.0.13.apk"
        shouldThrow<IllegalArgumentException> {
            miauyomiPreferredAssetName("v2.0.13", listOf("arm64-v8a"), names + chosen)
        }
        shouldThrow<IllegalArgumentException> {
            miauyomiPreferredAssetName("v2.0.13", listOf("arm64-v8a"), listOf("Miauyomi-x86-v2.0.13.apk"))
        }
        shouldThrow<IllegalArgumentException> {
            miauyomiPublicAssetUrl("claralimasilva/miauyomi-downloads", "v2.0.13", "../unverified.apk")
        }
    }

    @Test
    fun `only explicit missing or blocked metadata can use the other official repository`() {
        miauyomiMetadataStatus(200) shouldBe MiauyomiMetadataStatus.OK
        for (code in listOf(401, 404)) miauyomiMetadataStatus(code) shouldBe MiauyomiMetadataStatus.MISSING
        for (code in listOf(403, 429)) miauyomiMetadataStatus(code) shouldBe MiauyomiMetadataStatus.BLOCKED
        for (code in listOf(201, 302, 400, 500, 503)) miauyomiMetadataStatus(code) shouldBe MiauyomiMetadataStatus.INVALID
    }

    @Test
    fun `builds APK asset from version json metadata without calling GitHub API`() {
        val digest = "b".repeat(64)
        val legacy = MiauyomiVersionFeed.Release("v2.0.17", 100)
        miauyomiAssetFromVersionFeed(legacy, listOf("arm64-v8a")) shouldBe null

        val release = MiauyomiVersionFeed.Release(
            tag = "v2.0.17",
            versionCode = 100,
            assets = mapOf(
                "Miauyomi-v2.0.17.apk" to MiauyomiVersionFeed.AssetInfo(2000L, digest),
                "Miauyomi-arm64-v8a-v2.0.17.apk" to MiauyomiVersionFeed.AssetInfo(1000L, digest),
            ),
        )
        val arm = miauyomiAssetFromVersionFeed(release, listOf("arm64-v8a"))
        arm?.name shouldBe "Miauyomi-arm64-v8a-v2.0.17.apk"
        arm?.length shouldBe 1000L
        arm?.digest shouldBe digest
        arm?.repository shouldBe "claralimasilva/miauyomi-downloads"

        val fallback = miauyomiAssetFromVersionFeed(release, listOf("mips"))
        fallback?.name shouldBe "Miauyomi-v2.0.17.apk"
        fallback?.length shouldBe 2000L
    }
}
