package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.SettledGameParties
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
     *  - **The case has no game** — one opened over a chat message.
     *  - The round the case names (EG-489) reached no result: voided, or not
     *    over. A case opened before cases named their round reads the latest
     *    round that settled instead, as it always did.
     *  - The accused did not win that round, or it was drawn: nothing was taken.
     *  - The round never settled — a casual game, or one played while the money
     *    ledger was switched off. Gated on the round's own `settled` snapshot and
     *    never on the live `enforce` flag, which describes today rather than then.
     *
     * Each of those, once the round is known, is said in the log beside the
     * verdict: a guilty verdict that moves no money otherwise reads as a fault.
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

        val namedRound = case.roundNumber

        val parties =
            roundOf(gameId, namedRound)
                ?: return nothing(
                    caseId,
                    gameId,
                    namedRound,
                    if (namedRound != null) "it has no result" else "no round of it settled a result",
                )

        val round = parties.roundNumber

        if (parties.settled != true) return nothing(caseId, gameId, round, "no money moved on it")

        val stake =
            parties.stakeAmount?.takeIf { it > BigDecimal.ZERO }
                ?: return nothing(caseId, gameId, round, "nothing was staked on it")

        val offenderSide =
            when (case.accusedNickname) {
                parties.whiteNickname -> GameSide.WHITE
                parties.blackNickname -> GameSide.BLACK
                else -> return nothing(caseId, gameId, round, "the accused did not play it")
            }

        // Only a game the cheat WON took anything off anybody. A draw refunded
        // both stakes at settlement, and a loss cost the accused, not the victim.
        if (parties.winnerSide != offenderSide) return nothing(caseId, gameId, round, "the accused did not win it")

        val victimSide = offenderSide.negate()
        val victimNickname = parties.nicknameOf(victimSide)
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

        val ratingRestored =
            if (namedRound != null) {
                restoreRoundRating(victim, gameId, caseId, parties.ratingDeltaOf(victimSide))
            } else {
                restoreRating(victim, gameId, caseId)
            }

        val refund =
            fairPlayRefundRepository.save(
                FairPlayRefund(
                    caseId = caseId,
                    gameId = gameId,
                    roundNumber = round,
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
     * Gives the accused back what [refundFromVerdict] clawed back off them, now
     * that an appeal has overturned the verdict that took it (EG-571). Returns
     * the case's refund whether or not this call moved anything, or null when
     * the verdict refunded nobody.
     *
     * Only the clawback comes back. The victim keeps the refund and the rating
     * credited to them, and the platform carries all of it: the owner's
     * decision (2026-10-14) is that nobody innocent is debited for the
     * platform's mistake — the victim did nothing but lose a game the
     * platform then told them was unfair.
     *
     * Once. The stamp is a conditional update the database decides
     * ([FairPlayRefundRepository.markClawbackReturned]), so a retried or
     * replayed overturn finds it taken and credits nothing. A verdict that took
     * nothing — the accused's balance was empty by then, and the platform
     * covered the lot — has nothing to give back, and is never stamped.
     *
     * Not gated by `money.enforce`, like the clawback it reverses: it gives back
     * a movement that happened. Inside the overturn's transaction, after its
     * reputation correction has written the accused's users row — the users row
     * first, then the balance, the order a settlement takes them in (EG-531).
     */
    fun returnClawback(
        originalCaseId: Long,
        now: Date,
    ): FairPlayRefund? {
        val refund = fairPlayRefundRepository.findByCaseId(originalCaseId) ?: return null

        if (refund.clawedBackAmount <= BigDecimal.ZERO || refund.clawbackReturnedAt != null) return refund

        val offender = userRepository.findById(refund.offenderUserId).orElse(null) ?: return refund

        if (fairPlayRefundRepository.markClawbackReturned(originalCaseId, now) == 0) return refund

        moneyService.credit(
            user = offender,
            amount = refund.clawedBackAmount,
            type = BalanceTxType.FAIRPLAY_CLAWBACK_RETURN,
            referenceType = MoneyService.REF_TRIBUNAL_CASE,
            referenceId = originalCaseId.toString(),
        )

        log.info(
            "Fair-play case {} overturned: {} given back to {}, the {} refund stays with {}",
            originalCaseId,
            refund.clawedBackAmount,
            offender.nickname,
            refund.refundedAmount,
            refund.victim.id,
        )

        return refund
    }

    /**
     * Locks [accused]'s users row and their opponent's on the round
     * [refundFromVerdict] would refund, lowest id first, as a game's
     * settlement locks its two players (EG-531).
     *
     * The verdict calls it before it writes anything. Its sentence writes the
     * accused's row, then both balances, then the victim's ratings, and a
     * settlement of the same two players takes both users rows first and moves
     * the money after: with money enforced, each could hold what the other
     * wanted next. A case that refunds nobody locks the accused alone, whose
     * row the penalty writes. Inside the verdict's transaction only, as
     * [RatingService.lockPlayers] requires.
     */
    fun lockParties(
        case: TribunalCase,
        accused: User,
    ) {
        val opponent =
            case.gameId
                ?.takeIf { case.type.refundsVictim }
                ?.let { roundOf(it, case.roundNumber) }
                ?.let {
                    when (case.accusedNickname) {
                        it.whiteNickname -> it.blackNickname
                        it.blackNickname -> it.whiteNickname
                        else -> null
                    }
                }?.let { userRepository.findByNickname(it) }

        ratingService.lockPlayers(*listOfNotNull(accused, opponent).toTypedArray())
    }

    /** The round a verdict on [gameId] refunds: [namedRound], or the latest that settled. */
    private fun roundOf(
        gameId: String,
        namedRound: Int?,
    ): SettledGameParties? =
        if (namedRound != null) {
            // The round the case is about (EG-489), and no other: a later
            // round of the series is a wager of its own, and refunding it
            // instead would repay the wrong stake to — since every rematch
            // swaps the colours — possibly the wrong player.
            gameRepository.findSettledRound(gameId, namedRound, GameStatus.FINISHED)
        } else {
            // A case opened before cases named their round keeps the old
            // rule: the latest round that settled. The round's own record
            // first: the games row holds only the current round's
            // settlement, and a rematch clears it — a verdict delivered
            // while the next round is played would otherwise find nothing
            // (EG-434). The row stays the fallback for rounds settled before
            // the rounds kept theirs.
            gameRepository.findSettledRounds(gameId, GameStatus.FINISHED, LATEST).firstOrNull()
                ?: gameRepository.findSettledParties(gameId)
        }

    /**
     * A verdict that repays nothing, said: the case names a round, and why that
     * round repays nobody is worth a line beside the verdict (EG-489).
     */
    private fun nothing(
        caseId: Long,
        gameId: String,
        round: Int?,
        why: String,
    ): FairPlayRefund? {
        log.info("Fair-play case {} refunds nothing for round {} of game {}: {}", caseId, round, gameId, why)

        return null
    }

    private fun SettledGameParties.nicknameOf(side: GameSide): String? = if (side == GameSide.WHITE) whiteNickname else blackNickname

    private fun SettledGameParties.ratingDeltaOf(side: GameSide): Int? = if (side == GameSide.WHITE) whiteRatingDelta else blackRatingDelta

    /**
     * Credits back what the round the case names cost the victim (EG-489): the
     * round's own record of it, [delta], since the victim's history holds a row
     * for every rated round of the game and nothing that says which is which.
     * The category is the game's, off any of those rows — every round of a
     * series is played on one lobby. Null when the round cost them nothing, or
     * was never rated, or rated before rounds kept their numbers.
     *
     * A credit, NOT a recomputation — see [restoreRating].
     */
    private fun restoreRoundRating(
        victim: User,
        gameId: String,
        caseId: Long,
        delta: Int?,
    ): Int? {
        val points = delta?.let { -it }?.takeIf { it > 0 } ?: return null
        val atGame = ratingHistoryRepository.findAllByUserIdAndGameId(victim.id!!, gameId).firstOrNull() ?: return null

        log.info("Fair-play case {} credits {} back {} rating points", caseId, victim.nickname, points)

        return ratingService.adjust(
            user = victim,
            variant = atGame.variant,
            speed = atGame.speed,
            points = points,
            reasonGameId = "fairplay-restore-$caseId",
        )
    }

    /**
     * Credits back the rating points the tainted game cost the victim, or null
     * when there is nothing to work from — for a case opened before cases named
     * their round (EG-489).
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
