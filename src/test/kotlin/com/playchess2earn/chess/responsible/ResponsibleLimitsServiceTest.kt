package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * The 24-hour rule, which is the whole point of the limits screen: a limit set
 * with a cool head should not be undone in a heated minute.
 */
class ResponsibleLimitsServiceTest {
    private val limitsRepository = FakeResponsibleLimitsRepository()
    private val changeRepository = FakeResponsibleLimitChangeRepository()
    private val properties = ResponsibleProperties()

    private val service =
        ResponsibleLimitsService(
            limitsRepository,
            changeRepository,
            properties,
            mock(ApplicationEventPublisher::class.java),
        )

    private val userId = 7L
    private val deposit = ResponsibleLimitField.DEPOSIT_DAILY

    private fun capNow(field: ResponsibleLimitField = deposit): BigDecimal? =
        service.effectiveLimits(userId).first { it.field == field }.capUsd

    private fun pendingNow(field: ResponsibleLimitField = deposit) =
        service.effectiveLimits(userId).first { it.field == field }.pending

    @Test
    fun `every limit starts at no limit, so the feature is opt-in`() {
        assertThat(service.effectiveLimits(userId).map { it.capUsd }).containsOnlyNulls()
    }

    @Test
    fun `a first-ever limit tightens, so it applies at once`() {
        service.request(userId, deposit, BigDecimal("250"))

        assertThat(capNow()).isEqualByComparingTo("250")
        assertThat(pendingNow()).isNull()
    }

    @Test
    fun `lowering a limit takes effect immediately`() {
        service.request(userId, deposit, BigDecimal("500"))
        service.request(userId, deposit, BigDecimal("100"))

        assertThat(capNow()).isEqualByComparingTo("100")
    }

    @Test
    fun `raising a limit leaves the old one in force for 24 hours`() {
        service.request(userId, deposit, BigDecimal("250"))

        val change = service.request(userId, deposit, BigDecimal("1000"))!!

        assertThat(capNow()).isEqualByComparingTo("250")
        assertThat(pendingNow()?.toUsd).isEqualByComparingTo("1000")
        assertThat(change.effectiveAt.time - change.requestedAt.time)
            .isEqualTo(ChronoUnit.HOURS.getDuration().multipliedBy(24).toMillis())
    }

    @Test
    fun `a raise whose hour has come is the limit in force, with nothing written to get there`() {
        service.request(userId, deposit, BigDecimal("250"))
        service.request(userId, deposit, BigDecimal("1000"))

        val limits = service.limitsFor(userId)
        val pending = service.pendingFor(userId)
        val writesSoFar = limitsRepository.saveCount
        val later = Instant.now().plus(25, ChronoUnit.HOURS)

        val effective = service.effectiveLimit(limits, pending, deposit, later)

        assertThat(effective.capUsd).isEqualByComparingTo("1000")
        assertThat(effective.pending).isNull()
        assertThat(limitsRepository.saveCount).isEqualTo(writesSoFar)
    }

    @Test
    fun `cancelling a scheduled raise leaves the standing limit untouched`() {
        service.request(userId, deposit, BigDecimal("250"))
        service.request(userId, deposit, BigDecimal("1000"))

        assertThat(service.cancelPending(userId, deposit)).isTrue()
        assertThat(capNow()).isEqualByComparingTo("250")
        assertThat(pendingNow()).isNull()
    }

    @Test
    fun `a cancelled raise stays on the record`() {
        service.request(userId, deposit, BigDecimal("250"))
        service.request(userId, deposit, BigDecimal("1000"))
        service.cancelPending(userId, deposit)

        // Two rows: the lowering and the raise. Cancelling stamps the raise
        // rather than adding a third — the record is the row, not the verb.
        assertThat(changeRepository.all()).hasSize(2)
        assertThat(changeRepository.all().last().cancelledAt).isNotNull()
    }

    @Test
    fun `lowering a field cancels the raise scheduled for it`() {
        service.request(userId, deposit, BigDecimal("500"))
        service.request(userId, deposit, BigDecimal("2500"))
        service.request(userId, deposit, BigDecimal("100"))

        assertThat(capNow()).isEqualByComparingTo("100")
        assertThat(pendingNow()).isNull()
    }

