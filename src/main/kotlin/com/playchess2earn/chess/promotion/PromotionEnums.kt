package com.playchess2earn.chess.promotion

/** Where a campaign is in its life. Only an [ACTIVE] one inside its period is live. */
enum class PromotionStatus {
    /** Being written; editable, invisible to players. */
    DRAFT,

    /** Published. Its rules are frozen; live between its start and its end. */
    ACTIVE,

    /** Ended by an admin. No attempt starts and no step is taken any more. */
    CLOSED,
}

/**
 * The draw a campaign runs. One value today; a new one is a new value, its own
 * config block on the campaign and its own branch in `PromotionService.step`.
 */
enum class PromotionMechanic {
    PAWN_PROMOTION,
}

/** How a cash prize reaches the player. */
enum class PromotionPayoutType {
    /**
     * As a bonus on the bonus balance, withdrawable once the player has staked
     * the campaign's wagering multiple of it. A multiple of zero converts at
     * once.
     */
    BONUS,
}

/** Which finished rounds a campaign counts. */
enum class PromotionGameKind {
    /** Every finished round, casual included. */
    ANY,

    /** Rated rounds: staked, or played in a tournament. */
    RATED,

    /** Staked rounds only. */
    STAKED,
}

/**
 * What a pawn can be promoted to, plus the small [GIFT] picked up on the way.
 * [KING] is the jackpot.
 */
enum class PrizeTier {
    GIFT,
    KNIGHT,
    BISHOP,
    ROOK,
    QUEEN,
    KING,
    ;

    val isPiece: Boolean get() = this != GIFT

    companion object {
        val PIECES = entries.filter { it.isPiece }
    }
}

/** What a prize is worth. */
enum class PrizeKind {
    /** Money, paid as the campaign's payout type. */
    CASH,

    /**
     * Nothing that moves money: the win is recorded and shown, and that is
     * all. What a cash prize becomes when its cap or the budget is spent and
     * its tier names no fallback credits.
     */
    TROPHY,

    /**
     * AI analysis credits (EG-807's), what a cash prize becomes when its cap
     * or the budget is spent and its tier names `fallbackCredits`.
     */
    AI_CREDITS,
}

/** Why a cash prize was issued as credits or a trophy instead. */
enum class PrizeFallbackReason {
    /** The tier's issue cap for the campaign was already reached. */
    TIER_CAP,

    /** Paying it would have taken the campaign past its budget. */
    BUDGET_EXHAUSTED,
}

enum class PromotionAttemptStatus {
    IN_PROGRESS,

    /** Taken on the way: the attempt ended with whatever gifts it had picked up. */
    CAPTURED,

    /** Reached the eighth rank and was promoted. */
    PROMOTED,
}

/** What one step did to the pawn. */
enum class PromotionStepOutcome {
    ADVANCE,

    /** Advanced and picked up a gift from the minor tier. */
    GIFT,

    CAPTURED,
}

/** Why a finished round did not count toward a campaign. */
enum class PromotionExclusionReason {
    /** A fair-play verdict annulled it. */
    ANNULLED,

    /** Played against a service account (the deploy canary) or a bot. */
    SERVICE_OPPONENT,

    /** Played against an account the collusion system links to the player. */
    LINKED_OPPONENT,

    /** Casual, where the campaign counts rated rounds only. */
    NOT_RATED,

    /** Not staked, where the campaign counts staked rounds only. */
    NOT_STAKED,

    /** Shorter than the campaign's minimum number of moves. */
    TOO_SHORT,
}
