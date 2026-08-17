package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository

enum class AccountLinkClusterStatus {
    ACTIVE,

    /**
     * Too large to be a person. Almost always an infrastructure address that
     * slipped the degree filter — a real multi-accounting ring is small, and a
     * component of two hundred accounts is a bug report rather than a case.
     */
    SUPPRESSED_OVERSIZE,

    /** An admin looked and said no. The detector honours that. */
    DISMISSED,
}

/**
 * A set of accounts the graph believes belong to one person.
 *
 * [clusterKey] is a hash of the sorted member ids, so an unchanged cluster keeps
 * one row across scans rather than accumulating a new one each time — which also
 * means an admin's verdict on it survives the next scan.
 */
@Entity
@Table(
    name = "account_link_clusters",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_account_link_clusters", columnNames = ["cluster_key"]),
    ],
)
class AccountLinkCluster(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "cluster_key", nullable = false)
    val clusterKey: String,
    @Column(nullable = false)
    var size: Int = 0,
    /** The strongest single edge in it — what a reviewer should look at first. */
    @Column(name = "top_weight")
    var topWeight: Double? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    var status: AccountLinkClusterStatus = AccountLinkClusterStatus.ACTIVE,
    @Column(name = "model_version", nullable = false)
    var modelVersion: Int = 0,
) : AbstractEntity()

@Entity
@Table(
    name = "account_link_cluster_members",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_account_link_cluster_members",
            columnNames = ["cluster_id", "user_id"],
        ),
    ],
    indexes = [
        Index(name = "idx_cluster_members_user", columnList = "user_id"),
    ],
)
class AccountLinkClusterMember(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "cluster_id", nullable = false)
    val clusterId: Long,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column
    var nickname: String? = null,
) : AbstractEntity()

interface AccountLinkClusterRepository : JpaRepository<AccountLinkCluster, Long> {
    fun findByClusterKey(clusterKey: String): AccountLinkCluster?

    fun findAllByStatus(status: AccountLinkClusterStatus): List<AccountLinkCluster>
}

interface AccountLinkClusterMemberRepository : JpaRepository<AccountLinkClusterMember, Long> {
    fun findAllByClusterId(clusterId: Long): List<AccountLinkClusterMember>

    fun findAllByUserId(userId: Long): List<AccountLinkClusterMember>

    fun deleteAllByClusterId(clusterId: Long)
}
