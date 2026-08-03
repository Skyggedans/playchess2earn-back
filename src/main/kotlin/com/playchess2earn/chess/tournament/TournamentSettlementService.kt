package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.TournamentPrizeWonEvent
import org.springframework.context.ApplicationEventPublisher
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant

/** What one finisher is owed, and where they came. */
data class TournamentPayout(
    val userId: Long,
    val place: Int,
    val amount: BigDecimal,
)

/**
 * Decides what a finished tournament pays and moves the money.
 *
 * The maths is pure and lives in [payoutsFor], so every prize model's split can
 * be proved without a balance in sight. Three invariants hold across all of
 * them: the pot is never over-distributed, the rake is the gap between what
 * players staked and what they are paid rather than a separate house credit,
 * and a tournament that could not fill refunds rather than paying a token
 * winner.
 *
 * Idempotent twice over — `settled_at` here, and MoneyService's own "no escrow
 * left" guard underneath.
 */
@Service
class TournamentSettlementService(
    private val tournamentRepository: TournamentRepository,
    private val playerRepository: TournamentPlayerRepository,
    private val moneyService: MoneyService,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * Settles [tournamentId] if it has not been settled already. Safe to call
     * from the lifecycle tick, the stale sweep and a manual retry alike.
     */
    @Transactional
    fun settle(tournamentId: String) {
        val tournament = tournamentRepository.findById(tournamentId).orElse(null) ?: return

        if (tournament.settledAt != null) return

        val ranked = playerRepository.findRanked(tournamentId, PageRequest.of(0, FIELD_LIMIT)).content

        if (tournament.status.isRefundable || ranked.isEmpty()) {
            refund(tournament)

            return
        }

        pay(tournament, ranked)
    }

    /**
     * The prize ladder, resolved onto the people who actually finished.
     *
     * Pure: no repositories, no balances, no clock. [ranked] must already be in
     * settlement order — points, then tournament performance, then join time —
     * which is the same order the standings show, so what a player watched is
     * what they are paid.
     */
    fun payoutsFor(
        tournament: Tournament,
        ranked: List<TournamentPlayer>,
    ): List<TournamentPayout> {
        val pool = TournamentPrizes.poolFor(tournament, ranked.size.toLong())
        val places = TournamentPrizes.placesFor(tournament, pool)

        return places
            .zip(ranked)
            .map { (place, player) ->
                TournamentPayout(
                    userId = player.user.id!!,
                    place = place.place,
                    amount = place.amount,
                )
            }.filter { it.amount > BigDecimal.ZERO }
    }

    /**
     * A tournament that never really happened. Every escrow goes back
     * untouched — the organizer's deposit and every entry fee alike.
     */
    private fun refund(tournament: Tournament) {
        if (tournament.prizeModel.hasMoney) {
            moneyService.cancelReserve(MoneyService.REF_TOURNAMENT, tournament.id)
        }

        tournamentRepository.save(tournament.copy(settledAt = Instant.now()))
    }

    private fun pay(
        tournament: Tournament,
        ranked: List<TournamentPlayer>,
    ) {
        val payouts = payoutsFor(tournament, ranked)
        val byUser = payouts.associateBy { it.userId }

        // Placements are recorded for everyone, not only the paid — the final
        // standings show where each player came, and a free tournament has no
        // payouts at all.
        ranked.forEachIndexed { index, player ->
            val payout = byUser[player.user.id]

            playerRepository.save(
                player.copy(
                    place = index + 1,
                    prize = payout?.amount ?: BigDecimal.ZERO,
                    paidAt = payout?.let { Instant.now() },
                ),
            )
        }

        if (!tournament.prizeModel.hasMoney) {
            tournamentRepository.save(tournament.copy(settledAt = Instant.now()))

            return
        }

        val total = payouts.fold(BigDecimal.ZERO) { sum, it -> sum.add(it.amount) }
        val pot = TournamentPrizes.poolFor(tournament, ranked.size.toLong())

        if (total > pot) {
            // Refusing outright rather than paying what we can: a split that
            // exceeds the pot is a bug in the ladder, and paying part of it
            // would leave escrow stranded with no way to reconcile it.
            log.error(
                "Refusing to settle tournament {}: payouts {} exceed the pot {}",
                tournament.id,
                total,
                pot,
            )

            return
        }

        moneyService.settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = tournament.id,
            entries = entriesFor(tournament, ranked, total),
            payouts = payouts.associate { it.userId to it.amount },
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
        )

        tournamentRepository.save(tournament.copy(settledAt = Instant.now(), pot = pot))

        payouts.forEach {
            eventPublisher.publishEvent(
                TournamentPrizeWonEvent(
                    userId = it.userId,
                    tournamentId = tournament.id,
                    tournamentName = tournament.name,
                    place = it.place,
                ),
            )
        }
    }

    /**
     * What each user is charged against, as `settlePot` counts it.
     *
     * `settlePot` releases every escrow first and then applies each user's
     * signed net of `payout − entry`, so "entry" is whatever that user is
     * meant to have spent.
     *
     * For a paid-entry event that is the fee they actually paid, and the rake
     * falls out as the gap between the debits and the credits.
     *
     * For a funded one it is the organizer, charged **exactly what was paid
     * out** rather than the whole fund. That is what makes undistributed prize
     * money — fewer finishers than paying places — stay with them, with no
     * separate refund path to get wrong.
     */
    private fun entriesFor(
        tournament: Tournament,
        ranked: List<TournamentPlayer>,
        totalPaid: BigDecimal,
    ): Map<Long, BigDecimal> =
        if (tournament.prizeModel.chargesEntry) {
            ranked
                .filter { it.entryPaid > BigDecimal.ZERO }
                .associate { it.user.id!! to it.entryPaid }
        } else {
            mapOf(tournament.organizer.id!! to totalPaid)
        }

    private companion object {
        val log = LoggerFactory.getLogger(TournamentSettlementService::class.java)

        /** How much of the field settlement reads; well above any real arena. */
        const val FIELD_LIMIT = 2000
    }
}
