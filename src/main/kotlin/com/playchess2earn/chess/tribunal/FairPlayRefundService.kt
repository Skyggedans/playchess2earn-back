package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.event.FairPlayRefundPaidEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.util.Date
import kotlin.math.roundToInt

/**
 * Pays back the player who lost a staked game to a confirmed cheat.
 *
 * The sentence for engine assistance has read "winnings from the flagged games
 * returned" since the case type shipped, and nothing carried it out: the verdict
 * penalised the cheat and left the person they beat exactly as they were, down a
 * stake and down the rating.
 *
 * **Lives in `tribunal`**, which is the only module already entitled to depend on
 * `game`, `money`, `rating` and `user` at once. The refund row itself lives in
 * `money`, because `game` has to read it for the history card and
 * `game -> tribunal` would be a cycle.
 *
 * Called synchronously from inside the verdict's transaction, on the same
 * reasoning `TribunalService.lockFromVerdict` gives: the verdict and everything
 * it causes commit together or not at all. A listener would be after-commit and
 * would leave a window where a player is convicted and their victim is not paid.
 */
@Service
class FairPlayRefundService(
    private val gameRepository: GameRepository,
    private val moneyService: MoneyService,
    private val fairPlayRefundRepository: FairPlayRefundRepository,
    private val userRepository: UserRepository,
    private val ratingService: RatingService,
    private val ratingHistoryRepository: RatingHistoryRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * The refund this verdict funded, or null when it funds nothing.
     *
     * Null is the ordinary outcome, not a failure, and there are a lot of ways to
     * reach it — most of them worth knowing about:
     *
     *  - The case type carries no clawback ([TribunalCaseType.refundsVictim]).
     *  - **The case has no game.** Auto-detected engine cases pass `gameId = null`,
     *    so for the most common source of engine cases there is nobody to repay
     *    until a case can carry the games it was opened over.
     *  - The accused did not win that game, or it was drawn: nothing was taken.
     *  - The game never settled — a casual game, or one played while the money
     *    ledger was switched off. Gated on the game's own `settled` snapshot and
     *    never on the live `enforce` flag, which describes today rather than then.
     *  - This case has already paid out. Guarded here AND by
     *    `uq_fairplay_refunds_case`, which is what actually makes it true under a
     *    concurrent double resolve.
     */
    @IgnorableReturnValue
    fun refundFromVerdict(
        case: TribunalCase,
        offenderUserId: Long,
        now: Date,
    ): FairPlayRefund? {
        if (!case.type.refundsVictim) return null

        val caseId = case.id ?: return null
        val gameId = case.gameId ?: return null

        if (fairPlayRefundRepository.existsByCaseId(caseId)) return null

        // The round's own record first: the games row holds only the current
        // round's settlement, and a rematch clears it — a verdict delivered
        // while the next round is played would otherwise find nothing (EG-434).
        // The row stays the fallback for rounds settled before the rounds kept
        // theirs.
        val parties =
            gameRepository.findSettledRounds(gameId, GameStatus.FINISHED, LATEST).firstOrNull()
                ?: gameRepository.findSettledParties(gameId)
                ?: return null

        if (parties.settled != true) return null

        val stake = parties.stakeAmount ?: return null

        if (stake <= BigDecimal.ZERO) return null

        val offenderSide =
            when (case.accusedNickname) {
                parties.whiteNickname -> GameSide.WHITE
                parties.blackNickname -> GameSide.BLACK
                else -> return null
            }

        // Only a game the cheat WON took anything off anybody. A draw refunded
        // both stakes at settlement, and a loss cost the accused, not the victim.
        if (parties.winnerSide != offenderSide) return null

        val victimNickname =
            if (offenderSide == GameSide.WHITE) parties.blackNickname else parties.whiteNickname
        val victim = victimNickname?.let { userRepository.findByNickname(it) } ?: return null
        val offender = userRepository.findById(offenderUserId).orElse(null) ?: return null

        // The stake the victim lost, plus the rake the platform took on a game it
        // should never have settled. The fee is the platform's to give back — it
        // came off the winner's credit, and that credit should not have existed.
        val fee = parties.rakeAmount ?: BigDecimal.ZERO
        val total = stake.add(fee)
        val reference = caseId.toString()

        // Clawback first, platform second. By the time a panel decides, the money
        // has settled and may have been staked, lost or withdrawn — so this takes
        // what is there, never drives the balance negative, and the platform
        // covers the rest. The victim is made whole either way; that promise does
        // not get to depend on the offender's balance.
        val clawedBack =
            moneyService.debitUpTo(
                user = offender,
                amount = total,
                type = BalanceTxType.FAIRPLAY_CLAWBACK,
                referenceType = MoneyService.REF_TRIBUNAL_CASE,
                referenceId = reference,
            )

        moneyService.credit(
            user = victim,
            amount = total,
            type = BalanceTxType.FAIRPLAY_REFUND,
            referenceType = MoneyService.REF_TRIBUNAL_CASE,
            referenceId = reference,
        )

        val ratingRestored = restoreRating(victim, gameId, caseId)

        val refund =
            fairPlayRefundRepository.save(
                FairPlayRefund(
                    caseId = caseId,
                    gameId = gameId,
                    victim = victim,
                    offenderUserId = offenderUserId,
                    stakeAmount = stake,
                    feeAmount = fee,
                    refundedAmount = total,
                    clawedBackAmount = clawedBack,
                    platformCoveredAmount = total.subtract(clawedBack),
                    ratingRestored = ratingRestored,
                    paidAt = now,
                ),
            )

        eventPublisher.publishEvent(
            FairPlayRefundPaidEvent(
                caseId = caseId,
                victimUserId = victim.id!!,
                gameId = gameId,
                amountUsd = total,
                ratingRestored = ratingRestored,
            ),
        )

        return refund
    }

    /**
     * Credits back the rating points the tainted game cost the victim, or null
     * when there is nothing to work from.
     *
     * The points are read out of the victim's own history: the snapshot written
     * for that game, against the one immediately before it in the same category.
     * The category comes off the history row itself, so this needs no speed
     * classifier and no access to `lobby`.
     *
     * A credit, NOT a recomputation — see `RatingService.adjust`, which spells out
     * exactly what is and is not restored. Anything the player is told about this
     * has to be phrased accordingly.
     */
    private fun restoreRating(
        victim: User,
        gameId: String,
        caseId: Long,
    ): Int? {
        val atGame = ratingHistoryRepository.findAllByUserIdAndGameId(victim.id!!, gameId).firstOrNull() ?: return null

        val series =
            ratingHistoryRepository.findAllByUserIdAndVariantAndSpeedOrderByCreatedAtAsc(
                victim.id!!,
                atGame.variant,
                atGame.speed,
            )

        val index = series.indexOfFirst { it.id == atGame.id }

        // No preceding snapshot: this was their first game in the category, so
        // there is no "before" to measure the loss against.
        if (index <= 0) return null

        val points = (series[index - 1].rating - atGame.rating).roundToInt()

        if (points <= 0) return null

        log.info("Fair-play case {} credits {} back {} rating points", caseId, victim.nickname, points)

        return ratingService.adjust(
            user = victim,
            variant = atGame.variant,
            speed = atGame.speed,
            points = points,
            reasonGameId = "fairplay-restore-$caseId",
        )
    }

    private companion object {
        /** The one latest round a verdict refunds. */
        val LATEST: PageRequest = PageRequest.of(0, 1)
    }
}
