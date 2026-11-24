package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.FairPlayPuzzleReportService
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.puzzle.dto.PuzzlePayoutReviewDto
import com.playchess2earn.chess.shared.event.PuzzlePayoutDecidedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.tribunal.TribunalCase
import com.playchess2earn.chess.tribunal.TribunalService
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

/**
 * The fair-play review paid puzzle winnings wait in before they are credited
 * (EG-824).
 *
 * Settlement [hold]s the winnings; the automatic check credits a payout whose
 * reading is low and whose amount is small; an admin decides the rest. A
 * decision is a conditional update out of UNDER_REVIEW, so it happens once
 * however many hands reach for it.
 *
 * A refusal is the existing fair-play sentence, applied to a puzzle: the
 * winnings never land, the stake is clawed back as the Tribunal claws back a
 * cheat's winnings, and where the mode has a pot — a duel, race or
 * tournament — the two are paid to the session's other players in equal
 * shares, the players they were won from. Rush is a bet against the house, so
 * there the money stays where it is. A Tribunal case is opened on the player,
 * and appeals run as they do for any other case.
 */
@Service
class PuzzlePayoutReviewService(
    private val reviewRepository: PuzzlePayoutReviewRepository,
    private val playerRepository: PuzzleSessionPlayerRepository,
    private val sessionRepository: PuzzleSessionRepository,
    private val moneyService: MoneyService,
    private val reports: FairPlayPuzzleReportService,
    private val tribunalService: TribunalService,
    private val events: ApplicationEventPublisher,
    private val properties: PuzzleProperties,
) {
    /**
     * Holds [amount] of [player]'s winnings for review, with the reading the
     * seat was scored at. Called once per seat by settlement; a repeat holds
     * nothing twice.
     */
    @Transactional
    fun hold(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        amount: BigDecimal,
        score: PuzzleRiskScore?,
    ) {
        val playerId = player.id ?: return
        val userId = player.user.id ?: return

        if (reviewRepository.findByPlayerId(playerId) != null) return

        val _ =
            reviewRepository.save(
                PuzzlePayoutReview(
                    sessionId = session.id,
                    playerId = playerId,
                    userId = userId,
                    amount = amount,
                    riskScore = score?.score,
                    reasons = score?.reasons?.joinToString(",") { it.name }.orEmpty().take(REASONS_LENGTH),
                ),
            )
    }

    /**
     * The automatic check: credits every waiting payout under both
     * thresholds — a reading below `auto-credit-max-risk` and winnings at or
     * below `auto-credit-max`. A payout never scored waits for a person.
     * Returns how many it credited.
     */
    @Transactional
    fun autoCredit(): Int {
        val config = properties.review
        val due =
            reviewRepository
                .findByStatusOrderByCreatedAtAsc(PuzzlePayoutStatus.UNDER_REVIEW)
                .filter { review ->
                    val risk = review.riskScore

                    risk != null && risk < config.autoCreditMaxRisk && review.amount <= config.autoCreditMax
                }.take(config.batch)

        return due.count { review ->
            val id = review.id ?: return@count false
            val isClaimed = reviewRepository.claim(id, PuzzlePayoutStatus.CREDITED, null, Instant.now(), null) == 1

            isClaimed && credit(review)
        }
    }

    /** An admin clears a payout: it is credited, and the puzzle hold on the player lifts. */
    @Transactional
    fun approve(
        reviewId: Long,
        moderatorId: Long,
    ): PuzzlePayoutReviewDto {
        val review = waiting(reviewId)
        val now = Instant.now()

        claimOrConflict(reviewId, PuzzlePayoutStatus.CREDITED, moderatorId, now, null)

        val _ = credit(review)

        reports.clear(review.sessionId, review.userId)
        log.info("Puzzle payout {} of {} approved by {}", reviewId, review.amount, moderatorId)

        return toDto(review.copy(status = PuzzlePayoutStatus.CREDITED, decidedBy = moderatorId, decidedAt = now))
    }

    /**
     * An admin refuses a payout: nothing is credited, the stake comes back off
     * the player, the winnings and the stake go to the session's other
     * players where the mode has a pot, and a Tribunal case is opened.
     */
    @Transactional
    fun refuse(
        reviewId: Long,
        moderatorId: Long,
        reason: String,
    ): PuzzlePayoutReviewDto {
        val review = waiting(reviewId)
        val now = Instant.now()
        val note = reason.trim().take(REFUSE_REASON_LENGTH)

        claimOrConflict(reviewId, PuzzlePayoutStatus.REFUSED, moderatorId, now, note)

        val session =
            sessionRepository.findById(review.sessionId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such session")
        val player =
            playerRepository.findById(review.playerId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such seat")

        val _ = playerRepository.save(player.copy(payoutStatus = PuzzlePayoutStatus.REFUSED))

        val clawed =
            moneyService.debitUpTo(
                player.user,
                session.stake,
                BalanceTxType.FAIRPLAY_CLAWBACK,
                MoneyService.REF_PUZZLE_SESSION,
                session.id,
            )

        if (session.mode.isMatched) redistribute(session, player, review.amount.add(clawed))

        // Typed nullable on purpose: a case that could not be written must not
        // undo a refusal already decided.
        val case: TribunalCase? =
            tribunalService.openEngineAssistanceCase(
                gameId = null,
                roundNumber = null,
                accusedNickname = player.user.nickname,
                evidence = PUBLIC_EVIDENCE,
                stake = session.stake,
            )

        // The case id, kept beside the decision; written after the claim, so
        // the row is reread rather than the pre-claim copy saved over it.
        reviewRepository.findById(reviewId).ifPresent {
            val _ = reviewRepository.save(it.copy(caseId = case?.id))
        }

        events.publishEvent(PuzzlePayoutDecidedEvent(review.userId, review.sessionId, review.amount, credited = false))
        log.info("Puzzle payout {} of {} refused by {}; case {}", reviewId, review.amount, moderatorId, case?.id)

        return toDto(
            review.copy(
                status = PuzzlePayoutStatus.REFUSED,
                decidedBy = moderatorId,
                decidedAt = now,
                refuseReason = note,
                caseId = case?.id,
            ),
        )
    }

    /** The admin queue: payouts in [status], oldest first. */
    @Transactional(readOnly = true)
    fun queue(status: PuzzlePayoutStatus): List<PuzzlePayoutReviewDto> =
        reviewRepository.findByStatusOrderByCreatedAtAsc(status).map(::toDto)

    private fun waiting(reviewId: Long): PuzzlePayoutReview {
        val review =
            reviewRepository.findById(reviewId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such payout review")

        if (review.status != PuzzlePayoutStatus.UNDER_REVIEW) {
            throw ApiException(HttpStatus.CONFLICT, "This payout has already been decided")
        }

        return review
    }

    private fun claimOrConflict(
        reviewId: Long,
        to: PuzzlePayoutStatus,
        moderatorId: Long,
        now: Instant,
        reason: String?,
    ) {
        if (reviewRepository.claim(reviewId, to, moderatorId, now, reason) != 1) {
            throw ApiException(HttpStatus.CONFLICT, "This payout has already been decided")
        }
    }

    /** Puts the held winnings on the balance, marks the seat and tells the player. */
    private fun credit(review: PuzzlePayoutReview): Boolean {
        val player = playerRepository.findById(review.playerId).orElse(null) ?: return false

        moneyService.credit(player.user, review.amount, BalanceTxType.PUZZLE_WIN, MoneyService.REF_PUZZLE_SESSION, review.sessionId)

        val _ = playerRepository.save(player.copy(payoutStatus = PuzzlePayoutStatus.CREDITED))

        events.publishEvent(PuzzlePayoutDecidedEvent(review.userId, review.sessionId, review.amount, credited = true))

        return true
    }

    /**
     * Pays [pool] to the session's other seats in equal shares, the cents a
     * split cannot divide to the best-placed of them. A seat that was itself
     * refused gets nothing back.
     */
    private fun redistribute(
        session: PuzzleSession,
        refused: PuzzleSessionPlayer,
        pool: BigDecimal,
    ) {
        if (pool.signum() <= 0) return

        val others =
            playerRepository
                .findBySessionId(session.id)
                .filter { it.id != refused.id && it.payoutStatus != PuzzlePayoutStatus.REFUSED }
                .sortedWith(compareBy<PuzzleSessionPlayer> { it.place ?: Int.MAX_VALUE }.thenByDescending { it.score })

        if (others.isEmpty()) return

        val share = pool.divide(BigDecimal(others.size), 2, RoundingMode.DOWN)
        val remainder = pool.subtract(share.multiply(BigDecimal(others.size)))

        others.forEachIndexed { index, other ->
            val amount = if (index == 0) share.add(remainder) else share

            if (amount.signum() > 0) {
                moneyService.credit(other.user, amount, BalanceTxType.FAIRPLAY_REFUND, MoneyService.REF_PUZZLE_SESSION, session.id)
            }
        }
    }

    private fun toDto(review: PuzzlePayoutReview): PuzzlePayoutReviewDto {
        val player = playerRepository.findById(review.playerId).orElse(null)

        return PuzzlePayoutReviewDto(
            id = review.id ?: 0,
            sessionId = review.sessionId,
            mode = player?.session?.mode,
            userId = review.userId,
            nickname = player?.user?.nickname,
            amount = review.amount,
            status = review.status,
            riskScore = review.riskScore,
            reasons = review.reasons.split(',').filter { it.isNotBlank() },
            decidedBy = review.decidedBy,
            decidedAt = review.decidedAt?.toEpochMilli(),
            refuseReason = review.refuseReason,
            caseId = review.caseId,
            createdAt = review.createdAt?.time,
        )
    }

    private companion object {
        private val log = LoggerFactory.getLogger(PuzzlePayoutReviewService::class.java)

        const val REASONS_LENGTH = 255
        const val REFUSE_REASON_LENGTH = 500

        /**
         * The case text is public, so it carries no number and no signal name —
         * a cheat reading it would learn what to stay under. The panel gets the
         * dossier.
         */
        const val PUBLIC_EVIDENCE =
            "Automated fair-play review flagged this account's paid puzzle play. " +
                "The technical breakdown is available to the assigned review panel."
    }
}