    @Test
    fun `a second raise for the same field restarts the 24-hour clock`() {
        service.request(userId, deposit, BigDecimal("250"))

        val first = service.request(userId, deposit, BigDecimal("500"))!!
        val second = service.request(userId, deposit, BigDecimal("2500"))!!

        assertThat(service.pendingFor(userId)).hasSize(1)
        assertThat(pendingNow()?.toUsd).isEqualByComparingTo("2500")
        assertThat(second.effectiveAt).isAfterOrEqualTo(first.effectiveAt)
    }

    @Test
    fun `a new limit is compared against the cap in force now, not against a pending target`() {
        service.request(userId, deposit, BigDecimal("250"))
        service.request(userId, deposit, BigDecimal("2500"))

        // 1000 is far below the queued 2500 but still above the 250 in force,
        // so it is a raise and waits its turn like any other.
        service.request(userId, deposit, BigDecimal("1000"))

        assertThat(capNow()).isEqualByComparingTo("250")
        assertThat(pendingNow()?.toUsd).isEqualByComparingTo("1000")
    }

    @Test
    fun `no limit is the highest setting, so moving to it waits 24 hours`() {
        service.request(userId, deposit, BigDecimal("250"))
        service.request(userId, deposit, null)

        assertThat(capNow()).isEqualByComparingTo("250")
        assertThat(pendingNow()?.toUsd).isNull()
        assertThat(pendingNow()).isNotNull()
    }

    @Test
    fun `moving away from no limit is a tightening and applies at once`() {
        service.request(userId, deposit, BigDecimal("2500"))

        assertThat(capNow()).isEqualByComparingTo("2500")
        assertThat(pendingNow()).isNull()
    }

    @Test
    fun `asking for the limit already in force writes nothing`() {
        service.request(userId, deposit, BigDecimal("250"))

        assertThat(service.request(userId, deposit, BigDecimal("250.00"))).isNull()
        assertThat(changeRepository.all()).hasSize(1)
    }

    @Test
    fun `a value outside the offered ladder is refused`() {
        assertThatThrownBy { service.request(userId, deposit, BigDecimal("137")) }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `each field is raised and lowered on its own`() {
        service.request(userId, deposit, BigDecimal("250"))
        service.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("25"))
        service.request(userId, deposit, BigDecimal("1000"))

        assertThat(capNow(ResponsibleLimitField.STAKE_PER_GAME)).isEqualByComparingTo("25")
        assertThat(pendingNow(ResponsibleLimitField.STAKE_PER_GAME)).isNull()
        assertThat(pendingNow(deposit)).isNotNull()
    }

    @Test
    fun `materialising a due raise writes it onto the row and closes the change`() {
        service.request(userId, deposit, BigDecimal("250"))

        val raise = service.request(userId, deposit, BigDecimal("1000"))!!
        val later = raise.effectiveAt.toInstant().plus(1, ChronoUnit.MINUTES)

        assertThat(service.materialize(raise.id!!, later)?.appliedAt).isNotNull()
        assertThat(service.limitsFor(userId).capOf(deposit)).isEqualByComparingTo("1000")
        assertThat(service.pendingFor(userId)).isEmpty()
    }

    @Test
    fun `materialising a raise that is not due yet does nothing`() {
        service.request(userId, deposit, BigDecimal("250"))

        val raise = service.request(userId, deposit, BigDecimal("1000"))!!

        assertThat(service.materialize(raise.id!!, Instant.now())).isNull()
        assertThat(service.limitsFor(userId).capOf(deposit)).isEqualByComparingTo("250")
    }

    @Test
    fun `a reality check interval outside the offered set is refused`() {
        assertThatThrownBy { service.setRealityCheckMinutes(userId, 45) }
            .isInstanceOf(ApiException::class.java)

        service.setRealityCheckMinutes(userId, 60)

        assertThat(service.limitsFor(userId).realityCheckMinutes).isEqualTo(60)
    }

    @Test
    fun `off is always an allowed reality check interval`() {
        service.setRealityCheckMinutes(userId, 120)
        service.setRealityCheckMinutes(userId, null)

        assertThat(service.limitsFor(userId).realityCheckMinutes).isNull()
    }

    @Test
    fun `a due raise is found by its effective time`() {
        service.request(userId, deposit, BigDecimal("250"))

        val raise = service.request(userId, deposit, BigDecimal("1000"))!!

        assertThat(changeRepository.findDueIds(Date())).isEmpty()
        assertThat(changeRepository.findDueIds(Date(raise.effectiveAt.time + 1)))
            .containsExactly(raise.id)
    }
}
