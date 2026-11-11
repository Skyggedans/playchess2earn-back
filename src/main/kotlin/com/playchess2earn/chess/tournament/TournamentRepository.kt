package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

interface TournamentRepository :
    JpaRepository<Tournament, String>,
    TournamentRowLock {
    fun findBySlug(slug: String): Tournament?

    /**
     * Scheduled tournaments inside the reminder window that have not been
     * reminded about yet.
     *
     * The `startingNotifiedAt is null` clause is what keeps the reminder to one
     * per tournament across ticks and across nodes; the lower bound keeps a
     * tournament that was created five minutes before it starts — or one the
     * scheduler was down for — from firing a reminder after the fact.
     */
    fun findAllByStatusAndStartsAtBetweenAndStartingNotifiedAtIsNull(
        status: TournamentStatus,
        from: Instant,
        to: Instant,
    ): List<Tournament>

    /**
     * The lobby schedule for one window.
     *
     * The window predicate is an **overlap**, not containment: a tournament that
     * started yesterday and is still running belongs in today's list, and one
     * that starts tonight and runs past midnight belongs in both days.
     *
     * Every filter is null-tolerant so one query serves all of Day / Week /
     * Month and all four dropdowns; each one it does apply lands on a stored
     * column rather than a computed expression, which is why `speed`, `source`
     * and `duration_mins` are denormalised onto the row.
     *
     * The `cast` on `:query` is load-bearing. Every other optional parameter is
     * compared against a typed column, so Postgres infers its type from the
     * other side; `:query` is the only one feeding a string function, and an
     * untyped null there resolves to `bytea` — at which point `lower(bytea)`
     * does not exist and EVERY schedule request fails, not just a search.
     *
     * Private tournaments never appear here — they are reachable only by their
     * invite link.
     *
     * Nor does a house arena that was cancelled for want of players (EG-737):
     * the platform makes one every hour, and a quiet day would otherwise list
     * a column of "Canceled" over the events still to come.
     *
     * `joinedOnly` is checked before the viewer, not after. A guest has joined
     * nothing, so asking for their registrations must return nothing; letting a
     * missing viewer wave the filter through would hand them the whole schedule
     * under a toggle that says "I joined".
     */
    @Query(
        """
        select t from Tournament t
        where t.visibility = com.playchess2earn.chess.tournament.TournamentVisibility.PUBLIC
          and t.startsAt < :to
          and t.endsAt > :from
          and not (
                t.source = com.playchess2earn.chess.tournament.TournamentSource.PLATFORM
                and t.status = com.playchess2earn.chess.tournament.TournamentStatus.CANCELED
              )
          and (:variant is null or t.variant = :variant)
          and (:speed is null or t.speed = :speed)
          and (:source is null or t.source = :source)
          and (:prizeModel is null or t.prizeModel = :prizeModel)
          and (:minDuration is null or t.durationMins >= :minDuration)
          and (:maxDuration is null or t.durationMins <= :maxDuration)
          and (
                :query is null
                or lower(t.name) like lower(concat('%', cast(:query as String), '%'))
              )
          and (
                :joinedOnly = false
                or (
                     :viewerId is not null
                     and exists (
                         select 1 from TournamentPlayer p
                         where p.tournament = t and p.user.id = :viewerId
                     )
                   )
              )
        order by t.startsAt asc, t.id asc
        """,
    )
    fun findSchedule(
        from: Instant,
        to: Instant,
        variant: GameVariant?,
        speed: Speed?,
        source: TournamentSource?,
        prizeModel: TournamentPrizeModel?,
        minDuration: Int?,
        maxDuration: Int?,
        query: String?,
        joinedOnly: Boolean,
        viewerId: Long?,
        pageable: Pageable,
    ): Page<Tournament>

    /**
     * Per-day counts for the month calendar and the week-timeline column heads.
     *
     * Grouped by the day the tournament *starts* — a calendar cell answers "what
     * is on today", which is a start-time question, unlike the schedule list.
     * Native because `date_trunc` has no JPQL equivalent; the projected rows are
     * folded into days by the query service.
     */
    @Query(
        nativeQuery = true,
        value = """
            select date_trunc('day', t.starts_at) as day,
                   t.speed                        as speed,
                   t.time_base_ms                 as timeBaseMs,
                   t.time_increment_ms            as timeIncrementMs,
                   count(*)                       as total,
                   bool_or(t.sponsor_name is not null) as sponsored
            from tournaments t
            where t.visibility = 'PUBLIC'
              and t.starts_at >= :from
              and t.starts_at < :to
            group by 1, 2, 3, 4
            order by 1
        """,
    )
    fun findCalendarBuckets(
        from: Instant,
        to: Instant,
    ): List<TournamentCalendarRow>

    /** Days in the window on which [viewerId] is registered for something. */
    @Query(
        nativeQuery = true,
        value = """
            select distinct date_trunc('day', t.starts_at) as day
            from tournaments t
            join tournament_players p on p.tournament_id = t.id
            where p.user_id = :viewerId
              and t.starts_at >= :from
              and t.starts_at < :to
        """,
    )
    fun findJoinedCalendarDays(
        viewerId: Long,
        from: Instant,
        to: Instant,
    ): List<Instant>

    /**
     * Takes the arena lock of tournament [id] for the rest of the current
     * transaction, or reports that somebody else holds it.
     *
     * The pairing tick and the move out of pairing (`finish`) take it first,
     * so no two of them ever run at once, whatever node they are on and however
     * long one takes. Released only when the transaction ends — it cannot lapse
     * halfway through a tick the way a Redis TTL does.
     *
     * Never waits: a holder may be pairing a whole opening field, and the
     * game sweeps share the realtime scheduler's few threads with the arena's
     * ticks (EG-520). The caller skips instead, and the clock that called it
     * comes round again.
     *
     * An advisory lock and not a row lock on the tournament, so nothing else
     * that writes the row (a result, a peak-viewer count) queues behind a long
     * tick. The two-key form: the single-key space is the schema bootstrap's.
     * Two tournaments whose ids hash alike share a lock, which costs one of
     * them a beat, never a double seat.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        nativeQuery = true,
        value = "select pg_try_advisory_xact_lock(hashtext('tournament-arena'), hashtext(:id))",
    )
    fun tryLockArena(id: String): Boolean

    /**
     * Cluster-safe status change: moves [id] from [expected] to [next] and
     * reports how many rows it touched. Zero means another node got there first,
     * which is the signal to skip rather than to retry.
     */
    /**
     * Raises the high-water mark, never lowers it. Written as one statement
     * because two nodes tick at once: a read-then-write would let the smaller
     * of two concurrent counts land last and erase the larger.
     *
     * Returns the rows touched (0 or 1); 0 means a larger count landed first.
     */
    @IgnorableReturnValue
    @Modifying
    @Query(
        "update Tournament t set t.peakViewers = :watching " +
            "where t.id = :id and t.peakViewers < :watching",
    )
    fun raisePeakViewers(id: String, watching: Int): Int

    @Modifying
    @Query("update Tournament t set t.status = :next where t.id = :id and t.status = :expected")
    fun transition(
        id: String,
        expected: TournamentStatus,
        next: TournamentStatus,
    ): Int

    /**
     * Everything not yet finished.
     *
     * The sweep needs the live tail, not the archive — `findAll` here would load
     * every tournament ever run to re-arm a handful of clocks.
     */
    fun findAllByStatusIn(statuses: Collection<TournamentStatus>): List<Tournament>

    /**
     * A brand's public events, newest first.
     *
     * Ordered by start rather than by status so the query service can group
     * them into live / upcoming / past itself — the boundaries move with the
     * clock, and a database ordering by status would freeze them.
     */
    fun findAllBySponsorIdAndVisibilityOrderByStartsAtDesc(
        sponsorId: Long,
        visibility: TournamentVisibility,
        pageable: Pageable,
    ): List<Tournament>

    /**
     * A brand's events in [status], any visibility, the soonest first and the
     * id breaking a tie: what its campaign builder offers to add (EG-605).
     */
    fun findAllBySponsorIdAndStatusOrderByStartsAtAscIdAsc(
        sponsorId: Long,
        status: TournamentStatus,
        pageable: Pageable,
    ): List<Tournament>

    /** Whether any of [ids] is a youth event: one `exists`, no rows loaded (EG-602). */
    fun existsByIdInAndYouthTrue(ids: Collection<String>): Boolean

    /**
     * How many distinct people have played in a brand's events.
     *
     * This is the honest replacement for the design's "impressions": nothing in
     * this backend counts a render, and this number is exact, non-inflatable
     * and already the third figure in the mockup's own stats strip.
     */
    @Query(
        nativeQuery = true,
        value = """
            select count(distinct p.user_id)
            from tournament_players p
            join tournaments t on t.id = p.tournament_id
            where t.sponsor_id = :sponsorId
        """,
    )
    fun countPlayersReachedBySponsor(sponsorId: Long): Long

    /**
     * Contribution a brand still has held in escrow: the boosts on its events
     * that have not settled yet.
     *
     * Summed from the tournaments rather than from the ledger because the
     * tournament row is where the promise lives — the ledger says what moved,
     * this says what is still committed.
     */
    @Query(
        """
        select coalesce(sum(t.sponsorAmount), 0) from Tournament t
        where t.sponsorId = :sponsorId and t.settledAt is null
        """,
    )
    fun sumOutstandingSponsorBoost(sponsorId: Long): java.math.BigDecimal

    /** Every entry into a brand's events — the same person twice counts twice. */
    @Query(
        nativeQuery = true,
        value = """
            select count(*)
            from tournament_players p
            join tournaments t on t.id = p.tournament_id
            where t.sponsor_id = :sponsorId
        """,
    )
    fun countEntriesBySponsor(sponsorId: Long): Long

    /**
     * A brand's events that somebody's balance funded, with whether that
     * funder also put their own money on the event — see
     * [TournamentQueryService.sponsorLedgerLegs] (EG-610).
     *
     * "Their own money" is the organizer's guaranteed fund or an entry, the
     * two other legs settlement can charge the same person under the event.
     */
    @Query(
        nativeQuery = true,
        value = """
            select t.id as tournamentId, t.name as name, t.sponsor_funder_user_id as funderUserId,
                   ((t.organizer_id = t.sponsor_funder_user_id and t.prize_fund > 0)
                    or exists (select 1 from tournament_players p
                               where p.tournament_id = t.id and p.user_id = t.sponsor_funder_user_id)) as mixed
            from tournaments t
            where t.sponsor_id = :sponsorId and t.sponsor_funder_user_id is not null
        """,
    )
    fun findSponsorLedgerLegs(sponsorId: Long): List<SponsorLedgerLegRow>

    /** [findSponsorLedgerLegs], narrowed to [ids]; an id of another brand's event finds nothing. */
    @Query(
        nativeQuery = true,
        value = """
            select t.id as tournamentId, t.name as name, t.sponsor_funder_user_id as funderUserId,
                   ((t.organizer_id = t.sponsor_funder_user_id and t.prize_fund > 0)
                    or exists (select 1 from tournament_players p
                               where p.tournament_id = t.id and p.user_id = t.sponsor_funder_user_id)) as mixed
            from tournaments t
            where t.sponsor_id = :sponsorId and t.sponsor_funder_user_id is not null and t.id in (:ids)
        """,
    )
    fun findSponsorLedgerLegsIn(
        sponsorId: Long,
        ids: Collection<String>,
    ): List<SponsorLedgerLegRow>

    /** Winner nicknames and avatars for [tournamentIds], for the "won by" line on a brand page. */
    @Query(
        nativeQuery = true,
        value = """
            select p.tournament_id as tournamentId, u.nickname as nickname, u.avatar_url as avatarUrl
            from tournament_players p
            join users u on u.id = p.user_id
            where p.tournament_id in (:tournamentIds) and p.place = 1
        """,
    )
    fun findWinners(tournamentIds: Collection<String>): List<TournamentWinnerRow>

    /** How many tournaments [organizerId] has created since [since] — the per-day create cap. */
    @Query("select count(t) from Tournament t where t.organizer.id = :organizerId and t.createdAt >= :since")
    fun countByOrganizerSince(
        organizerId: Long,
        since: java.util.Date,
    ): Long

    /**
     * Whether the house schedule already has this arena (EG-737): an arena of
     * the platform's is its name and its start.
     */
    fun existsBySourceAndNameAndStartsAt(
        source: TournamentSource,
        name: String,
        startsAt: Instant,
    ): Boolean
}

/** One row of [TournamentRepository.findSponsorLedgerLegs]. */
interface SponsorLedgerLegRow {
    fun getTournamentId(): String

    fun getName(): String

    fun getFunderUserId(): Long

    fun getMixed(): Boolean
}

/** Who won one tournament. */
interface TournamentWinnerRow {
    fun getTournamentId(): String

    fun getNickname(): String

    /** Null when the winner has no avatar. */
    fun getAvatarUrl(): String?
}

/** One `(day, speed, time control)` bucket of the calendar aggregate. */
interface TournamentCalendarRow {
    fun getDay(): Instant

    fun getSpeed(): String

    fun getTimeBaseMs(): Int

    fun getTimeIncrementMs(): Int

    fun getTotal(): Long

    fun getSponsored(): Boolean
}
