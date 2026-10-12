package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import java.util.Date

class KycStandingAdapterTest {
    // The standing rule is the repository's default method; it runs, over the stubs.
    private val kycVerificationRepository = mock(KycVerificationRepository::class.java, CALLS_REAL_METHODS)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private val adapter = KycStandingAdapter(kycVerificationRepository)

    private fun verification(status: KycVerificationStatus) =
        KycVerification(
            id = 7L,
            user = user,
            status = status,
            submittedAt = if (status != KycVerificationStatus.DRAFT) Date() else null,
            decidedAt = if (status in listOf(KycVerificationStatus.APPROVED, KycVerificationStatus.REJECTED)) Date() else null,
        )

    @Test
    fun `an account that never submitted is NOT_STARTED, not null`() {
        // Every caller would otherwise write the same fallback, and one of them
        // would eventually write a different one.
        assertThat(adapter.standingFor(1L).status).isEqualTo(KycStatus.NOT_STARTED)
        assertThat(adapter.standingFor(1L).isVerified).isFalse()
    }

    @Test
    fun `a submission waiting for a person is in review and not verified`() {
        given(kycVerificationRepository.findFirstByUserIdOrderByCreatedAtDescIdDesc(anyLong()))
            .willReturn(verification(KycVerificationStatus.PENDING))

        val standing = adapter.standingFor(1L)

        assertThat(standing.status).isEqualTo(KycStatus.IN_REVIEW)
        assertThat(standing.isVerified).isFalse()
    }

    @Test
    fun `only an approval reads as verified`() {
        given(kycVerificationRepository.findFirstByUserIdAndStatus(anyLong(), nn(any())))
            .willReturn(verification(KycVerificationStatus.APPROVED))

        assertThat(adapter.standingFor(1L).isVerified).isTrue()
    }

    @Test
    fun `a refusal is not verified and is not still in review`() {
        given(kycVerificationRepository.findFirstByUserIdOrderByCreatedAtDescIdDesc(anyLong()))
            .willReturn(verification(KycVerificationStatus.REJECTED))

        val standing = adapter.standingFor(1L)

        assertThat(standing.status).isEqualTo(KycStatus.REJECTED)
        assertThat(standing.isVerified).isFalse()
    }

    @Test
    fun `an approval outranks anything filed after it`() {
        // "Is this account verified" must not depend on the order two rows were
        // written in: the withdrawal allowance stops reading an account's whole
        // history on the strength of that answer.
        given(kycVerificationRepository.findFirstByUserIdAndStatus(anyLong(), nn(any())))
            .willReturn(verification(KycVerificationStatus.APPROVED))
        given(kycVerificationRepository.findFirstByUserIdOrderByCreatedAtDescIdDesc(anyLong()))
            .willReturn(verification(KycVerificationStatus.DRAFT))

        assertThat(adapter.standingFor(1L).isVerified).isTrue()
    }
}
