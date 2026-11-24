package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/** What one participant is owed, and why. */
data class PuzzlePayout(
    val playerId: Long,
    val userId: Long,
    val amount: BigDecimal,
    val place: Int?,
    val outcome: PuzzlePlayerOutcome,
)

/**
 * Decides what a finished session pays and moves the money.
 *
 * The payout maths is pure and lives in [payoutsFor], so every mode's split can
 * be tested without a balance in sight. Two invariants hold for all of them:
 * the pot is never over-distributed, and the rake is the difference between what
 * players staked and what they are paid — there is no separate house credit.
 *
 * Settlement is idempotent twice over: `settled_at` here, and `MoneyService`'s
 * own "no escrow left" guard underneath.
 */
@Service
class PuzzleSettlementService(
    private val sessionRepository: PuzzleSessionRepository,
    private val playerRepository: PuzzleSessionPlayerRepository,
    private val moneyService: MoneyService,
    private val statsService: PuzzleStatsService,
    private val properties: PuzzleProperties,
    private val fairPlayService: PuzzleFairPlayService,
    private val reviewService: PuzzlePayoutReviewService,
    private val moneyProperties: MoneyProperties,
) {
    /**
     * Settles [sessionId] if it has not been settled already. Safe to call from
     * the move path, the deadline sweeper and a manual retry alike.
     */
    @Transactional
    fun settle(sessionId: String) {
        val session = sessionRepository.findById(sessionId).orElse(null) ?: return

        if (session.settledAt != null) {
            return
        }

        val players = playerRepository.findBySessionId(sessionId)

        if (players.isEmpty()) {
            sessionRepository.save(session.copy(status = PuzzleSessionStatus.CANCELED, settledAt = Instant.now()))

            return
        }

        if (session.status.isRefundable || session.stake.signum() == 0) {
            refund(session, players)

            return
        }

        pay(session, players)
    }

    /**
     * A session that never really happened. The escrow goes back untouched —
     * this is the path `game`'s stale-abandon handling is missing, and the
     * reason a puzzle sweeper must always land here rather than just closing the
     * row.
     */
    private fun refund(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ) {
        if (session.stake.signum() > 0) {
            // The player rows below record REFUNDED either way; a re-run or enforcement off moves nothing.
            val _ = moneyService.cancelReserve(MoneyService.REF_PUZZLE_SESSION, session.id)
        }

        players.forEach { player ->
            playerRepository.save(
                player.copy(
                    outcome = if (session.stake.signum() > 0) PuzzlePlayerOutcome.REFUNDED else player.outcome,
                    finishedAt = player.finishedAt ?: Instant.now(),
                ),
            )
        }

        sessionRepository.save(session.copy(settledAt = Instant.now()))
    }

    private fun pay(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ) {
        val payouts = payoutsFor(session, players)
        val total = payouts.fold(BigDecimal.ZERO) { acc, p -> acc.add(p.amount) }

        // A split that pays out more than was staked would be a house liability
        // nobody funded. Refuse rather than write it.
        if (total > session.pot) {
            log.error(
                "Puzzle session {} would pay {} against a pot of {}; refusing to settle",
                session.id,
                total,
                session.pot,
            )

            return
        }

        val entries = players.mapNotNull { it.user.id?.let { id -> id to session.stake } }.toMap()
        val capped = payouts.map { it.copy(amount = capDaily(session, it)) }
        val held = heldWinnings(session, capped)

        // Winnings wait for the fair-play review (EG-824): a winner settles at
        // their own stake — back on the balance now, no win row — and what
        // they won over it is held until the review credits it. Losses and
        // refunds move exactly as before.
        moneyService.settlePot(
            referenceType = MoneyService.REF_PUZZLE_SESSION,
            referenceId = session.id,
            entries = entries,
            payouts = capped.associate { it.userId to if (it.playerId in held) session.stake else it.amount },
            winType = BalanceTxType.PUZZLE_WIN,
            lossType = BalanceTxType.PUZZLE_LOSS,
        )

        val byPlayer = capped.associateBy { it.playerId }

        players.forEach { player ->
            val payout = player.id?.let(byPlayer::get) ?: return@forEach

            playerRepository.save(
                player.copy(
                    outcome = payout.outcome,
                    place = payout.place,
                    payout = payout.amount,
                    finishedAt = player.finishedAt ?: Instant.now(),
                    payoutStatus = if (payout.playerId in held) PuzzlePayoutStatus.UNDER_REVIEW else PuzzlePayoutStatus.NONE,
                ),
            )

            statsService.recordPaidSession(
                user = player.user,
                net = payout.amount.subtract(session.stake),
                isWon = payout.outcome.isPaying,
            )
        }

        // Scored once the seats carry their results (EG-818): a reading over
        // the threshold is a fairplay report that holds the player's payouts.
        val seated = playerRepository.findBySessionId(session.id)
        val scores = fairPlayService.assess(session, seated)

        seated
            .filter { it.id in held }
            .forEach { player -> reviewService.hold(session, player, held.getValue(player.id ?: 0), scores[player.id]) }

        sessionRepository.save(
            session.copy(status = PuzzleSessionStatus.SETTLED, settledAt = Instant.now()),
        )
    }

    /**
     * The winnings each paying seat waits on review for, by player id: what
     * the payout exceeds the stake by. Nothing is held where nothing moves —
     * money not enforced, a free session — nor where the payout does not
     * exceed the stake it returns.
     */
    private fun heldWinnings(
        session: PuzzleSession,
        payouts: List<PuzzlePayout>,
    ): Map<Long, BigDecimal> {
        if (!moneyProperties.enforce || !session.mode.isPaid) return emptyMap()

        return payouts
            .filter { it.outcome.isPaying }
            .associate { it.playerId to it.amount.subtract(session.stake) }
            .filterValues { it.signum() > 0 }
    }

    /**
     * What each participant is owed. Pure — no balances, no persistence.
     *
     * Rush is a solo bet against a target; duel is winner-takes-pot; race and
     * tournament rank the field and split.
     */
    fun payoutsFor(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ): List<PuzzlePayout> =
        when (session.mode) {
            PuzzleMode.RUSH -> {
                rushPayouts(session, players)
            }

            PuzzleMode.DUEL -> {
                duelPayouts(session, players)
            }

            PuzzleMode.RACE, PuzzleMode.TOURNAMENT -> {
                rankedPayouts(session, players)
            }

            PuzzleMode.FREE -> {
                players.map {
                    zero(it, if (it.solved > 0) PuzzlePlayerOutcome.WON else PuzzlePlayerOutcome.LOST)
                }
            }
        }

    private fun rushPayouts(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ): List<PuzzlePayout> {
        val target = session.targetSolves ?: return players.map { zero(it, PuzzlePlayerOutcome.LOST) }
        val multiplier = session.multiplierBps ?: return players.map { zero(it, PuzzlePlayerOutcome.LOST) }

        return players.map { player ->
            if (player.solved < target) {
                return@map zero(player, PuzzlePlayerOutcome.LOST)
            }

            val gross = session.stake.multiply(BigDecimal(multiplier)).divide(BPS, 2, RoundingMode.DOWN)

            PuzzlePayout(
                playerId = player.id ?: 0,
                userId = player.user.id ?: 0,
                amount = afterRake(gross, session.rakeBps),
                place = null,
                outcome = PuzzlePlayerOutcome.CASHED_OUT,
            )
        }
    }

    private fun duelPayouts(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ): List<PuzzlePayout> {
        val leader = ranked(players).firstOrNull()

        // Nobody solved it: there is no winner to crown, and handing the pot to
        // whoever failed first would be arbitrary. Everyone gets their stake
        // back.
        if (leader == null || leader.score == 0) {
            return players.map { player ->
                PuzzlePayout(
                    playerId = player.id ?: 0,
                    userId = player.user.id ?: 0,
                    amount = session.stake,
                    place = null,
                    outcome = PuzzlePlayerOutcome.REFUNDED,
                )
            }
        }

        val winnerId = leader.id

        return players.map { player ->
            val playerId = player.id

            if (playerId != null && playerId == winnerId) {
                PuzzlePayout(
                    playerId = playerId,
                    userId = player.user.id ?: 0,
                    amount = afterRake(session.pot, session.rakeBps),
                    place = 1,
                    outcome = PuzzlePlayerOutcome.WON,
                )
            } else {
                zero(player, PuzzlePlayerOutcome.LOST, place = 2)
            }
        }
    }

    /**
     * Ranked splits, with the two rules the mockup leaves unsaid.
     *
     * Ties are broken by who got there first — points alone guarantee ties in a
     * 90-second race — and the cents that a percentage split cannot divide go to
     * the highest rank rather than evaporating or being paid twice.
     */
    private fun rankedPayouts(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ): List<PuzzlePayout> {
        val splits = properties.modeOrNull(session.mode)?.splitBps.orEmpty()
        val order = ranked(players)
        val prize = afterRake(session.pot, session.rakeBps)

        var distributed = BigDecimal.ZERO

        val payouts =
            order.mapIndexed { index, player ->
                val share = splits.getOrNull(index)

                if (share == null || share == 0) {
                    return@mapIndexed zero(player, PuzzlePlayerOutcome.LOST, place = index + 1)
                }

                val amount = prize.multiply(BigDecimal(share)).divide(BPS, 2, RoundingMode.DOWN)

                distributed = distributed.add(amount)

                PuzzlePayout(
                    playerId = player.id ?: 0,
                    userId = player.user.id ?: 0,
                    amount = amount,
                    place = index + 1,
                    outcome = PuzzlePlayerOutcome.PLACED,
                )
            }

        val remainder = prize.subtract(distributed)

        if (remainder.signum() <= 0 || payouts.isEmpty()) {
            return payouts
        }

        return payouts.mapIndexed { index, payout ->
            if (index == 0 && payout.amount.signum() > 0) {
                payout.copy(amount = payout.amount.add(remainder))
            } else {
                payout
            }
        }
    }

    /**
     * Finishing order: most points first, and among equal scores whoever got
     * there first.
     */
    private fun ranked(players: List<PuzzleSessionPlayer>): List<PuzzleSessionPlayer> =
        players.sortedWith(
            compareByDescending<PuzzleSessionPlayer> { it.score }
                .thenByDescending { it.solved }
                .thenBy { it.finishedAt ?: Instant.MAX },
        )

    /**
     * A per-user daily ceiling on what one mode can pay.
     *
     * Rush in particular is a solo bet against a fixed target, which a strong
     * player sitting in a low rating band clears far more often than the
     * multiplier assumes. The cap is the backstop that keeps that from being an
     * unbounded house liability.
     */
    private fun capDaily(
        session: PuzzleSession,
        payout: PuzzlePayout,
    ): BigDecimal {
        val cap = properties.modeOrNull(session.mode)?.dailyPayoutCap ?: return payout.amount

        if (payout.amount <= cap) {
            return payout.amount
        }

        log.warn(
            "Capping puzzle payout for user {} in session {}: {} -> {}",
            payout.userId,
            session.id,
            payout.amount,
            cap,
        )

        return cap
    }

    private fun afterRake(
        gross: BigDecimal,
        rakeBps: Int,
    ): BigDecimal =
        gross
            .multiply(BigDecimal(BPS_TOTAL - rakeBps))
            .divide(BPS, 2, RoundingMode.DOWN)

    private fun zero(
        player: PuzzleSessionPlayer,
        outcome: PuzzlePlayerOutcome?,
        place: Int? = null,
    ) = PuzzlePayout(
        playerId = player.id ?: 0,
        userId = player.user.id ?: 0,
        amount = BigDecimal.ZERO,
        place = place,
        outcome = outcome ?: PuzzlePlayerOutcome.LOST,
    )

    companion object {
        private val log = LoggerFactory.getLogger(PuzzleSettlementService::class.java)

        private const val BPS_TOTAL = 10000
        private val BPS = BigDecimal(BPS_TOTAL)
    }
}
