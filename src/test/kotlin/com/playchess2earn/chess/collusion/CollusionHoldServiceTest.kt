package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

/**
 * Whether a payout waits for a human.
 *
 * The cluster clause is the whole reason a cluster exists: money leaving through
 * a linked account is the same money, and holding only the named account while
 * its partner cashes out is a hold in name.
 */
class CollusionHoldServiceTest {
    private val findingRepository = mock(CollusionFindingRepository::class.java)
    private val memberRepository = mock(AccountLinkClusterMemberRepository::class.java)

    private fun service(
        properties: CollusionProperties = CollusionProperties(),
        antiCheat: AntiCheatProperties = AntiCheatProperties(),
    ) = CollusionHoldService(findingRepository, memberRepository, properties, antiCheat)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun open() = nn(eq(CollusionFindingStatus.OPEN))

    private fun noFindings() {
        given(findingRepository.existsByStatusAndUserId(open(), anyLong())).willReturn(false)
        given(findingRepository.existsByStatusAndUserAId(open(), anyLong())).willReturn(false)
        given(findingRepository.existsByStatusAndUserBId(open(), anyLong())).willReturn(false)
    }

    private fun namedByFinding(userId: Long) {
        given(findingRepository.existsByStatusAndUserAId(open(), nn(eq(userId)))).willReturn(true)
    }

    private fun inClusterWith(
        userId: Long,
        peerId: Long,
    ) {
        val membership = AccountLinkClusterMember(clusterId = 11L, userId = userId)
        val peer = AccountLinkClusterMember(clusterId = 11L, userId = peerId)

        given(memberRepository.findAllByUserId(userId)).willReturn(listOf(membership))
        given(memberRepository.findAllByClusterId(11L)).willReturn(listOf(membership, peer))
    }

    @Test
    fun `an account named by an open finding is held`() {
        noFindings()
        namedByFinding(1L)

        assertThat(service().isUnderReview(1L)).isTrue()
    }

    @Test
    fun `an account whose cluster peer is under review is also held`() {
        // Otherwise the hold is trivially defeated: cash out through the other
        // account, which the graph already says is the same person.
        noFindings()
        namedByFinding(2L)
        inClusterWith(1L, 2L)

        assertThat(service().isUnderReview(1L)).isTrue()
    }

    @Test
    fun `an account with nothing against it and no linked peers is not held`() {
        noFindings()

        given(memberRepository.findAllByUserId(1L)).willReturn(emptyList())

        assertThat(service().isUnderReview(1L)).isFalse()
    }

    @Test
    fun `a clean account in a clean cluster is not held`() {
        noFindings()
        inClusterWith(1L, 2L)

        assertThat(service().isUnderReview(1L)).isFalse()
    }

    @Test
    fun `a disabled detector holds nobody`() {
        val off = service(CollusionProperties(enabled = false))

        assertThat(off.isUnderReview(1L)).isFalse()

        verifyNoInteractions(findingRepository)
        verifyNoInteractions(memberRepository)
    }
}
