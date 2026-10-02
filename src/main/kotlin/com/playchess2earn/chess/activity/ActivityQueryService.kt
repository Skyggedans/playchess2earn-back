package com.playchess2earn.chess.activity

import com.playchess2earn.chess.activity.dto.ActivityEventDto
import com.playchess2earn.chess.activity.dto.ActivityGameCountsDto
import com.playchess2earn.chess.activity.dto.ActivityKind
import com.playchess2earn.chess.game.GameHistoryService
import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.reputation.ReputationQueryService
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.TournamentRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * The profile's activity feed, composed from what already happened elsewhere.
 *
 * Its own module rather than a home inside one of its sources: `money` cannot
 * own it (`game -> money` exists, so `money -> game` is a cycle) and `trophy`
 * should not. A fresh top-level package is a Modulith module with no reverse
 * edges by construction — nothing will ever depend on it, so it may read from
 * `game`, `money`, `reputation`, `tournament` and `user` freely.
 *
 * Trophies are deliberately not a source: `TrophyProgress` records only
 * `computedAt` — when the sweeper last ran — so a trophy row would re-date
 * itself on every sweep. Putting them in the feed needs a `trophy_awards`
 * table first; faking it with the sweep timestamp would be worse than leaving
 * them out.
 *
 * Referrals need no source of their own either: a paid referral IS a
 * `REFERRAL_BONUS` ledger row.
 */
