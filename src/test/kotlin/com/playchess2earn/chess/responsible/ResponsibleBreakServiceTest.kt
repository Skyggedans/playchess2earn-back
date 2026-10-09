package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.event.SelfExclusionStartedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * A break is a promise about the future, so the only interesting question is
 * what it refuses to let you take back.
 */
class ResponsibleBreakServiceTest {
    private val breakRepository = FakeResponsibleBreakRepository()
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val properties = ResponsibleProperties()

    private val service = ResponsibleBreakService(breakRepository, properties, eventPublisher)

    private val userId = 7L

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun days(count: Long) = TimeUnit.DAYS.toMillis(count)

    private fun store(
        kind: ResponsibleBreakKind,
        startedAt: Date,
        endsAt: Date?,
        reopenRequestedAt: Date? = null,
        reopenEffectiveAt: Date? = null,
    ) = breakRepository.save(
        ResponsibleBreak(
            userId = userId,
            kind = kind,
            startedAt = startedAt,
            endsAt = endsAt,
            reopenRequestedAt = reopenRequestedAt,
            reopenEffectiveAt = reopenEffectiveAt,
        ),
    )

    @Test
    fun `a timeout blocks money play until its end`() {
        service.startTimeout(userId, 7)

        assertThat(service.activeBreak(userId)?.kind).isEqualTo(ResponsibleBreakKind.TIMEOUT)
    }

    @Test
    fun `a timeout can be made longer, and the longer one governs`() {
        service.startTimeout(userId, 1)
        service.startTimeout(userId, 30)

        val standing = service.activeBreak(userId)!!

        assertThat(standing.endsAt).isCloseTo(Date(System.currentTimeMillis() + days(30)), 60_000)
        assertThat(breakRepository.all()).hasSize(2)
    }

