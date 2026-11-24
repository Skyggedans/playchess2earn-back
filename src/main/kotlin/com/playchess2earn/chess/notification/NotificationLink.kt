package com.playchess2earn.chess.notification

/**
 * The client route a notification points at — the "every type leads to its own
 * screen" map, kept on the server.
 *
 * It lives here rather than in the Flutter client for the same reason the
 * notification email composes its own `ctaUrl`: a type's destination is one
 * decision, and a copy of the table in each client drifts the first time a
 * route moves. The client just follows [link].
 *
 * Paths are client routes, matching `lib/src/app/router/routes.dart`. Anything
 * a row is missing — a `lobbyGame` that was deleted, a [Notification.targetId]
 * that predates the column — degrades to [HOME] rather than producing a broken
 * deep link.
 */
private const val HOME = "/"

/** Profile tabs; the profile route is `/@me/:tab`. */
private const val MY_WALLET = "/@me/wallet"
private const val MY_TRIBUNAL = "/@me/tribunal"
private const val APPEAL = "/appeal"

/** The Settings section holding the auto-withdrawal instruction. */
private const val PAYMENT_SETTINGS = "/settings/payments"

/** The Settings section holding the limits, timeouts and self-exclusion. */
private const val RESPONSIBLE_SETTINGS = "/settings/responsible-play"

/** The brands the viewer acts for, when the notification names none. */
private const val BRANDS = "/brand"

/** The inbox, when the thread id did not survive onto the row. */
private const val MESSAGES = "/messages"

/** Where identity verification is done, and where a decision is read. */
private const val VERIFICATION_SETTINGS = "/settings/verification"

fun linkFor(notification: Notification): String {
    val game = notification.lobbyGame?.id
    val target = notification.targetId
    val sender = notification.fromUser?.nickname

    return when (notification.type) {
        // Board-shaped: the game the notification is about. The invite opens
        // the lobby game so the accept/decline buttons have something to act
        // on; the rest open the board itself. Same route either way.
        NotificationType.INVITE_TO_GAME,
        NotificationType.GAME_ACCEPTED,
        NotificationType.GAME_DECLINED,
        NotificationType.YOUR_MOVE,
        NotificationType.TOURNAMENT_GAME_READY,
        NotificationType.GAME_STAKE_WON,
        NotificationType.GAME_STAKE_LOST,
        -> game?.let { "/$it" } ?: HOME

        // The game the refund is for, carried in targetId rather than through a
        // LobbyGame relation — the refund knows a game id, and hanging a JPA
        // association off the notification row for one type is not worth it.
        NotificationType.FAIRPLAY_REFUND_PAID,
        -> target?.let { "/$it" } ?: MY_WALLET

        NotificationType.TOURNAMENT_STARTING,
        NotificationType.TOURNAMENT_PRIZE_WON,
        -> target?.let { "/tournament/$it" } ?: HOME

        // The verdict opens the case it decided: the client parses `?case=` and
        // expands that row in the archive, and until EG-673 nothing built the
        // address. Without a case named — an older row — the plain tab, never
        // an address with a hole in it.
        NotificationType.TRIBUNAL_VERDICT,
        -> target?.let { "$MY_TRIBUNAL?case=$it" } ?: MY_TRIBUNAL

        // The queue, not a case: this one is "something is waiting for you",
        // and the case it names is the one the reviewer must not be pointed at
        // before they have read the list.
        NotificationType.TRIBUNAL_CASE_OPENED,
        -> MY_TRIBUNAL

        // The archive, on the same tab, is where the overturn is published
        // against the case (EG-571) — and now at the case itself.
        NotificationType.FAIRPLAY_VERDICT_OVERTURNED,
        -> target?.let { "$MY_TRIBUNAL?case=$it" } ?: MY_TRIBUNAL

        // The appeal screen, not the Tribunal tab: this is the one page that
        // renders the decision, and it stays reachable after the lock is lifted.
        NotificationType.TRIBUNAL_APPEAL_DECIDED,
        -> APPEAL

        // The request's own status screen, which has existed the whole time —
        // these two used to land on the wallet and leave the reader to find the
        // row themselves.
        NotificationType.AUTO_WITHDRAWAL_FILED,
        NotificationType.AUTO_WITHDRAWAL_APPROVED,
        -> target?.let { "/wallet/withdraw/$it" } ?: MY_WALLET

        NotificationType.DEPOSIT_CREDITED,
        NotificationType.PUZZLE_PAYOUT_CREDITED,
        -> MY_WALLET

        // The case the refusal opened is where it is answered.
        NotificationType.PUZZLE_PAYOUT_REFUSED,
        -> MY_TRIBUNAL

        // Where the limit was set is where its consequence is read, and where a
        // player who has changed their mind about a raise goes to undo it.
        NotificationType.RESPONSIBLE_LIMIT_RAISED,
        NotificationType.RESPONSIBLE_BREAK_ENDED,
        -> RESPONSIBLE_SETTINGS

        // Not the wallet: the instruction stopped, and the only useful thing to
        // do about it is turn it back on, which happens in Settings.
        NotificationType.AUTO_WITHDRAWAL_PAUSED -> PAYMENT_SETTINGS

        // The brand's own dashboard: the invite is about a team you just
        // joined, and the settlement is a figure only that page reconciles.
        NotificationType.SPONSOR_INVITE,
        NotificationType.SPONSORSHIP_SETTLED,
        -> target?.let { "/brand/$it" } ?: BRANDS

        // The thread itself, so the bell lands where the message is rather than
        // on an inbox the reader still has to search.
        NotificationType.DIRECT_MESSAGE -> target?.let { "/messages/$it" } ?: MESSAGES

        // Approved lands on the badge; rejected lands on the re-upload form.
        // One screen, so one link.
        NotificationType.KYC_APPROVED,
        NotificationType.KYC_REJECTED,
        -> VERIFICATION_SETTINGS

        // The lobby, not the board: what the reader wants is the Boost button
        // on their own strip, and the game has not started — there is nothing
        // on its board to look at.
        NotificationType.LOBBY_GAME_OUTBID -> HOME

        NotificationType.FRIENDSHIP_REQUESTED,
        NotificationType.FRIENDSHIP_ACCEPTED,
        NotificationType.FRIENDSHIP_REMOVED,
        NotificationType.FRIENDSHIP_DECLINED,
        NotificationType.FOLLOWED,
        -> sender?.let { "/@$it" } ?: HOME
    }
}
