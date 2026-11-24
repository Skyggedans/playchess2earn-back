package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.PostgresRepositoryTest
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** Who the collusion system pairs with a player, as a promotion reads it (EG-815). */
class CollusionPeerServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var peers: CollusionPeerRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val service by lazy { CollusionPeerService(peers) }

    private fun pair(
        a: Long,
        b: Long,
        status: CollusionFindingStatus = CollusionFindingStatus.OPEN,
    ) {
        entityManager.persist(CollusionFinding(type = CollusionFindingType.WIN_TRADING_PAIR, userAId = a, userBId = b, status = status))
    }

    private fun cluster(
        key: String,
        status: AccountLinkClusterStatus,
        vararg members: Long,
    ) {
        val cluster = AccountLinkCluster(clusterKey = key, size = members.size, status = status)

        entityManager.persist(cluster)
        members.forEach { entityManager.persist(AccountLinkClusterMember(clusterId = cluster.id!!, userId = it)) }
    }

    @Test
    fun `a win-trading partner is a peer from either side of the pair`() {
        pair(1, 2)
        pair(3, 1, CollusionFindingStatus.CASES_OPENED)
        entityManager.flush()

        assertThat(service.peersOf(1)).containsExactlyInAnyOrder(2L, 3L)
        assertThat(service.peersOf(2)).containsExactly(1L)
    }

    @Test
    fun `a dismissed finding pairs nobody`() {
        pair(1, 2, CollusionFindingStatus.DISMISSED)
        entityManager.flush()

        assertThat(service.peersOf(1)).isEmpty()
    }

    @Test
    fun `an active account-link cluster pairs its members, an oversize or dismissed one does not`() {
        cluster("c1", AccountLinkClusterStatus.ACTIVE, 10, 11, 12)
        cluster("c2", AccountLinkClusterStatus.SUPPRESSED_OVERSIZE, 10, 20)
        cluster("c3", AccountLinkClusterStatus.DISMISSED, 10, 30)
        entityManager.flush()

        assertThat(service.peersOf(10)).containsExactlyInAnyOrder(11L, 12L)
    }
}
