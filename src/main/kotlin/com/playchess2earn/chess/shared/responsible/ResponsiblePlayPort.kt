package com.playchess2earn.chess.shared.responsible

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import java.math.BigDecimal
import java.util.Date

/** Timeout or self-exclusion — the two shapes a self-imposed pause takes. */
enum class ResponsibleBreakKind {
    /** A fixed pause the player set for themselves. Ends on its own. */
    TIMEOUT,

    /** The strongest step. Never ends on its own — reopening has to be asked for. */
    SELF_EXCLUSION,
}

/**
 * A player's standing self-imposed pause, as the modules that must react to one
 * see it. Mirrors [com.playchess2earn.chess.user.AccountLockSnapshot].
 */
data class ResponsibleBreakSnapshot(
    val kind: ResponsibleBreakKind,
    val startedAt: Date,
    /** Null = permanent. Only a self-exclusion may be permanent. */
    val endsAt: Date?,
    /** When a requested reopening takes effect; null = none asked for. */
    val reopenEffectiveAt: Date?,
)

/**
 * Why an action is refused, in a form the caller can throw.
 *
 * Carries the machine-readable [code] and nothing else the client parses: every
 * number the refusal panels draw comes from the status payload they already
 * load, never out of an error body. That is
 * [com.playchess2earn.chess.crypto.CryptoWithdrawalService]'s `quote` doctrine
 * restated — the form cannot offer what the server will turn down, so the error
 * only has to say WHICH panel to draw.
 */
data class ResponsibleRefusal(
    val code: ApiErrorCode,
    val message: String,
)

/**
 * Why a player's own responsible-gaming settings stop them depositing or
 * staking right now, or null if nothing does.
 *
 * Declared here rather than in the module that answers it so that `lobby`,
 * `crypto`, `puzzle` and `tournament` never import `responsible` — four
 * consumers would otherwise mean four ports and four edges pointing at a module
 * whose only job is to be *called by* them. `shared` is `Type.OPEN` and already
 * hosts [com.playchess2earn.chess.shared.geo.GeoGuard], which every staking site
 * injects for the same reason. The implementing adapter lives in `responsible`.
 *
 * Same shape as [com.playchess2earn.chess.crypto.PayoutHoldPort]: a nullable
 * reason, so later grounds for refusal arrive as another branch in one
 * implementation rather than another `if` in the staking path.
 */
/**
 * The deposit cap that binds right now, and what is left of it.
 *
 * One period, not three: the deposit form draws exactly one usage bar, so the
 * server picks the cap with the least room rather than making the client work
 * out which of daily, weekly and monthly it is up against.
 */
data class ResponsibleDepositHeadroom(
    /** `DAY`, `WEEK` or `MONTH`. */
    val period: String,
    val capUsd: BigDecimal,
    val usedUsd: BigDecimal,
    val remainingUsd: BigDecimal,
    /** The next period boundary - what the client counts down to. */
    val resetsAt: Date,
    val setAt: Date?,
)

interface ResponsiblePlayPort {
    /**
     * Refuses a stake over the player's per-game cap, past their loss limit, or
     * during a break. [betUsd] is the stake being placed.
     */
    fun stakeRefusal(userId: Long, betUsd: BigDecimal): ResponsibleRefusal?

    /**
     * Refuses a deposit that would pass a deposit cap, or one made during a
     * break.
     *
     * [alreadyPromisedUsd] is what the caller has outstanding but uncredited —
     * open deposit intents. It is passed IN rather than looked up, because only
     * `crypto` knows what an intent is and `responsible` must not learn.
     */
    fun depositRefusal(userId: Long, amountUsd: BigDecimal, alreadyPromisedUsd: BigDecimal): ResponsibleRefusal?

    /**
     * Refuses spending the balance on a purchase — AI analysis credits
     * (EG-807) — during a break. Only a break: a purchase is no stake, so the
     * per-game cap does not apply to it, and it is no loss, so a loss limit
     * neither counts nor stops it.
     */
    fun purchaseRefusal(userId: Long): ResponsibleRefusal?

    /** The standing break, for the `/user/@me` payload. Null = none in force. */
    fun breakFor(userId: Long): ResponsibleBreakSnapshot?

    /**
     * The deposit cap with the least room left, or null when none is set.
     *
     * Rides along with the deposit address the form already fetches, so the
     * usage bar and the over-limit banner cost no extra request.
     */
    fun bindingDepositHeadroom(userId: Long): ResponsibleDepositHeadroom?
}