    @Test
    fun `a request to shorten a timeout is refused rather than quietly ignored`() {
        service.startTimeout(userId, 30)

        assertThatThrownBy { service.startTimeout(userId, 1) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("longer")
    }

    @Test
    fun `picking the same length again is refused rather than adding a minute`() {
        service.startTimeout(userId, 7)

        // The clock has moved since the first one started, so a second 7-day
        // timeout ends marginally later — longer by arithmetic, a no-op in
        // every way that matters. Answering 400 beats writing another row.
        assertThatThrownBy { service.startTimeout(userId, 7) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("longer")

        assertThat(breakRepository.all()).hasSize(1)
    }

    @Test
    fun `an unsupported timeout length is refused`() {
        assertThatThrownBy { service.startTimeout(userId, 3) }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `an expired timeout stops being in force without anything sweeping it`() {
        store(
            ResponsibleBreakKind.TIMEOUT,
            startedAt = Date(System.currentTimeMillis() - days(8)),
            endsAt = Date(System.currentTimeMillis() - days(1)),
        )

        assertThat(service.activeBreak(userId)).isNull()
    }

    @Test
    fun `a self-exclusion outranks a running timeout`() {
        service.startTimeout(userId, 30)
        service.startSelfExclusion(userId, 6)

        assertThat(service.activeBreak(userId)?.kind).isEqualTo(ResponsibleBreakKind.SELF_EXCLUSION)
    }

    @Test
    fun `a permanent self-exclusion is final, so nothing may be started over it`() {
        service.startSelfExclusion(userId, null)

        assertThat(service.activeBreak(userId)?.endsAt).isNull()
        assertThatThrownBy { service.startTimeout(userId, 30) }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `starting a self-exclusion asks for the balance back`() {
        val standing = service.startSelfExclusion(userId, 12)
        val captor = ArgumentCaptor.forClass(SelfExclusionStartedEvent::class.java)

        verify(eventPublisher).publishEvent(nn(captor.capture()))

        assertThat(captor.value.userId).isEqualTo(userId)
        assertThat(captor.value.breakId).isEqualTo(standing.id)
        assertThat(captor.value.permanent).isFalse()
        assertThat(standing.payoutState).isEqualTo(ResponsibleBreakPayoutState.PENDING)
    }

    @Test
    fun `a self-exclusion stays in force past its end date until coming back is asked for`() {
        store(
            ResponsibleBreakKind.SELF_EXCLUSION,
            startedAt = Date(System.currentTimeMillis() - days(200)),
            endsAt = Date(System.currentTimeMillis() - days(1)),
        )

        assertThat(service.activeBreak(userId)).isNotNull()
    }

    @Test
    fun `reopening cannot be asked for more than 30 days before the end date`() {
        store(
            ResponsibleBreakKind.SELF_EXCLUSION,
            startedAt = Date(System.currentTimeMillis() - days(10)),
            endsAt = Date(System.currentTimeMillis() + days(60)),
        )

        assertThatThrownBy { service.requestReopen(userId) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("yet")
    }

    @Test
    fun `reopening asked for inside the last 30 days takes effect 24 hours later`() {
        val endsAt = Date(System.currentTimeMillis() + days(10))

        store(
            ResponsibleBreakKind.SELF_EXCLUSION,
            startedAt = Date(System.currentTimeMillis() - days(170)),
            endsAt = endsAt,
        )

        val reopened = service.requestReopen(userId)

        // The exclusion's own term still stands: the 24-hour wait is on TOP of
        // it, never a way to finish early.
        assertThat(reopened.reopenEffectiveAt).isEqualTo(endsAt)
        assertThat(service.activeBreak(userId)).isNotNull()
    }

    @Test
    fun `reopening after the end date waits a further 24 hours`() {
        store(
            ResponsibleBreakKind.SELF_EXCLUSION,
            startedAt = Date(System.currentTimeMillis() - days(200)),
            endsAt = Date(System.currentTimeMillis() - days(1)),
        )

        val reopened = service.requestReopen(userId)

        assertThat(reopened.reopenEffectiveAt)
            .isCloseTo(Date(System.currentTimeMillis() + TimeUnit.HOURS.toMillis(24)), 60_000)
        assertThat(service.activeBreak(userId)).isNotNull()
    }

    @Test
    fun `a reopening that has come due ends the exclusion`() {
        store(
            ResponsibleBreakKind.SELF_EXCLUSION,
            startedAt = Date(System.currentTimeMillis() - days(200)),
            endsAt = Date(System.currentTimeMillis() - days(2)),
            reopenRequestedAt = Date(System.currentTimeMillis() - days(2)),
            reopenEffectiveAt = Date(System.currentTimeMillis() - days(1)),
        )

        assertThat(service.activeBreak(userId)).isNull()
    }

    @Test
    fun `a permanent self-exclusion cannot be reopened`() {
        service.startSelfExclusion(userId, null)

        assertThatThrownBy { service.requestReopen(userId) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("final")
    }

    @Test
    fun `a timeout is not something you ask to come back from - it just ends`() {
        service.startTimeout(userId, 7)

        assertThatThrownBy { service.requestReopen(userId) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("on its own")
    }

    @Test
    fun `recording what became of the payout is idempotent`() {
        val standing = service.startSelfExclusion(userId, 6)

        service.settlePayout(standing.id!!, ResponsibleBreakPayoutState.FILED, 42L, java.math.BigDecimal("10.00"))
        service.settlePayout(standing.id!!, ResponsibleBreakPayoutState.FILED, 42L, java.math.BigDecimal("10.00"))

        val stored = breakRepository.findById(standing.id!!).get()

        assertThat(stored.payoutState).isEqualTo(ResponsibleBreakPayoutState.FILED)
        assertThat(stored.payoutWithdrawalId).isEqualTo(42L)
    }

    @Test
    fun `a second payout settlement for one break leaves the first standing`() {
        // The crypto side can run twice for one exclusion (EG-510): the second
        // run finds the money already reserved and today's cap spent, and
        // settles BELOW_MINIMUM -- which wrote over the withdrawal the first
        // run filed.
        val standing = service.startSelfExclusion(userId, 6)

        service.settlePayout(standing.id!!, ResponsibleBreakPayoutState.FILED, 42L, java.math.BigDecimal("10.00"))
        service.settlePayout(standing.id!!, ResponsibleBreakPayoutState.BELOW_MINIMUM, null, java.math.BigDecimal("3.00"))

        val stored = breakRepository.findById(standing.id!!).get()

        assertThat(stored.payoutState).isEqualTo(ResponsibleBreakPayoutState.FILED)
        assertThat(stored.payoutWithdrawalId).isEqualTo(42L)
        assertThat(stored.payoutAmountUsd).isEqualByComparingTo("10.00")
    }

    @Test
    fun `an ended timeout is announced once and then left alone`() {
        val ended = store(
            ResponsibleBreakKind.TIMEOUT,
            startedAt = Date(System.currentTimeMillis() - days(8)),
            endsAt = Date(System.currentTimeMillis() - days(1)),
        )

        assertThat(service.endedTimeoutIds()).containsExactly(ended.id)
        assertThat(service.markEndedNotified(ended.id!!)).isNotNull()
        assertThat(service.markEndedNotified(ended.id!!)).isNull()
        assertThat(service.endedTimeoutIds()).isEmpty()
    }
}
