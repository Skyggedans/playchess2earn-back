package com.playchess2earn.chess.money

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.util.Date

interface BalanceTransactionRepository : JpaRepository<BalanceTransaction, Long> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<BalanceTransaction>

    fun findAllByReferenceTypeAndReferenceId(
        referenceType: String,
        referenceId: String,
    ): List<BalanceTransaction>

    /**
     * Signed sum of [types] since [since]. `coalesce` so a user with no
     * transactions sums to zero rather than null — the same shape as
     * `CryptoWithdrawalRepository.sumAmountUsdSince`.
     *
     * Which types to pass is the caller's decision and a load-bearing one:
     * `GAME_RESERVE` and `GAME_RESERVE_RELEASE` are escrow moves, not
     * settlement, and including them would read as a loss the moment a stake is
     * posted and as even once it settles.
     */
    @Query(
        """
        select coalesce(sum(t.amount), 0)
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types and t.createdAt >= :since
        """,
    )
    fun sumAmountSince(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        @Param("since") since: Date,
    ): BigDecimal

    /**
     * Signed sum of [types] over all time — [sumAmountSince]'s twin, without a
     * sentinel epoch at the call site.
     *
     * Which types to pass is the caller's decision on exactly the same terms;
     * see [sumAmountSince]. Served by `idx_balance_transactions_user` on its
     * leading column.
     */
    @Query(
        """
        select coalesce(sum(t.amount), 0)
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types
        """,
    )
    fun sumAmountByType(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
    ): BigDecimal

    /**
     * One cursor page of a user's ledger, newest first — [before] exclusive, or
     * the newest page when it is null.
     *
     * A cursor rather than an offset because the caller merges this with other
     * sources: an offset would slide as new rows land at the head. Paged rather
     * than filtered in memory because a heavy account's ledger is unbounded and
     * this endpoint is public.
     *
     * The cursor-less first page is [findByTypeNewest], a second query rather
     * than a null parameter here: an untyped `? is null` leaves Postgres unable
     * to infer the parameter's type, and a far-future sentinel is worse still —
     * `Date(Long.MAX_VALUE)` is year 292278994, which Postgres rejects with
     * "timestamp out of range".
     */
    @Query(
        """
        select t
        from BalanceTransaction t
        where t.user.id = :userId
          and t.type in :types
          and t.createdAt < :before
        order by t.createdAt desc
        """,
    )
    fun findByTypeBefore(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        @Param("before") before: Date,
        pageable: Pageable,
    ): List<BalanceTransaction>

    /** The newest page — see [findByTypeBefore] for why this is its own query. */
    @Query(
        """
        select t
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types
        order by t.createdAt desc
        """,
    )
    fun findByTypeNewest(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        pageable: Pageable,
    ): List<BalanceTransaction>

    /**
     * The references this user still has money escrowed against — one row per
     * (referenceType, referenceId) whose reserves outweigh its releases.
     *
     * Reserves are written negative and releases positive, so a still-held
     * reference sums below zero and a settled one sums to exactly zero. Pass
     * only the two escrow types: any settlement row in [types] would drag a
     * closed reference back under zero and count a finished game as live.
     *
     * The balance row stays the authority on the amount; this only answers how
     * many stakes that amount is spread across.
     */
    @Query(
        """
        select t.referenceId
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types and t.referenceId is not null
        group by t.referenceType, t.referenceId
        having sum(t.amount) < 0
        """,
    )
    fun findOpenEscrowReferences(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
    ): List<String>

    @Query(
        """
        select count(t)
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types and t.createdAt >= :since
        """,
    )
    fun countSince(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        @Param("since") since: Date,
    ): Long

    /**
     * The rows of [types] that match one of the legs exactly — reference type,
     * reference id and user — newest first, [limit] of them after [offset].
     *
     * The legs travel as three parallel comma-separated lists, zipped back
     * into rows by a multi-argument `unnest`: one query and three parameters
     * whatever the number of legs, where an OR per leg would grow the SQL and
     * the parameter list with every campaign a brand ever ran. Each leg is
     * then joined on `idx_balance_transactions_reference` (reference type,
     * reference id), with the user and the type checked on the few rows that
     * index finds. The order is `created_at`, the id breaking ties only
     * (EG-513).
     *
     * Paged by keyset, not by offset: `after` is the (time, id) of the last
     * row the caller saw, and the row pair comparison matches the sort exactly
     * — so a row written above the window while somebody is reading cannot
     * push a row they have already seen back onto the next page, and a row
     * leaving it cannot hide one (EG-633). Both arguments are cast, because a
     * first page binds them as nulls and Postgres will not infer a type for a
     * parameter it only ever sees in a comparison.
     *
     * `afterAt` is a [Timestamp] and not an [Instant] on purpose. `created_at`
     * is a `timestamp without time zone` holding what the driver wrote through
     * the JVM's own zone; an `Instant` binds as UTC, which on a machine east of
     * it reads as an hour before every row in the table, and the comparison
     * then matches nothing at all — a second page that is silently empty
     * rather than an error. Going back through [Timestamp] is the exact
     * inverse of how the column is read into [LedgerEntry.at].
     */
    @Query(
        nativeQuery = true,
        value = """
            select t.id as id, t.created_at as at, t.user_id as userId, u.nickname as nickname, t.type as type,
                   t.amount as amount, t.reference_type as referenceType, t.reference_id as referenceId
            from unnest(
                     string_to_array(:referenceTypes, ','),
                     string_to_array(:referenceIds, ','),
                     cast(string_to_array(:userIds, ',') as bigint[])
                 ) as leg(reference_type, reference_id, user_id)
            join balance_transactions t
              on t.reference_type = leg.reference_type
             and t.reference_id = leg.reference_id
             and t.user_id = leg.user_id
            join users u on u.id = t.user_id
            where t.type in (:types)
              and (
                    cast(:afterId as bigint) is null
                 or (t.created_at, t.id) < (cast(:afterAt as timestamp), cast(:afterId as bigint))
              )
            order by t.created_at desc, t.id desc
            limit :limit
        """,
    )
    fun findByLegs(
        @Param("referenceTypes") referenceTypes: String,
        @Param("referenceIds") referenceIds: String,
        @Param("userIds") userIds: String,
        @Param("types") types: Collection<String>,
        @Param("afterAt") afterAt: Timestamp?,
        @Param("afterId") afterId: Long?,
        @Param("limit") limit: Int,
    ): List<LedgerEntryRow>
}

/** One row of [BalanceTransactionRepository.findByLegs], before it becomes a [LedgerEntry]. */
interface LedgerEntryRow {
    fun getId(): Long

    fun getAt(): Instant

    fun getUserId(): Long

    fun getNickname(): String

    fun getType(): String

    fun getAmount(): BigDecimal

    fun getReferenceType(): String

    fun getReferenceId(): String
}
