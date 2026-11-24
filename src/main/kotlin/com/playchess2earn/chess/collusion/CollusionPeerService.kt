package com.playchess2earn.chess.collusion

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The accounts the collusion system pairs with a player (EG-815): what a
 * promotion leaves out when it counts games, so that playing a friend's second
 * account fifty times earns nothing.
 *
 * Two sources, both already written by the scans:
 *
 *  - a win-trading finding naming both accounts, unless an admin dismissed it;
 *  - an ACTIVE account-link cluster holding both — the same payout address or
 *    the same session fingerprint, fused above the linking floor. An oversize
 *    or dismissed cluster is left out: those were judged to be infrastructure
 *    (a campus, a carrier NAT) or innocent, and excluding a whole campus from
 *    a promotion would punish exactly the people the call protected.
 *
 * There is no device signal to add: `AccountLinkSource.DEVICE_TOKEN` is
 * declared and never emitted, because `device_tokens` keeps no history of
 * previous owners. Same-IP alone never links (it is corroborating only), so
 * it reaches this list only through a cluster.
 */
@Service
class CollusionPeerService(
    private val peerRepository: CollusionPeerRepository,
) {
    @Transactional(readOnly = true)
    fun peersOf(userId: Long): Set<Long> = peerRepository.peersOf(userId).toSet()
}

/** Bound to [CollusionFinding] only so Spring Data has an entity; the query is native. */
interface CollusionPeerRepository : JpaRepository<CollusionFinding, Long> {
    @Query(
        value = """
        select f.user_b_id from collusion_findings f
         where f.type = 'WIN_TRADING_PAIR' and f.status <> 'DISMISSED'
           and f.user_a_id = :userId and f.user_b_id is not null
        union
        select f.user_a_id from collusion_findings f
         where f.type = 'WIN_TRADING_PAIR' and f.status <> 'DISMISSED'
           and f.user_b_id = :userId and f.user_a_id is not null
        union
        select peer.user_id
          from account_link_cluster_members own
          join account_link_clusters c on c.id = own.cluster_id and c.status = 'ACTIVE'
          join account_link_cluster_members peer on peer.cluster_id = own.cluster_id
         where own.user_id = :userId and peer.user_id <> :userId
        """,
        nativeQuery = true,
    )
    fun peersOf(
        @Param("userId") userId: Long,
    ): List<Long>
}
