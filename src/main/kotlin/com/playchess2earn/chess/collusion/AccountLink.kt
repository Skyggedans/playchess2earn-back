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
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.time.Instant

/**
 * Why two accounts might be the same person.
 *
 * [isCorroboratingOnly] marks a source that may never form a link by itself,
 * however many of it accumulate — the populations behind those are enormous and
 * entirely innocent.
 */
enum class AccountLinkSource(
    val title: String,
    val isCorroboratingOnly: Boolean,
) {
    /**
     * The strongest signal available, and the only one allowed to link alone:
     * exchange deposit addresses are issued **per customer**, so a shared payout
     * destination is about as close to a shared bank account as this gets.
     */
    WITHDRAWAL_TO_ADDRESS("Same payout address", false),

    /**
     * Much dirtier than it looks — an exchange hot wallet is the sender for
     * thousands of unrelated customers. Usable only with the degree filter in
     * front of it, and deliberately weighted below the linking floor.
     */
    DEPOSIT_FROM_ADDRESS("Same funding address", false),

    /** Same network address *and* the same browser string. */
    SESSION_IP_UA("Same address and browser", false),

    /**
     * Carrier-grade NAT, universities, offices, one household, one café. Also
     * captured only at sign-in and, by its own documentation, spoofable.
     */
    SESSION_IP("Same network address", true),

    /** Being someone's referral is exactly what the referral programme is for. */
    REFERRAL("Referral relationship", true),

    /**
     * Would rank second after the payout address. Structurally unavailable:
     * `device_tokens` is unique on the token and re-registration overwrites the
     * owner in place, so two accounts can never share a row and no history of
     * previous owners survives. Declared, never emitted.
     */
    DEVICE_TOKEN("Same device", false),
}

/**
 * One reason to believe two accounts belong to the same person.
 *
 * The pair is stored ordered ([userAId] < [userBId]) so the relation is
 * genuinely symmetric — otherwise the unique constraint would happily hold both
 * directions of the same edge.
 *
 * [detailValue] is the shared thing itself — the normalised address, the IP.
 * Kept so an admin can see *why* two accounts were linked rather than being
 * handed a number, and so a link can be re-judged when the same value later
 * turns out to be infrastructure.
 */
@Entity
@Table(
    name = "account_links",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_account_links",
            columnNames = ["user_a_id", "user_b_id", "source", "detail_value"],
        ),
    ],
    indexes = [
        Index(name = "idx_account_links_a", columnList = "user_a_id"),
        Index(name = "idx_account_links_b", columnList = "user_b_id"),
        Index(name = "idx_account_links_detail", columnList = "source, detail_value"),
    ],
)
class AccountLink(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "user_a_id", nullable = false)
    val userAId: Long,
    @Column(name = "user_b_id", nullable = false)
    val userBId: Long,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val source: AccountLinkSource,
    // text: a session fingerprint is `ip|user-agent`, up to 1070 characters
    // now that a session keeps 1024 of its User-Agent (EG-500).
    @Column(name = "detail_value", nullable = false, columnDefinition = "text")
    val detailValue: String = "",
    @Column(nullable = false)
    var weight: Double = 0.0,
    /** How many accounts shared [detailValue] when this edge was last judged. */
    @Column(name = "detail_degree", nullable = false)
    var detailDegree: Int = 0,
    /**
     * Set when the shared value turned out to be infrastructure rather than a
     * person. Kept rather than deleted so "why were these two not linked?" has
     * an answer on disk, and so an admin can reverse the call.
     */
    @Column(nullable = false)
    var suppressed: Boolean = false,
    @Column
    var evidence: String? = null,
    @Column(name = "first_seen_at")
    var firstSeenAt: Instant? = null,
    @Column(name = "last_seen_at")
    var lastSeenAt: Instant? = null,
) : AbstractEntity()

interface AccountLinkRepository : JpaRepository<AccountLink, Long> {
    fun findBySourceAndDetailValue(
        source: AccountLinkSource,
        detailValue: String,
    ): List<AccountLink>

    fun findByUserAIdAndUserBIdAndSourceAndDetailValue(
        userAId: Long,
        userBId: Long,
        source: AccountLinkSource,
        detailValue: String,
    ): AccountLink?

    fun findAllBySuppressedFalse(): List<AccountLink>

    /** The live edges a scan wrote or renewed: what its clusters are built from. */
    fun findAllBySuppressedFalseAndLastSeenAtGreaterThanEqual(scanAt: Instant): List<AccountLink>

    /**
     * Writes every pair of [userIds] for one shared value, in one statement
     * (EG-543): new pairs are inserted, known ones renewed, and either way the
     * pair is live. Returns the pairs written.
     *
     * Replaces a find and a save per pair, each find making Hibernate
     * dirty-check everything the scan had written so far. The pairs come from
     * the ids themselves, ordered `a < b` as the table's CHECK wants, and the
     * ids travel as one comma-separated parameter whatever the group's size.
     * The row id comes from the entity's own sequence, as Hibernate's would:
     * the column's BIGSERIAL default exists only on migrated databases.
     */
    @Modifying
    @Query(
        value = """
        insert into account_links
            (id, user_a_id, user_b_id, source, detail_value, weight, detail_degree, suppressed, evidence,
             first_seen_at, last_seen_at, created_at, updated_at)
        select nextval('account_links_seq'), a.id, b.id, :source, :detailValue, :weight, :degree, false, :evidence,
               :seenAt, :seenAt, :seenAt, :seenAt
        from unnest(cast(string_to_array(:userIds, ',') as bigint[])) as a(id)
        join unnest(cast(string_to_array(:userIds, ',') as bigint[])) as b(id) on a.id < b.id
        on conflict (user_a_id, user_b_id, source, detail_value) do update
        set weight = excluded.weight,
            detail_degree = excluded.detail_degree,
            suppressed = false,
            evidence = excluded.evidence,
            last_seen_at = excluded.last_seen_at,
            updated_at = excluded.updated_at
        """,
        nativeQuery = true,
    )
    fun upsertPairs(
        source: String,
        detailValue: String,
        userIds: String,
        weight: Double,
        degree: Int,
        evidence: String,
        seenAt: Instant,
    ): Int

    /**
     * Suppresses every live pair resting on one value, in one statement: what a
     * scan does once that value has turned out to be infrastructure (EG-543).
     *
     * Returns how many pairs it put down.
     */
    @Modifying
    @Query(
        value = """
        update account_links
        set suppressed = true, detail_degree = :degree, evidence = :evidence, updated_at = now()
        where source = :source and detail_value = :detailValue and not suppressed
        """,
        nativeQuery = true,
    )
    fun suppressAll(
        source: String,
        detailValue: String,
        degree: Int,
        evidence: String,
    ): Int

    fun findAllByUserAIdOrUserBId(
        userAId: Long,
        userBId: Long,
    ): List<AccountLink>
}
