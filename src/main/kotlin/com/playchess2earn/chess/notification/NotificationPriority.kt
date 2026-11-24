package com.playchess2earn.chess.notification

/**
 * How loudly a notification should present itself, as three bands the client
 * styles differently (mockup `NOTIF_PRIOS`).
 *
 * A derived property of [NotificationType], not a stored column — the band is a
 * function of the type and nothing else, so storing it would only create rows
 * that disagree with the code after the first reclassification. It ships on the
 * wire so the server stays the single place the ranking is decided; the client
 * mirrors the enum with an `unknown` fallback rather than re-deriving it.
 */
enum class NotificationPriority {
    /** Act now: something is waiting on the user and will expire or time out. */
    ACT_NOW,

    /** Money moved. Always carries an amount. */
    MONEY,

    /** For the record. */
    FYI,
}

/**
 * The band this type belongs to.
 *
 * Deliberately exhaustive with no `else`, exactly like
 * [com.playchess2earn.chess.notification.category]: a new [NotificationType]
 * must be classified by whoever adds it rather than defaulting into the quiet
 * band, where an act-now alert would silently stop looking like one.
 */
val NotificationType.priority: NotificationPriority
    get() =
        when (this) {
            // Something is waiting on the user: a clock, an arena board, or a
            // challenge that expires.
            NotificationType.INVITE_TO_GAME,
            NotificationType.YOUR_MOVE,
            NotificationType.TOURNAMENT_STARTING,
            NotificationType.TOURNAMENT_GAME_READY,
            -> NotificationPriority.ACT_NOW

            // Money moved, or is about to. Every one of these carries an amount
            // in `message`.
            NotificationType.FAIRPLAY_REFUND_PAID,
            // The follow-up to the refund above: the verdict that paid it is
            // gone, and the money stays where it landed — the amount it names.
            NotificationType.FAIRPLAY_VERDICT_OVERTURNED,
            NotificationType.GAME_STAKE_WON,
            NotificationType.GAME_STAKE_LOST,
            NotificationType.DEPOSIT_CREDITED,
            NotificationType.PUZZLE_PAYOUT_CREDITED,
            NotificationType.PUZZLE_PAYOUT_REFUSED,
            NotificationType.TOURNAMENT_PRIZE_WON,
            NotificationType.AUTO_WITHDRAWAL_FILED,
            NotificationType.AUTO_WITHDRAWAL_APPROVED,
            NotificationType.AUTO_WITHDRAWAL_PAUSED,
            // A brand's contribution left a real person's balance and part of
            // it came back. That is money, whoever it was nominally for.
            NotificationType.SPONSORSHIP_SETTLED,
            -> NotificationPriority.MONEY

            // Not MONEY: no money moved. Not ACT_NOW either — nothing is
            // waiting on the player, and dressing a responsible-gaming notice
            // as urgent would be the opposite of what it is for.
            NotificationType.RESPONSIBLE_LIMIT_RAISED,
            NotificationType.RESPONSIBLE_BREAK_ENDED,
            -> NotificationPriority.FYI

            NotificationType.GAME_ACCEPTED,
            NotificationType.GAME_DECLINED,
            NotificationType.FRIENDSHIP_REQUESTED,
            NotificationType.FRIENDSHIP_ACCEPTED,
            NotificationType.FRIENDSHIP_REMOVED,
            NotificationType.FRIENDSHIP_DECLINED,
            NotificationType.FOLLOWED,
            NotificationType.TRIBUNAL_VERDICT,
            NotificationType.TRIBUNAL_CASE_OPENED,
            NotificationType.TRIBUNAL_APPEAL_DECIDED,
            NotificationType.SPONSOR_INVITE,
            // Not ACT_NOW: that band is documented as "waiting on the user AND
            // will expire or time out", and a message expires never.
            NotificationType.DIRECT_MESSAGE,
            // Not MONEY: nothing moved. Not ACT_NOW either — a rejection needs
            // action but does not expire, and that band is scoped to things
            // that time out.
            NotificationType.KYC_APPROVED,
            NotificationType.KYC_REJECTED,
            // Not MONEY: nothing moved now — the player's own money moved when
            // they boosted. Not ACT_NOW: that band is for something waiting on
            // the player that expires, and a game that slipped is still
            // waiting for an opponent whether they top up or not.
            NotificationType.LOBBY_GAME_OUTBID,
            -> NotificationPriority.FYI
        }
