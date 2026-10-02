package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.reputation.ReputationGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Component
import java.math.BigDecimal
import kotlin.math.roundToInt

/**
 * Gathers the facts [TournamentEligibility] judges on.
 *
 * Split out so the evaluator itself stays pure and testable: this is the only
 * place that touches repositories, and it is the reason the join guard and the
 * "Who can play" popover can never disagree — both ask this for the same
 * snapshot and then run the same pure rules over it.
 */
@Component
class TournamentEntrantResolver(
    private val userRatingRepository: UserRatingRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val accountLockProvider: AccountLockProvider,
    private val moneyService: MoneyService,
    private val reputationGuard: ReputationGuard,
) {
    fun resolve(
        tournament: Tournament,
        user: User,
    ): TournamentEntrant {
        val userId = user.id!!
        val fee = if (tournament.prizeModel.chargesEntry) tournament.entryFee else BigDecimal.ZERO

        return TournamentEntrant(
            userId = userId,
            rating = ratingFor(tournament, user),
            // Rounds, as the profile counts them (EG-490): a rematch is a game played.
            gamesPlayed = gameRoundRepository.countRoundsOfPlayer(userId, GameStatus.FINISHED).toInt(),
            reputation = user.reputation,
            accountLocked = accountLockProvider.lockFor(userId) != null,
            bandAllowsTournaments = reputationGuard.tournamentsAllowed(userId),
            balanceCovers = fee <= BigDecimal.ZERO || moneyService.hasMoneyOnBalance(user, fee),
            // Consent is collected and enforced from the recording stage on; until
            // then requiring it would lock every player out of a REC tournament.
            hasRecordingConsent = true,
        )
    }

    /**
     * The player's rating in this tournament's own ladder.
     *
     * A tournament gates on the category it is actually played in — a blitz
     * arena must not admit someone on the strength of a classical rating. The
     * denormalised headline [User.rating] is the fallback for a player who has
     * never played that category, which is also what seeds them.
     */
    fun ratingFor(
        tournament: Tournament,
        user: User,
    ): Int =
        userRatingRepository
            .findByUserIdAndVariantAndSpeed(user.id!!, tournament.variant, tournament.speed)
            ?.rating
            ?.roundToInt()
            ?: user.rating
}