@Service
class ActivityQueryService(
    private val balanceTransactionRepository: BalanceTransactionRepository,
    private val reputationQueryService: ReputationQueryService,
    private val gameHistoryService: GameHistoryService,
    private val tournamentRepository: TournamentRepository,
) {
    /**
     * One page, newest first, of everything [userId] did that [viewerId] may see.
     *
     * Cursor-paged rather than offset-paged: the sources are merged after the
     * fact, so an offset silently skips rows as new ones land at the head.
     * [before] is exclusive.
     */
    @Transactional(readOnly = true)
    fun feed(
        userId: Long,
        viewerId: Long?,
        before: Long?,
        limit: Int,
    ): List<ActivityEventDto> {
        val isOwner = viewerId != null && viewerId == userId
        val cursor = before ?: Long.MAX_VALUE
        val size = limit.coerceIn(1, MAX_LIMIT)

        val events =
            ledgerEvents(userId, isOwner, before, size) + reputationEvents(userId) + gameEvents(userId, isOwner)

        return events
            .filter { it.at < cursor }
            .sortedWith(compareByDescending<ActivityEventDto> { it.at }.thenByDescending { it.id })
            .take(size)
    }

    /**
     * Money movements worth a row.
     *
     * `GAME_WIN` is NOT among them: the day's play is already one
     * [ActivityKind.GAMES_PLAYED] row carrying that day's net, and listing both
     * would report the same money twice.
     */
    private fun ledgerEvents(
        userId: Long,
        isOwner: Boolean,
        before: Long?,
        size: Int,
    ): List<ActivityEventDto> {
        val visible = if (isOwner) LEDGER_KINDS.keys else LEDGER_KINDS.keys.filter { LEDGER_KINDS[it] in PUBLIC_KINDS }

        if (visible.isEmpty()) return emptyList()

        // Cursor and limit pushed into the query, not applied after the fact: a
        // heavy account's ledger has no ceiling and this endpoint is public.
        // `size` rows is enough — the merge can only ever take `size` in total.
        val page = PageRequest.of(0, size)

        // Two queries rather than a sentinel cursor: `Date(Long.MAX_VALUE)` is
        // year 292278994 and Postgres refuses it, so the first page — the only
        // page most callers ever ask for — would always fail.
        val rows =
            if (before == null) {
                balanceTransactionRepository.findByTypeNewest(userId, visible, page)
            } else {
                balanceTransactionRepository.findByTypeBefore(userId, visible, Date(before), page)
            }

        val tournamentNames = tournamentNamesFor(rows)

        return rows.map { row ->
            val kind = LEDGER_KINDS.getValue(row.type)
            val isTournament = kind == ActivityKind.TOURNAMENT_PRIZE

            ActivityEventDto(
                id = "${kind.name}:${row.id}",
                kind = kind,
                at = row.createdAt?.time ?: 0L,
                // A visitor sees THAT a tournament was won, never for how much:
                // the standings and the prize table are public, the payout is
                // not. Absent, not zeroed.
                amountUsd = if (isOwner) row.amount else null,
                subjectName = if (isTournament) tournamentNames[row.referenceId] else null,
                targetId = if (isTournament) row.referenceId else null,
            )
        }
    }

    private fun tournamentNamesFor(rows: List<BalanceTransaction>): Map<String, String> {
        val ids =
            rows
                .filter { it.type == BalanceTxType.TOURNAMENT_WIN && it.referenceType == MoneyService.REF_TOURNAMENT }
                .mapNotNull { it.referenceId }
                .distinct()

        if (ids.isEmpty()) return emptyMap()

        return tournamentRepository.findAllById(ids).associate { it.id to it.name }
    }

    /**
     * Public in full: `/user/{id}/reputation/events` already is.
     *
     * Read whole and filtered here, unlike the ledger: reputation events are
     * written by moderation and abandonment, so they are bounded by orders of
     * magnitude, and this is the same list the reputation tab already loads.
     */
    private fun reputationEvents(userId: Long): List<ActivityEventDto> =
        reputationQueryService.getEvents(userId).map { event ->
            ActivityEventDto(
                id = "${ActivityKind.REPUTATION.name}:${event.id}",
                kind = ActivityKind.REPUTATION,
                at = event.createdAt,
                reputationDelta = event.delta,
                targetId = event.gameId,
            )
        }

    /**
     * A day of play per speed, not a row per round.
     *
     * Bucketed by the UTC calendar day and keyed on the day's LAST game, so a
     * bucket's position never moves and the cursor cannot split one across two
     * pages — which a per-game timestamp would do the moment a day straddled a
     * page boundary.
     *
     * Read whole, because a day's bucket needs every game in that day and the
     * profile's Games tab already loads exactly this list. Doing the rollup in
     * SQL (`group by day, speed`) is the follow-up when a single account's
     * history makes it worth a bespoke query.
     */
    private fun gameEvents(
        userId: Long,
        isOwner: Boolean,
    ): List<ActivityEventDto> =
        gameHistoryService
            .history(userId)
            .groupBy { day(it.playedAt) to it.speed }
            .map { (bucket, games) -> gameBucket(bucket.first, bucket.second, games, isOwner) }

    private fun gameBucket(
        day: String,
        speed: Speed,
        games: List<GameHistoryDto>,
        isOwner: Boolean,
    ): ActivityEventDto {
        // An annulled round is played but nobody's result (EG-445), so losses
        // are counted, not inferred from what the wins and draws leave over.
        val decided = games.filterNot { it.annulled }
        val wins = decided.count { it.winnerSide != null && it.winnerSide == it.side }
        val draws = decided.count { it.winnerSide == null }
        val losses = decided.count { it.winnerSide != null && it.winnerSide != it.side }

        return ActivityEventDto(
            id = "${ActivityKind.GAMES_PLAYED.name}:$day:${speed.name}",
            kind = ActivityKind.GAMES_PLAYED,
            at = games.maxOf { it.playedAt },
            amountUsd = if (isOwner) games.fold(BigDecimal.ZERO) { sum, game -> sum + game.money } else null,
            ratingDelta = games.sumOf { it.ratingDelta },
            counts =
                ActivityGameCountsDto(
                    games = games.size,
                    wins = wins,
                    draws = draws,
                    losses = losses,
                    speed = speed,
                ),
        )
    }

    private fun day(epochMillis: Long): String =
        Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC).toLocalDate().toString()

    private companion object {
        const val MAX_LIMIT = 100

        val LEDGER_KINDS =
            mapOf(
                BalanceTxType.TOURNAMENT_WIN to ActivityKind.TOURNAMENT_PRIZE,
                BalanceTxType.REFERRAL_BONUS to ActivityKind.REFERRAL_BONUS,
                BalanceTxType.MISSION_REWARD to ActivityKind.MISSION_REWARD,
                BalanceTxType.FAIRPLAY_REFUND to ActivityKind.FAIRPLAY_REFUND,
                BalanceTxType.CRYPTO_DEPOSIT to ActivityKind.DEPOSIT,
            )

        /**
         * What a visitor may see happened at all.
         *
         * A tournament win is already public — the standings say who placed
         * where. What somebody was paid, what they were referred for, what a
         * mission gave them and what they deposited are not, so those rows do
         * not appear for a visitor in any form.
         */
        val PUBLIC_KINDS = setOf(ActivityKind.TOURNAMENT_PRIZE)
    }
}
