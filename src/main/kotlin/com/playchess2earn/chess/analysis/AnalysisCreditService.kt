package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.AnalysisCreditPackDto
import com.playchess2earn.chess.analysis.dto.AnalysisCreditPurchaseResultDto
import com.playchess2earn.chess.analysis.dto.AnalysisCreditsDto
import com.playchess2earn.chess.analysis.dto.AnalysisUnlockDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * The paid AI game analysis (EG-807): credits bought from the wallet, spent
 * one per round on its recap and ten coach questions.
 *
 * Every write to a player's credits takes their account row's lock first and
 * re-reads under it, so two purchases, a purchase and an unlock, or two taps
 * on one unlock run one after the other and each sees what the other did.
 * The lock order is the credit account, then the money balance or the
 * unlock row, never the reverse; a coach question takes only the unlock row.
 *
 * Every refusal that moves nothing is answered before the lock (EG-628).
 */
@Service
class AnalysisCreditService(
    private val properties: AnalysisCreditProperties,
    private val accountRepository: AnalysisCreditAccountRepository,
    private val entryRepository: AnalysisCreditEntryRepository,
    private val unlockRepository: AnalysisUnlockRepository,
    private val moneyService: MoneyService,
    private val userRepository: UserRepository,
    private val accountLockProvider: AccountLockProvider,
    private val responsiblePlayPort: ResponsiblePlayPort,
    private val gameRepository: GameRepository,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val anthropic: AnthropicProperties,
    private val geoGuard: GeoGuard,
) {
    private val log = LoggerFactory.getLogger(AnalysisCreditService::class.java)

    /** The player's credits and the packs on sale. A player with no account yet holds the welcome credit. */
    fun credits(userId: Long): AnalysisCreditsDto =
        AnalysisCreditsDto(
            balance = balanceOf(userId),
            questionsPerCredit = properties.questionsPerCredit,
            packs = properties.packs.map { AnalysisCreditPackDto(id = it.id, credits = it.credits, priceUsd = it.priceUsd) },
        )

    /**
     * Buys [packId] from the wallet balance, once per [idempotencyKey].
     *
     * The money and the credits move in one transaction or not at all. A key
     * the player already bought with returns that purchase again and moves
     * nothing; one used for a different pack is refused. Refused before
     * anything moves: an unknown pack (404), a region where real money is not
     * offered (403 `GEO_BLOCKED` / `GEO_FREE_PLAY_ONLY`, as a deposit or a
     * stake is), a locked account (423), a
     * timeout or self-exclusion (423 `RG_TIMEOUT_ACTIVE` / `RG_SELF_EXCLUDED`),
     * and a balance that cannot cover the price (402
     * `ANALYSIS_INSUFFICIENT_FUNDS`, checked under the lock).
     */
    @Transactional
    fun purchase(
        userId: Long,
        packId: String,
        idempotencyKey: String,
    ): AnalysisCreditPurchaseResultDto {
        val pack =
            properties.pack(packId)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such credit pack")

        geoGuard.requireRealMoneyAllowed()

        val user =
            userRepository.findById(userId).orElse(null)
                ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to buy credits")

        if (accountLockProvider.lockFor(userId) != null) {
            throw ApiException(HttpStatus.LOCKED, "Your account is locked")
        }

        responsiblePlayPort.purchaseRefusal(userId)?.let { throw CodedApiException(HttpStatus.LOCKED, it.code, it.message) }

        val balance = lock(userId)
        val earlier = entryRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey)

        if (earlier != null) {
            if (earlier.packId != pack.id) {
                throw CodedApiException(
                    HttpStatus.CONFLICT,
                    ApiErrorCode.ANALYSIS_PURCHASE_KEY_REUSED,
                    "That purchase was already made for another pack",
                )
            }

            return purchaseResult(user, pack, balance, replayed = true)
        }

        val charged =
            moneyService.charge(
                user = user,
                amount = pack.priceUsd,
                type = BalanceTxType.AI_ANALYSIS_PURCHASE,
                referenceType = MoneyService.REF_ANALYSIS_CREDIT_PURCHASE,
                referenceId = idempotencyKey,
            )

        if (!charged) {
            throw CodedApiException(
                HttpStatus.PAYMENT_REQUIRED,
                ApiErrorCode.ANALYSIS_INSUFFICIENT_FUNDS,
                "Not enough money on the balance for this pack",
            )
        }

        val after = move(userId, pack.credits)

        val _ =
            entryRepository.save(
                AnalysisCreditEntry(
                    userId = userId,
                    kind = AnalysisCreditEntryKind.PURCHASE,
                    credits = pack.credits,
                    balanceAfter = after,
                    packId = pack.id,
                    priceUsd = pack.priceUsd,
                    idempotencyKey = idempotencyKey,
                ),
            )

        log.info("User {} bought {} AI analysis credits for {}", userId, pack.credits, pack.priceUsd.toPlainString())

        return purchaseResult(user, pack, after, replayed = false)
    }

    /**
     * Gives [userId] [credits] a promotion paid them (EG-815), once per
     * [idempotencyKey], and returns the balance after.
     *
     * No gate of its own: the promotion answered its gates before it drew,
     * and a prize already won is paid. A key already paid returns the balance
     * and moves nothing. Runs inside the caller's transaction, under the
     * credit account's lock — after the promotion's own locks, never before.
     */
    @Transactional
    fun grantPromotional(
        userId: Long,
        credits: Int,
        idempotencyKey: String,
    ): Int {
        require(credits > 0) { "A promotional grant must be positive" }

        val balance = lock(userId)

        if (entryRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey) != null) return balance

        val after = move(userId, credits)

        val _ =
            entryRepository.save(
                AnalysisCreditEntry(
                    userId = userId,
                    kind = AnalysisCreditEntryKind.PROMO,
                    credits = credits,
                    balanceAfter = after,
                    idempotencyKey = idempotencyKey,
                ),
            )

        log.info("User {} was given {} AI analysis credits by a promotion", userId, credits)

        return after
    }

    /** Where the player stands on one round: unlocked or not, and the questions left. */
    fun unlockState(
        userId: Long,
        gameId: String,
        round: Int?,
    ): AnalysisUnlockDto {
        val roundNumber = round ?: currentRound(gameId)

        return state(userId, gameId, roundNumber)
    }

    /**
     * Spends a credit on the round when it needs one: to unlock it, or for
     * [AnalysisCreditProperties.questionsPerCredit] more questions once its
     * own are all used. A round already unlocked with questions left is
     * answered as it stands and charged nothing, so a second tap is free.
     *
     * Refused before anything moves: no such game or round (404), a game
     * still being played (409 `COACH_GAME_NOT_FINISHED`), an engine analysis
     * that is not READY (409 `COACH_ANALYSIS_NOT_READY`), Claude switched off
     * (503 `COACH_UNAVAILABLE`); under the lock, no credit left (402
     * `ANALYSIS_NO_CREDITS`).
     */
    @Transactional
    fun unlock(
        userId: Long,
        gameId: String,
        round: Int?,
    ): AnalysisUnlockDto {
        val game =
            gameRepository.findById(gameId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Game not found")

        val roundNumber = round ?: game.currentRoundNumber

        if (roundNumber < 1 || roundNumber > game.currentRoundNumber) {
            throw ApiException(HttpStatus.NOT_FOUND, "Round not found")
        }

        if (game.status.isInProgress) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.COACH_GAME_NOT_FINISHED,
                "The analysis opens once the game is over",
            )
        }

        val analysis = gameAnalysisRepository.findById(GameAnalysisId(gameId, roundNumber)).orElse(null)

        if (analysis == null || analysis.status != GameAnalysisStatus.READY) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.COACH_ANALYSIS_NOT_READY,
                "The engine analysis of this round is not ready yet",
            )
        }

        if (!anthropic.isAvailable) {
            throw CodedApiException(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.COACH_UNAVAILABLE, "The AI analysis is not available right now")
        }

        val balance = lock(userId)
        val left = unlockRepository.questionsLeft(userId, gameId, roundNumber)

        if (left != null && left > 0) {
            return AnalysisUnlockDto(
                unlocked = true,
                questionsLeft = left,
                creditBalance = balance,
                questionsPerCredit = properties.questionsPerCredit,
            )
        }

        if (balance < 1) {
            throw CodedApiException(HttpStatus.PAYMENT_REQUIRED, ApiErrorCode.ANALYSIS_NO_CREDITS, "You have no AI analysis credits left")
        }

        val kind = if (left == null) AnalysisCreditEntryKind.UNLOCK else AnalysisCreditEntryKind.TOP_UP
        val written =
            if (kind == AnalysisCreditEntryKind.UNLOCK) {
                unlockRepository.unlock(userId, gameId, roundNumber, properties.questionsPerCredit)
            } else {
                unlockRepository.topUp(userId, gameId, roundNumber, properties.questionsPerCredit)
            }

        // A question given back between the read and the write leaves the
        // round with one again, and nothing is to be sold for it.
        if (written == 0) return state(userId, gameId, roundNumber)

        val after = move(userId, -1)

        val _ =
            entryRepository.save(
                AnalysisCreditEntry(
                    userId = userId,
                    kind = kind,
                    credits = -1,
                    balanceAfter = after,
                    gameId = gameId,
                    roundNumber = roundNumber,
                ),
            )

        return state(userId, gameId, roundNumber)
    }

    /** Whether the player has unlocked the round — what the recap is served on. */
    fun isUnlocked(
        userId: Long,
        gameId: String,
        round: Int,
    ): Boolean = unlockRepository.questionsLeft(userId, gameId, round) != null

    /**
     * Counts one coach question on the round and returns the questions left
     * after it, or refuses with 402 `ANALYSIS_LOCKED` (not unlocked) or
     * `ANALYSIS_QUESTIONS_EXHAUSTED` (none left).
     */
    @Transactional
    fun takeQuestion(
        userId: Long,
        gameId: String,
        round: Int,
    ): Int {
        if (unlockRepository.takeQuestion(userId, gameId, round) == 1) {
            return unlockRepository.questionsLeft(userId, gameId, round) ?: 0
        }

        if (unlockRepository.questionsLeft(userId, gameId, round) == null) {
            throw CodedApiException(HttpStatus.PAYMENT_REQUIRED, ApiErrorCode.ANALYSIS_LOCKED, "Unlock the AI analysis of this round first")
        }

        throw CodedApiException(
            HttpStatus.PAYMENT_REQUIRED,
            ApiErrorCode.ANALYSIS_QUESTIONS_EXHAUSTED,
            "You have used this round's coach questions",
        )
    }

    /** Gives back a question whose answer never came; the questions left after it. */
    fun giveQuestionBack(
        userId: Long,
        gameId: String,
        round: Int,
    ): Int {
        unlockRepository.giveQuestionBack(userId, gameId, round)

        return unlockRepository.questionsLeft(userId, gameId, round) ?: 0
    }

    private fun state(
        userId: Long,
        gameId: String,
        round: Int,
    ): AnalysisUnlockDto {
        val left = unlockRepository.questionsLeft(userId, gameId, round)

        return AnalysisUnlockDto(
            unlocked = left != null,
            questionsLeft = left ?: 0,
            creditBalance = balanceOf(userId),
            questionsPerCredit = properties.questionsPerCredit,
        )
    }

    private fun currentRound(gameId: String): Int =
        gameRepository.findById(gameId).orElse(null)?.currentRoundNumber
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Game not found")

    private fun balanceOf(userId: Long): Int = accountRepository.balanceOf(userId) ?: properties.welcomeCredits

    /**
     * Opens the player's account if it is not there yet — with the welcome
     * credit, written to the credit ledger once — and locks it; the balance
     * read under the lock.
     */
    private fun lock(userId: Long): Int {
        if (accountRepository.open(userId, properties.welcomeCredits) == 1 && properties.welcomeCredits > 0) {
            val _ =
                entryRepository.save(
                    AnalysisCreditEntry(
                        userId = userId,
                        kind = AnalysisCreditEntryKind.WELCOME,
                        credits = properties.welcomeCredits,
                        balanceAfter = properties.welcomeCredits,
                    ),
                )
        }

        return checkNotNull(accountRepository.lockBalance(userId)) { "No AI analysis credit account for user $userId right after opening one" }
    }

    /** Moves the locked balance by [delta] and returns it after. */
    private fun move(
        userId: Long,
        delta: Int,
    ): Int {
        check(accountRepository.add(userId, delta) == 1) { "The AI analysis credits of user $userId would go below zero" }

        return checkNotNull(accountRepository.lockBalance(userId))
    }

    private fun purchaseResult(
        user: User,
        pack: AnalysisCreditPack,
        balance: Int,
        replayed: Boolean,
    ): AnalysisCreditPurchaseResultDto =
        AnalysisCreditPurchaseResultDto(
            balance = balance,
            credits = pack.credits,
            priceUsd = pack.priceUsd,
            availableUsd = moneyService.findBalance(user)?.availableAmount ?: BigDecimal.ZERO,
            replayed = replayed,
        )
}
