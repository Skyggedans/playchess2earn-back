package com.playchess2earn.chess.referral

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.*
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.*


class ReferralServiceTest {

    private val userRepository = mock(UserRepository::class.java)
    private val referralCodeRepository = mock(ReferralCodeRepository::class.java)
    private val referralRepository = mock(ReferralRepository::class.java)
    private val referralVisitRepository = mock(ReferralVisitRepository::class.java)
    private val properties = ReferralProperties(visitorKeySalt = "test-salt")
    private val eventPublisher = mock(org.springframework.context.ApplicationEventPublisher::class.java)

    private val service = ReferralService(
        userRepository,
        referralCodeRepository,
        referralRepository,
        referralVisitRepository,
        properties,
        eventPublisher,
    )

    // Launders a Mockito captor (platform null) into a non-null type so the
    // Kotlin compiler does not insert a null check at the mocked call site.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long, nickname: String, createdDaysAgo: Long = 0) = User(
        id = id,
        email = "$nickname@example.com",
        nickname = nickname,
        roles = listOf(UserRole.USER),
    ).apply {
        createdAt = Date.from(Instant.now().minus(Duration.ofDays(createdDaysAgo)))
    }

    private fun stubCodeSave() =
        given(referralCodeRepository.save(nn(any(ReferralCode::class.java)))).willAnswer { it.getArgument(0) }

    private fun stubReferralSave() =
        given(referralRepository.save(nn(any(Referral::class.java)))).willAnswer { it.getArgument(0) }

    @Test
    fun issuesACodeDerivedFromTheNicknameOnFirstUse() {
        val user = user(1L, "winged004")
        given(referralCodeRepository.findByUserId(1L)).willReturn(null)
        given(referralCodeRepository.existsByCode(anyString())).willReturn(false)
        stubCodeSave()

        val code = service.codeFor(user)

        assertThat(code.code).isEqualTo("WINGED004")
        assertThat(code.leaderboardPrivacy).isEqualTo(LeaderboardPrivacy.HIDDEN)
    }

    @Test
    fun reusesAnExistingCode() {
        val user = user(1L, "winged004")
        val existing = ReferralCode(id = 9L, user = user, code = "WINGED004")
        given(referralCodeRepository.findByUserId(1L)).willReturn(existing)

        assertThat(service.codeFor(user)).isSameAs(existing)
        verify(referralCodeRepository, never()).save(nn(any(ReferralCode::class.java)))
    }

    @Test
    fun stepsPastACodeAlreadyTaken() {
        val user = user(1L, "pawnstars99")
        given(referralCodeRepository.findByUserId(1L)).willReturn(null)
        // The derived code is taken (another nickname collapsed onto it); the
        // suffixed variant is free.
        given(referralCodeRepository.existsByCode("PAWNSTARS99")).willReturn(true)
        given(referralCodeRepository.existsByCode(nn(argThat { it != "PAWNSTARS99" }))).willReturn(false)
        stubCodeSave()

        val code = service.codeFor(user)

        assertThat(code.code).startsWith("PAWNSTARS99")
        assertThat(code.code).isNotEqualTo("PAWNSTARS99")
    }

    @Test
    fun attributesAnInviteeToTheCodeOwner() {
        val referrer = user(1L, "winged004")
        val invitee = user(2L, "newbie", createdDaysAgo = 1)
        given(referralCodeRepository.findByCode("WINGED004"))
            .willReturn(ReferralCode(user = referrer, code = "WINGED004"))
        given(referralRepository.findByInviteeId(2L)).willReturn(null)
        stubReferralSave()

        service.attribute(invitee, "WINGED004")

        val saved = ArgumentCaptor.forClass(Referral::class.java)
        verify(referralRepository).save(nn(saved.capture()))
        assertThat(saved.value.referrer.id).isEqualTo(1L)
        assertThat(saved.value.invitee.id).isEqualTo(2L)
        assertThat(saved.value.status).isEqualTo(ReferralStatus.JOINED)
        assertThat(saved.value.rewardAmount).isNull()
    }

    @Test
    fun rejectsAnUnknownCode() {
        given(referralCodeRepository.findByCode("NOPE")).willReturn(null)

        assertThatThrownBy { service.attribute(user(2L, "newbie"), "NOPE") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining(HttpStatus.NOT_FOUND.toString())
    }

    @Test
    fun rejectsASelfReferral() {
        val self = user(1L, "winged004", createdDaysAgo = 1)
        given(referralCodeRepository.findByCode("WINGED004"))
            .willReturn(ReferralCode(user = self, code = "WINGED004"))

        assertThatThrownBy { service.attribute(self, "WINGED004") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Cannot refer yourself")

        verify(referralRepository, never()).save(nn(any(Referral::class.java)))
    }

    @Test
    fun rejectsASecondAttributionForTheSameAccount() {
        val referrer = user(1L, "winged004")
        val invitee = user(2L, "newbie", createdDaysAgo = 1)
        given(referralCodeRepository.findByCode("WINGED004"))
            .willReturn(ReferralCode(user = referrer, code = "WINGED004"))
        given(referralRepository.findByInviteeId(2L))
            .willReturn(Referral(referrer = user(3L, "someone"), invitee = invitee, code = "OTHER"))

        assertThatThrownBy { service.attribute(invitee, "WINGED004") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already attributed")
    }

    @Test
    fun rejectsAnAccountOlderThanTheAttributionWindow() {
        val referrer = user(1L, "winged004")
        val invitee = user(2L, "veteran", createdDaysAgo = 30)
        given(referralCodeRepository.findByCode("WINGED004"))
            .willReturn(ReferralCode(user = referrer, code = "WINGED004"))
        given(referralRepository.findByInviteeId(2L)).willReturn(null)

        assertThatThrownBy { service.attribute(invitee, "WINGED004") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("window has closed")

        verify(referralRepository, never()).save(nn(any(Referral::class.java)))
    }

    @Test
    fun activationStampsTheRewardAndTheClearingDeadline() {
        val referral = Referral(
            referrer = user(1L, "winged004"),
            invitee = user(2L, "newbie"),
            code = "WINGED004",
            status = ReferralStatus.JOINED,
        )
        given(referralRepository.findByInviteeId(2L)).willReturn(referral)
        stubReferralSave()

        service.recordPaidGameFinished(2L)

        val saved = ArgumentCaptor.forClass(Referral::class.java)
        verify(referralRepository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(ReferralStatus.ACTIVE)
        assertThat(saved.value.rewardAmount).isEqualByComparingTo(BigDecimal("5.00"))
        assertThat(saved.value.activatedAt).isNotNull()
        // Stamped from the configured window, not computed at read time.
        assertThat(saved.value.availableAt).isAfter(saved.value.activatedAt)
    }

    @Test
    fun theActivationIsPublishedWithTheMomentItWasStamped() {
        // A per-day sponsor mission keys its period by this, not by when the
        // event is delivered, which can be after midnight (EG-545).
        val referral =
            Referral(
                referrer = user(1L, "winged004"),
                invitee = user(2L, "newbie"),
                code = "WINGED004",
                status = ReferralStatus.JOINED,
            )
        given(referralRepository.findByInviteeId(2L)).willReturn(referral)
        stubReferralSave()

        service.recordPaidGameFinished(2L)

        val saved = ArgumentCaptor.forClass(Referral::class.java)
        verify(referralRepository).save(nn(saved.capture()))
        val event = ArgumentCaptor.forClass(com.playchess2earn.chess.shared.event.ReferralActivatedEvent::class.java)
        verify(eventPublisher).publishEvent(nn(event.capture()))
        assertThat(event.value.occurredAt).isEqualTo(saved.value.activatedAt!!.time)
    }

    @Test
    fun aSecondPaidGameDoesNotAccrueAgain() {
        // saveGame re-runs for every rematch round on an already-terminal game,
        // so this is the guard that keeps one friend worth one reward.
        val active = Referral(
            referrer = user(1L, "winged004"),
            invitee = user(2L, "newbie"),
            code = "WINGED004",
            status = ReferralStatus.ACTIVE,
            rewardAmount = BigDecimal("5.00"),
        )
        given(referralRepository.findByInviteeId(2L)).willReturn(active)

        service.recordPaidGameFinished(2L)

        verify(referralRepository, never()).save(nn(any(Referral::class.java)))
    }

    @Test
    fun aPaidGameByANonInviteeIsANoOp() {
        given(referralRepository.findByInviteeId(7L)).willReturn(null)

        service.recordPaidGameFinished(7L)

        verify(referralRepository, never()).save(nn(any(Referral::class.java)))
    }

    @Test
    fun recordsAFirstVisit() {
        given(referralCodeRepository.existsByCode("WINGED004")).willReturn(true)
        given(referralVisitRepository.existsByCodeAndVisitorKey(anyString(), anyString())).willReturn(false)

        service.recordVisit("WINGED004", "203.0.113.1", "Mozilla/5.0")

        val saved = ArgumentCaptor.forClass(ReferralVisit::class.java)
        verify(referralVisitRepository).save(nn(saved.capture()))
        assertThat(saved.value.code).isEqualTo("WINGED004")
        // Salted digest, not the address itself.
        assertThat(saved.value.visitorKey).hasSize(64).doesNotContain("203.0.113.1")
    }

    @Test
    fun doesNotRecordARepeatVisitFromTheSameDevice() {
        given(referralCodeRepository.existsByCode("WINGED004")).willReturn(true)
        given(referralVisitRepository.existsByCodeAndVisitorKey(anyString(), anyString())).willReturn(true)

        service.recordVisit("WINGED004", "203.0.113.1", "Mozilla/5.0")

        verify(referralVisitRepository, never()).save(nn(any(ReferralVisit::class.java)))
    }

    @Test
    fun doesNotRecordAVisitForAnUnknownCode() {
        given(referralCodeRepository.existsByCode("NOPE")).willReturn(false)

        service.recordVisit("NOPE", "203.0.113.1", "Mozilla/5.0")

        verify(referralVisitRepository, never()).save(nn(any(ReferralVisit::class.java)))
    }

    @Test
    fun setsLeaderboardPrivacy() {
        val user = user(1L, "winged004")
        given(referralCodeRepository.findByUserId(1L))
            .willReturn(ReferralCode(id = 9L, user = user, code = "WINGED004"))
        stubCodeSave()

        val updated = service.setLeaderboardPrivacy(user, LeaderboardPrivacy.ANON)

        assertThat(updated.leaderboardPrivacy).isEqualTo(LeaderboardPrivacy.ANON)
        assertThat(updated.code).isEqualTo("WINGED004")
        assertThat(updated.id).isEqualTo(9L)
    }
}
