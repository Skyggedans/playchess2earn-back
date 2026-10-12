package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.springframework.transaction.PlatformTransactionManager

/**
 * Rewriting a cluster's membership.
 *
 * The graph rebuild had been failing on every run and saying so in a single
 * warning line, because its scheduler wraps it in `runCatching`: the members are
 * deleted and re-inserted in one transaction, and Hibernate orders a flush by
 * operation type — every insert first, then every delete. For a cluster whose
 * membership had not changed, the new rows therefore collided with the old ones
 * on `uq_account_link_cluster_members` every time.
 */
class AccountLinkGraphRebuildTest {
    private val clusterRepository = mock(AccountLinkClusterRepository::class.java)
    private val memberRepository = mock(AccountLinkClusterMemberRepository::class.java)

    private val service =
        AccountLinkGraphService(
            sourceRepository = mock(AccountLinkSourceRepository::class.java),
            linkRepository = mock(AccountLinkRepository::class.java),
            addressRepository = mock(CollusionAddressRepository::class.java),
            clusterRepository = clusterRepository,
            memberRepository = memberRepository,
            infrastructureRepository = mock(AccountLinkInfrastructureRepository::class.java),
            properties = CollusionProperties(),
            antiCheat = AntiCheatProperties(),
            transactionManager = mock(PlatformTransactionManager::class.java),
        )

    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `the old members are gone from the database before the new ones go in`() {
        val saved = AccountLinkCluster(id = 7L, clusterKey = "k", size = 2)

        given(clusterRepository.findByClusterKey(nn(any(String::class.java)))).willReturn(null)
        given(clusterRepository.save(nn(any(AccountLinkCluster::class.java)))).willReturn(saved)

        service.persistCluster(listOf(1L, 2L), topWeight = 0.9)

        val order = inOrder(memberRepository)

        order.verify(memberRepository).deleteAllByClusterId(7L)
        // The line that makes the difference: without it Hibernate runs the
        // inserts first and the unique constraint rejects them.
        order.verify(memberRepository).flush()
        order.verify(memberRepository, times(2)).save(nn(any(AccountLinkClusterMember::class.java)))
    }
}
