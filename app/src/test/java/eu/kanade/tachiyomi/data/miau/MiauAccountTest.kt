package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.data.sync.SyncManager
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauAccountTest {
    @Test
    fun `PKCE challenge matches the standard S256 example`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        MiauAccount.pkceChallenge(verifier) shouldBe "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
    }

    @Test
    fun `legacy Google Drive sync service value resets to NONE instead of MIAU_ACCOUNT`() {
        SyncManager.SyncService.fromInt(2) shouldBe SyncManager.SyncService.NONE
        SyncManager.SyncService.fromInt(4) shouldBe SyncManager.SyncService.MIAU_ACCOUNT
        SyncManager.SyncService.MIAU_ACCOUNT.value shouldBe 4
    }
}
