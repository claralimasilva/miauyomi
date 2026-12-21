package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauAccountTest {
    @Test
    fun `PKCE challenge matches the standard S256 example`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        MiauAccount.pkceChallenge(verifier) shouldBe "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
    }
}
