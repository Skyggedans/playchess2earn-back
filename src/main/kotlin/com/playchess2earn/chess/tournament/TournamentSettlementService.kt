package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.TournamentPrizeWonEvent
import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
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
    private val broadcaster: TournamentBroadcaster,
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
        val places = TournamentPrizes.placesFor(tournament, pool, ranked.size.toLong())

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
     * How much of the brand's contribution actually reached a filled place.
     *
     * Pure, and zipped exactly as [payoutsFor] zips, so the two can never
     * disagree about which places were filled. Whatever this does not cover is
     * what comes back to the brand — there is no separate refund path to get
     * wrong, because `settlePot` releases the whole hold first and only then
     * charges this much of it.
     */
    fun sponsorPaidFor(
        tournament: Tournament,
        ranked: List<TournamentPlayer>,
    ): BigDecimal {
        if (tournament.sponsorAmount <= BigDecimal.ZERO) return BigDecimal.ZERO

        val pool = TournamentPrizes.poolFor(tournament, ranked.size.toLong())

        return TournamentPrizes
            .placesFor(tournament, pool, ranked.size.toLong())
            .zip(ranked)
            .filter { (place, _) -> place.amount > BigDecimal.ZERO }
            .fold(BigDecimal.ZERO) { sum, (place, _) -> sum.add(place.sponsorBoost) }
            .setScale(2, java.math.RoundingMode.HALF_UP)
    }

    /**
     * A tournament that never really happened. Every escrow goes back
     * untouched — the organizer's deposit, every entry fee, and the brand's
     * contribution alike.
     *
     * The brand's money is escrowed whatever the prize model, so the release
     * cannot be conditioned on [TournamentPrizeModel.hasMoney]. It used to be,
     * and a cancelled FREE event with a boost left the hold in place forever
     * with `settled_at` already stamped — past the reach of any sweep.
     */
    private fun refund(tournament: Tournament) {
        val boost = tournament.sponsorAmount

        if (tournament.prizeModel.hasMoney || boost > BigDecimal.ZERO) {
            // Whether the ledger moved: false when enforcement is off or on a
            // re-run that finds nothing held, and neither changes what follows.
            val _ = moneyService.cancelReserve(MoneyService.REF_TOURNAMENT, tournament.id)
        }

        tournamentRepository.save(tournament.copy(settledAt = Instant.now()))

        publishSponsorSettled(tournament, paid = BigDecimal.ZERO, refunded = boost)
    }

    private fun pay(
        tournament: Tournament,
        ranked: List<TournamentPlayer>,
    ) {
        val payouts = payoutsFor(tournament, ranked)
        val byUser = payouts.associateBy { it.userId }

        // A brand's contribution is real money on a real balance, so an event
        // with a boost pays out even under a prize model that otherwise would
        // not. Reading only `hasMoney` here is what left a boosted FREE event
        // holding escrow forever.
        val paysMoney = tournament.prizeModel.hasMoney || tournament.sponsorAmount > BigDecimal.ZERO

        // Placements are recorded for everyone, not only the paid — the final
        // standings show where each player came, and a free tournament has no
        // payouts at all. `paidAt` is stamped only when something was actually
        // paid: it used to be written before the early return below, telling
        // players they had been paid a prize that never moved.
        val results =
            ranked.mapIndexed { index, player ->
                val payout = byUser[player.user.id].takeIf { paysMoney }

                playerRepository.save(
                    player.copy(
                        place = index + 1,
                        prize = payout?.amount ?: BigDecimal.ZERO,
                        paidAt = payout?.let { Instant.now() },
                    ),
                )
            }

        if (!paysMoney) {
            tournamentRepository.save(tournament.copy(settledAt = Instant.now()))

            publishSettled(tournament.id, results)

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

        val entries = entriesFor(tournament, ranked, total)
        val sponsorPaid = sponsorPaidFor(tournament, ranked)

        moneyService.settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = tournament.id,
            entries = entries,
            payouts = payouts.associate { it.userId to it.amount },
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
            types = sponsorTypeOverride(tournament, entries, sponsorPaid),
        )

        tournamentRepository.save(tournament.copy(settledAt = Instant.now(), pot = pot))

        publishSponsorSettled(
            tournament,
            paid = sponsorPaid,
            refunded = tournament.sponsorAmount.subtract(sponsorPaid),
        )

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

        publishSettled(tournament.id, results)
    }

    /**
     * Tells every finisher where they came and what it paid.
     *
     * Deliberately called from two places rather than from inside the loop that
     * writes the places, though that would be shorter. A paid tournament can
     * still refuse to settle above — a ladder that exceeds the pot returns
     * without paying anyone — and an announcement sent from the loop would have
     * outrun the money. The same mistake `paidAt` made once, for the same
     * reason, which is why the comment above it exists.
     *
     * Not called from [refund] at all: a cancelled event has no places, so the
     * frame would have to invent one.
     */
    private fun publishSettled(
        tournamentId: String,
        results: List<TournamentPlayer>,
    ) {
        results.forEach {
            broadcaster.publishSettled(
                userId = it.user.id ?: return@forEach,
                tournamentId = tournamentId,
                rank = it.place ?: return@forEach,
                points = it.points,
                isOnFire = it.onFire,
                prize = it.prize,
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
     *
     * A brand's contribution is charged to whoever was billing when the event
     * was created, and only for the part of it that reached a filled place. It
     * is **added** to whatever that person already owes rather than replacing
     * it, because the billing member may be the organizer — overwriting would
     * leave the prize fund uncharged, and a separate entry would charge them
     * twice for the same event.
     */
    fun entriesFor(
        tournament: Tournament,
        ranked: List<TournamentPlayer>,
        totalPaid: BigDecimal,
    ): Map<Long, BigDecimal> {
        val sponsorPaid = sponsorPaidFor(tournament, ranked)
        val base = totalPaid.subtract(sponsorPaid)

        val entries: MutableMap<Long, BigDecimal> =
            if (tournament.prizeModel.chargesEntry) {
                ranked
                    .filter { it.entryPaid > BigDecimal.ZERO }
                    .associate { it.user.id!! to it.entryPaid }
                    .toMutableMap()
            } else if (base > BigDecimal.ZERO) {
                mutableMapOf(tournament.organizer.id!! to base)
            } else {
                mutableMapOf()
            }

        val funderId = tournament.sponsorFunderUserId

        if (funderId != null && sponsorPaid > BigDecimal.ZERO) {
            entries[funderId] = (entries[funderId] ?: BigDecimal.ZERO).add(sponsorPaid)
        }

        return entries
    }

    /**
     * Labels the brand's ledger row `SPONSORSHIP_SPEND` instead of
     * `TOURNAMENT_LOSS`, which is what a brand would otherwise read on a paid
     * dashboard about an event it never entered.
     *
     * Applied only when the funder owes nothing else. A billing member who is
     * also the organizer nets to a single row, and one row cannot carry two
     * types — so it keeps the tournament label, which is the truer of the two
     * for somebody who did both.
     */
    private fun sponsorTypeOverride(
        tournament: Tournament,
        entries: Map<Long, BigDecimal>,
        sponsorPaid: BigDecimal,
    ): Map<Long, BalanceTxType> {
        val funderId = tournament.sponsorFunderUserId ?: return emptyMap()

        if (sponsorPaid <= BigDecimal.ZERO) return emptyMap()
        if ((entries[funderId] ?: BigDecimal.ZERO) > sponsorPaid) return emptyMap()

        return mapOf(funderId to BalanceTxType.SPONSORSHIP_SPEND)
    }

    /**
     * Tells `sponsor` what became of the contribution, once the money has
     * already moved. It writes the receipt down; it does not decide it.
     */
    private fun publishSponsorSettled(
        tournament: Tournament,
        paid: BigDecimal,
        refunded: BigDecimal,
    ) {
        val sponsorId = tournament.sponsorId ?: return
        val funderId = tournament.sponsorFunderUserId ?: return

        if (tournament.sponsorAmount <= BigDecimal.ZERO) return

        eventPublisher.publishEvent(
            TournamentSponsorSettledEvent(
                tournamentId = tournament.id,
                sponsorId = sponsorId,
                // The snapshot on the row, not a lookup: it is what the event
                // actually ran under, and it is already here.
                sponsorSlug = tournament.sponsorSlug.orEmpty(),
                sponsorName = tournament.sponsorName.orEmpty(),
                funderUserId = funderId,
                boostPromised = tournament.sponsorAmount.setScale(2, java.math.RoundingMode.HALF_UP),
                boostPaid = paid.setScale(2, java.math.RoundingMode.HALF_UP),
                boostRefunded = refunded.setScale(2, java.math.RoundingMode.HALF_UP),
            ),
        )
    }

    private companion object {
        val log = LoggerFactory.getLogger(TournamentSettlementService::class.java)

        /** How much of the field settlement reads; well above any real arena. */
        const val FIELD_LIMIT = 2000
    }
}
