package com.playchess2earn.chess.promotion

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.http.HttpStatus
import java.math.BigDecimal

/**
 * Who may draw: a structured rule, never a script (EG-815).
 *
 * A player is eligible once [minGames] finished rounds inside the campaign
 * period count and they were played against at least [minDistinctOpponents]
 * different accounts. A round counts when it passes every filter; one that
 * does not is reported under the first [PromotionExclusionReason] it fails.
 */
data class EligibilityRule(
    @param:JsonProperty("minGames")
    val minGames: Int,
    @param:JsonProperty("gameKind")
    val gameKind: PromotionGameKind = PromotionGameKind.ANY,
    /**
     * Full moves: a round counts once it reaches `2 * minMoves` half-moves,
     * each side having moved [minMoves] times.
     */
    @param:JsonProperty("minMoves")
    val minMoves: Int = 0,
    @param:JsonProperty("minDistinctOpponents")
    val minDistinctOpponents: Int = 0,
    @param:JsonProperty("excludeServiceOpponents")
    val excludeServiceOpponents: Boolean = true,
    /**
     * Rounds against accounts the collusion system pairs with the player: a
     * win-trading finding naming both, or one active account-link cluster
     * (same payout address, same session fingerprint) holding both.
     */
    @param:JsonProperty("excludeLinkedOpponents")
    val excludeLinkedOpponents: Boolean = true,
) {
    fun validate() {
        require(minGames in 1..MAX_GAMES) { "minGames must be between 1 and $MAX_GAMES" }
        require(minMoves in 0..MAX_MOVES) { "minMoves must be between 0 and $MAX_MOVES" }
        require(minDistinctOpponents in 0..minGames) { "minDistinctOpponents must be between 0 and minGames" }
    }

    private companion object {
        const val MAX_GAMES = 10_000
        const val MAX_MOVES = 200
    }
}

/**
 * How many pawns an eligible player gets: [pawnsOnEligibility] on reaching
 * eligibility, then [extraPawns] more for every [extraEveryGames] counted
 * rounds beyond the requirement, never more than [campaignCap] in all and
 * never more than [dailyCap] attempts started on one UTC day.
 */
data class AttemptsRule(
    @param:JsonProperty("pawnsOnEligibility")
    val pawnsOnEligibility: Int,
    @param:JsonProperty("extraPawns")
    val extraPawns: Int = 0,
    /** 0 = no extra pawns. */
    @param:JsonProperty("extraEveryGames")
    val extraEveryGames: Int = 0,
    /** Null = no daily cap. */
    @param:JsonProperty("dailyCap")
    val dailyCap: Int? = null,
    /** Null = no cap beyond what the games earn. */
    @param:JsonProperty("campaignCap")
    val campaignCap: Int? = null,
) {
    fun validate() {
        require(pawnsOnEligibility in 1..MAX_PAWNS) { "pawnsOnEligibility must be between 1 and $MAX_PAWNS" }
        require(extraPawns in 0..MAX_PAWNS) { "extraPawns must be between 0 and $MAX_PAWNS" }
        require(extraEveryGames >= 0) { "extraEveryGames cannot be negative" }
        require(extraPawns == 0 || extraEveryGames > 0) { "extraPawns needs extraEveryGames" }
        require(dailyCap == null || dailyCap >= 1) { "dailyCap must be at least 1" }
        require(campaignCap == null || campaignCap >= 1) { "campaignCap must be at least 1" }
    }

    private companion object {
        const val MAX_PAWNS = 1_000
    }
}

/**
 * One line of a campaign's prize table: what [tier] pays, and how many of it
 * the campaign may issue at most ([issueCap], null = no cap).
 */
