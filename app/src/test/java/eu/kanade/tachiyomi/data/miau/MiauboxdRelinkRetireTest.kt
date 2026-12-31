package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.MiauboxdLinkRetire
import java.io.IOException

class MiauboxdRelinkRetireTest {
    private val owner = "10000000-0000-4000-8000-000000000001"
    private val old = MiauboxdLinkRetire(owner, "30000000-0000-4000-8000-000000000001")
    private val fresh = "30000000-0000-4000-8000-000000000002"

    @Test
    fun `rapid explicit relink retires old UUID before preparation`() = runBlocking<Unit> {
        // Before WorkManager runs, the server's idempotent commit would return
        // the existing active UUID, which local revoked-link binding rejects.
        var serverActive: String? = old.linkId
        val pending = mutableListOf(old)
        val sent = mutableListOf<String>()
        val readiness = drainMiauboxdRelinkRetires(
            current = { true },
            next = { pending.firstOrNull() },
            post = { retire ->
                MiauboxdMonitorRpc.retireBody(retire).toString() shouldBe """{"p_link_id":"${old.linkId}"}"""
                sent += retire.linkId
                serverActive = null
                MiauboxdRpcReply(200, "true")
            },
            acknowledge = { pending.remove(it) },
        )
        readiness shouldBe MiauboxdRelinkReadiness.READY
        sent shouldBe listOf(old.linkId)
        pending.isEmpty() shouldBe true
        val commitUuid = serverActive ?: fresh
        commitUuid shouldBe fresh
    }

    @Test
    fun `offline unauthorized or malformed response retains durable tombstone`() = runBlocking<Unit> {
        for ((reply, expected) in listOf(
            MiauboxdRpcReply(503, "") to MiauboxdRelinkReadiness.PENDING,
            MiauboxdRpcReply(200, "false") to MiauboxdRelinkReadiness.PENDING,
            MiauboxdRpcReply(403, "") to MiauboxdRelinkReadiness.AUTH,
            MiauboxdRpcReply(409, "") to MiauboxdRelinkReadiness.PENDING,
            MiauboxdRpcReply(409, """{"code":"23505","message":"Monitor link unavailable"}""") to MiauboxdRelinkReadiness.PENDING,
            MiauboxdRpcReply(409, """{"code":"PT409","message":"Other conflict"}""") to MiauboxdRelinkReadiness.PENDING,
        )) {
            var acknowledged = false
            var calls = 0
            drainMiauboxdRelinkRetires(
                current = { true },
                next = { old },
                post = {
                    calls++
                    reply
                },
                acknowledge = { acknowledged = true },
            ) shouldBe expected
            acknowledged shouldBe false
            calls shouldBe 1
        }
        drainMiauboxdRelinkRetires(
            current = { true },
            next = { old },
            post = { throw IOException("offline fixture") },
            acknowledge = { error("Must not acknowledge an offline retirement") },
        ) shouldBe MiauboxdRelinkReadiness.PENDING
    }

    @Test
    fun `already absent owner link is terminal but stale local scope is not`() = runBlocking<Unit> {
        var pending: MiauboxdLinkRetire? = old
        drainMiauboxdRelinkRetires(
            current = { true },
            next = { pending },
            post = { MiauboxdRpcReply(409, """{"code":"PT409","message":"Monitor link unavailable","details":null,"hint":null}""") },
            acknowledge = { pending = null },
        ) shouldBe MiauboxdRelinkReadiness.READY
        var current = true
        drainMiauboxdRelinkRetires(
            current = { current },
            next = { old },
            post = {
                current = false
                MiauboxdRpcReply(200, "true")
            },
            acknowledge = { error("Stale local scope must leave tombstone queued") },
        ) shouldBe MiauboxdRelinkReadiness.CHANGED
    }

    @Test
    fun `preflight is bounded and never contacts server when no exact tombstone`() = runBlocking<Unit> {
        drainMiauboxdRelinkRetires(
            current = { true },
            next = { null },
            post = { error("No retirement required") },
            acknowledge = { error("No retirement required") },
        ) shouldBe MiauboxdRelinkReadiness.READY
        val pending = (1..5).map {
            MiauboxdLinkRetire(owner, "30000000-0000-4000-8000-00000000000$it")
        }.toMutableList()
        val sent = mutableListOf<MiauboxdLinkRetire>()
        drainMiauboxdRelinkRetires(
            current = { true },
            next = { pending.firstOrNull() },
            post = {
                sent += it
                MiauboxdRpcReply(200, "true")
            },
            acknowledge = { pending.remove(it) },
        ) shouldBe MiauboxdRelinkReadiness.PENDING
        sent.size shouldBe 4
        pending.size shouldBe 1
    }

    @Test
    fun `mismatched work key never permits cleanup for another locator`() = runBlocking<Unit> {
        val key = "c182ebaf4ed207a3ac9beeadbde910a3fda5a6c120f3e38be117fa41e5c721db"
        miauboxdRelinkWorkKeyMatches(key, 8, "/work") shouldBe true
        miauboxdRelinkWorkKeyMatches(key, 9, "/work") shouldBe false
        miauboxdRelinkWorkKeyMatches(key, 8, "/other") shouldBe false
        drainMiauboxdRelinkRetires(
            current = { miauboxdRelinkWorkKeyMatches(key, 8, "/other") },
            next = { error("Wrong key must not inspect another work") },
            post = { error("Wrong key must not retire any link") },
            acknowledge = { error("Wrong key must not acknowledge any link") },
        ) shouldBe MiauboxdRelinkReadiness.CHANGED
    }

    @Test
    fun `bounded utf8 reader decodes pt409 error body handles null and enforces limit`() {
        MiauboxdMonitorRpc.readBoundedUtf8(null) shouldBe ""
        val pt409 = """{"code":"PT409","message":"Monitor link unavailable","details":null,"hint":null}"""
        val decoded = MiauboxdMonitorRpc.readBoundedUtf8(pt409.byteInputStream())
        decoded shouldBe pt409
        MiauboxdRpcReply(409, decoded).retireAcknowledged() shouldBe true
        val oversize = runCatching {
            MiauboxdMonitorRpc.readBoundedUtf8("a".repeat(33).byteInputStream(), maxBytes = 32)
        }
        oversize.isFailure shouldBe true
    }
}
