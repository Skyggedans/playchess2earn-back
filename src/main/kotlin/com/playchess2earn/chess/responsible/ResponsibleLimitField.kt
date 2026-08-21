package com.playchess2earn.chess.responsible

/** The rolling window a limit is counted over. A stake cap has none. */
enum class ResponsiblePeriod {
    DAY,
    WEEK,
    MONTH,
}

/**
 * The six limits a player can set. Adding a value REQUIRES a Flyway migration
 * widening the `responsible_limit_changes.field` CHECK constraint (the V21/V29
 * DROP + re-ADD pattern) — `ddl-auto=update` will not touch the constraint.
 */
enum class ResponsibleLimitField(
    /** Null for [STAKE_PER_GAME]: a per-game cap is not counted over a window. */
    val period: ResponsiblePeriod?,
    val kind: ResponsibleLimitKind,
) {
    DEPOSIT_DAILY(ResponsiblePeriod.DAY, ResponsibleLimitKind.DEPOSIT),
    DEPOSIT_WEEKLY(ResponsiblePeriod.WEEK, ResponsibleLimitKind.DEPOSIT),
    DEPOSIT_MONTHLY(ResponsiblePeriod.MONTH, ResponsibleLimitKind.DEPOSIT),
    STAKE_PER_GAME(null, ResponsibleLimitKind.STAKE),
    LOSS_DAILY(ResponsiblePeriod.DAY, ResponsibleLimitKind.LOSS),
    LOSS_WEEKLY(ResponsiblePeriod.WEEK, ResponsibleLimitKind.LOSS),
}

/** What a limit counts. Drives which usage sum a field is measured against. */
enum class ResponsibleLimitKind {
    DEPOSIT,
    STAKE,
    LOSS,
}

/**
 * What became of the balance a self-exclusion tried to return.
 *
 * Adding a value REQUIRES widening the `responsible_breaks.payout_state` CHECK.
 */
enum class ResponsibleBreakPayoutState {
    /** The exclusion has started; `crypto` has not answered yet. */
    PENDING,

    /** A withdrawal was filed. It settles on the chain's own schedule. */
    FILED,

    /** No address the player has ever been paid out to, so nothing was sent. */
    NO_DESTINATION,

    /** The balance is under the payout minimum, so it stays on the account. */
    BELOW_MINIMUM,

    /** Nothing available to return. */
    NOTHING_TO_PAY,
}