data class TierPrize(
    @param:JsonProperty("tier")
    val tier: PrizeTier,
    @param:JsonProperty("kind")
    val kind: PrizeKind,
    /** Required for [PrizeKind.CASH], in whole cents; ignored otherwise. */
    @param:JsonProperty("amountUsd")
    val amountUsd: BigDecimal? = null,
    @param:JsonProperty("issueCap")
    val issueCap: Int? = null,
    /**
     * AI analysis credits paid instead of the cash once [issueCap] or the
     * budget is spent; null = a trophy instead.
     */
    @param:JsonProperty("fallbackCredits")
    val fallbackCredits: Int? = null,
) {
    fun validate() {
        require(kind != PrizeKind.AI_CREDITS) { "$tier: a tier pays CASH or TROPHY; credits are its fallbackCredits" }

        if (kind == PrizeKind.CASH) {
            require(amountUsd != null && amountUsd > BigDecimal.ZERO) { "$tier: a cash prize needs a positive amountUsd" }
            require(amountUsd.stripTrailingZeros().scale() <= CENT_SCALE) { "$tier: amounts are in whole cents" }
        }
        require(issueCap == null || issueCap >= 0) { "$tier: issueCap cannot be negative" }
        require(fallbackCredits == null || fallbackCredits in 1..MAX_CREDITS) {
            "$tier: fallbackCredits must be between 1 and $MAX_CREDITS"
        }
    }

    private companion object {
        const val CENT_SCALE = 2
        const val MAX_CREDITS = 1_000
    }
}

/**
 * One step's odds, in basis points of 10 000: the pawn is captured on
 * [captureBps], advances with a gift on [giftBps], and simply advances on the
 * rest.
 */
data class StepOdds(
    @param:JsonProperty("captureBps")
    val captureBps: Int,
    @param:JsonProperty("giftBps")
    val giftBps: Int = 0,
) {
    @get:JsonIgnore
    val advanceBps: Int get() = BPS - captureBps - giftBps

    fun validate(index: Int) {
        require(captureBps in 0..BPS) { "step $index: captureBps must be between 0 and $BPS" }
        require(giftBps in 0..BPS) { "step $index: giftBps must be between 0 and $BPS" }
        require(captureBps + giftBps <= BPS) { "step $index: captureBps + giftBps cannot pass $BPS" }
    }

    companion object {
        const val BPS = 10_000
    }
}

/**
 * The Pawn Promotion draw: [steps] holds the odds of the six steps, rank 2 to
 * 3 first and rank 7 to 8 last, and [promotionWeights] how likely each piece
 * is once the pawn reaches the eighth rank.
 */
data class PawnPromotionConfig(
    @param:JsonProperty("steps")
    val steps: List<StepOdds>,
    @param:JsonProperty("promotionWeights")
    val promotionWeights: Map<PrizeTier, Int>,
) {
    @get:JsonIgnore
    val totalWeight: Int get() = promotionWeights.values.sum()

    fun validate() {
        require(steps.size == STEPS) { "steps must hold exactly $STEPS entries, rank 2 to 8" }
        steps.forEachIndexed { index, odds -> odds.validate(index) }
        require(promotionWeights.keys.none { it == PrizeTier.GIFT }) { "promotionWeights names pieces only" }
        require(promotionWeights.values.all { it >= 0 }) { "promotionWeights cannot be negative" }
        require(totalWeight > 0) { "promotionWeights must not all be zero" }
    }

    companion object {
        const val START_RANK = 2
        const val PROMOTION_RANK = 8
        const val STEPS = PROMOTION_RANK - START_RANK
    }
}

/**
 * The JSON the rule blocks are stored as, and the one place a broken rule is
 * turned into a 400.
 */
object PromotionRuleCodec {
    private val mapper = jacksonObjectMapper()

    fun write(value: Any): String = mapper.writeValueAsString(value)

    fun eligibility(json: String): EligibilityRule = mapper.readValue(json)

    fun attempts(json: String): AttemptsRule = mapper.readValue(json)

    fun prizes(json: String): List<TierPrize> = mapper.readValue(json)

    fun pawnPromotion(json: String): PawnPromotionConfig = mapper.readValue(json)

    /** Runs [check] and answers a broken rule with a 400 naming what is wrong. */
    fun requireValid(check: () -> Unit) {
        try {
            check()
        } catch (failed: IllegalArgumentException) {
            throw ApiException(HttpStatus.BAD_REQUEST, failed.message ?: "Invalid campaign")
        }
    }
}
