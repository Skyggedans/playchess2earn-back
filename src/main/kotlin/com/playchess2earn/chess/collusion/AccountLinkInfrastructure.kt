package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant

/**
 * A sign-in value shared by more accounts than its source's degree cap (EG-543).
 *
 * The session sources' counterpart of [CollusionAddress]. A network address, or
 * an address and a browser string, that this many accounts share is a NAT — an
 * office, a campus, a carrier — and not a person, so the graph writes no pair
 * for it. This row is what is left on disk to answer "why were these two not
 * linked?", and it goes away once the value is back under the cap.
 *
 * No admin override, unlike an address: unsuppressing a carrier's NAT would
 * bring back the N(N−1)/2 pairs this exists to avoid.
 */
@Entity
@Table(
    name = "account_link_infrastructure",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_account_link_infrastructure", columnNames = ["source", "detail_value"]),
    ],
)
class AccountLinkInfrastructure(
    /** Identity: the row is written by a native upsert that names no id. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val source: AccountLinkSource,
    /** The IP, or `ip|user-agent` — up to 1070 characters, hence text (EG-500). */
    @Column(name = "detail_value", nullable = false, columnDefinition = "text")
    val detailValue: String,
    /** Accounts that shared it at the last scan. */
    @Column(nullable = false)
    var degree: Int = 0,
    @Column(name = "first_seen_at")
    var firstSeenAt: Instant? = null,
    @Column(name = "last_seen_at")
    var lastSeenAt: Instant? = null,
) : AbstractEntity()

interface AccountLinkInfrastructureRepository : JpaRepository<AccountLinkInfrastructure, Long> {
    /**
     * Marks [detailValue] as infrastructure, or renews the mark.
     *
     * An upsert, so a value marked by every scan keeps one row and the time it
     * was first seen over the cap.
     */
    @Modifying
    @Query(
        value = """
        insert into account_link_infrastructure
            (source, detail_value, degree, first_seen_at, last_seen_at, created_at, updated_at)
        values (:source, :detailValue, :degree, :seenAt, :seenAt, :seenAt, :seenAt)
        on conflict (source, detail_value) do update
        set degree = excluded.degree, last_seen_at = excluded.last_seen_at, updated_at = excluded.updated_at
        """,
        nativeQuery = true,
    )
    fun mark(
        source: String,
        detailValue: String,
        degree: Int,
        seenAt: Instant,
    )

    /** Drops the marks a scan did not renew: those values are back under the cap, or gone. */
    @Modifying
    @Query(value = "delete from account_link_infrastructure where last_seen_at < :scanAt", nativeQuery = true)
    fun unmarkUnseenSince(scanAt: Instant)
}
