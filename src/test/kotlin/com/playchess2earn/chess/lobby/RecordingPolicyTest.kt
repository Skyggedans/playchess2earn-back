package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.math.BigDecimal

class RecordingPolicyTest {
    // The rule ships switched off (EG-639); every test but the one about the
    // defaults is about the rule once an operator turns it back on.
    private val policy = RecordingPolicy(RecordingProperties(enforceForStakes = true), AntiCheatProperties())

    private fun bet(amount: String) = BigDecimal(amount)

    @Test
    fun `a staked game must be recorded`() {
        assertThatThrownBy { policy.requireRecordingFor(bet("10"), isRecordable = false) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `even the smallest stake counts`() {
        assertThat(policy.isRequiredFor(bet("0.01"))).isTrue()
    }

    @Test
    fun `a casual game is still a free choice`() {
        assertThat(policy.isRequiredFor(bet("0"))).isFalse()

        assertThatCode { policy.requireRecordingFor(bet("0"), isRecordable = false) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `a staked game that agreed to be recorded passes`() {
        assertThatCode { policy.requireRecordingFor(bet("100"), isRecordable = true) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `the rule rejects rather than quietly turning the camera on`() {
        // Silently coercing a player's camera because they staked money is not a
        // thing to do without telling them. The client hides the choice for
        // staked games, so an honest client never sees this error.
        assertThatThrownBy { policy.requireRecordingFor(bet("10"), isRecordable = false) }
            .hasMessageContaining("recorded")
    }

    @Test
    fun `the threshold can be raised without a deploy`() {
        val lenient =
            RecordingPolicy(
                RecordingProperties(enforceForStakes = true, requiredAboveStake = BigDecimal("50")),
                AntiCheatProperties(),
            )

        assertThat(lenient.isRequiredFor(bet("10"))).isFalse()
        assertThat(lenient.isRequiredFor(bet("50"))).isFalse()
        assertThat(lenient.isRequiredFor(bet("51"))).isTrue()
    }

    @Test
    fun `enforcement can be switched off entirely`() {
        val off = RecordingPolicy(RecordingProperties(enforceForStakes = false), AntiCheatProperties())

        assertThat(off.isRequiredFor(bet("1000"))).isFalse()

        assertThatCode { off.requireRecordingFor(bet("1000"), isRecordable = false) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `by default a staked game may be played unrecorded`() {
        val shipped = RecordingPolicy(RecordingProperties(), AntiCheatProperties())

        assertThatCode { shipped.requireRecordingFor(bet("10"), isRecordable = false) }
            .doesNotThrowAnyException()
    }
}
