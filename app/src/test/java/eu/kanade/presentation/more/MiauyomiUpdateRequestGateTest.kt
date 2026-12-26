package eu.kanade.presentation.more

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiUpdateRequestGateTest {
    @Test
    fun `cancel and a new request reject delayed progress ready and failure`() {
        val gate = MiauyomiUpdateRequestGate()
        var state = "Available"
        fun update(token: Any, value: String) {
            if (gate.isCurrent(token)) state = value
        }
        val first = gate.begin()
        update(first, "50%")
        state shouldBe "50%"
        gate.invalidate()
        state = "Cancelled"
        update(first, "100%")
        update(first, "Ready")
        update(first, "Error")
        state shouldBe "Cancelled"

        val second = gate.begin()
        update(second, "0%")
        update(first, "Ready")
        update(first, "Error")
        state shouldBe "0%"
        update(second, "Ready")
        state shouldBe "Ready"
        gate.invalidate()
        update(second, "Error")
        state shouldBe "Ready"
    }

    @Test
    fun `replacement invalidates the previous token before cancellation completes`() {
        val gate = MiauyomiUpdateRequestGate()
        val first = gate.begin()
        val second = gate.begin()
        gate.isCurrent(first) shouldBe false
        gate.isCurrent(second) shouldBe true
        gate.invalidate()
        gate.isCurrent(first) shouldBe false
        gate.isCurrent(second) shouldBe false
    }
}
