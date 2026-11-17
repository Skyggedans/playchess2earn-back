package com.playchess2earn.chess.notification

/**
 * The button a row offers beside its headline (mockup `.nf-cta`, EG-761).
 *
 * A kind rather than a label: the client owns the words and their language,
 * the server decides which rows deserve a button. The button follows the row's
 * link, so a kind never names a destination of its own. The client mirrors it
 * with an `unknown` fallback that draws no button.
 *
 * Derived from the type, never stored — like [NotificationPriority].
 */
enum class NotificationCta {
    /** "Make your move" — the board waiting on the reader. */
    MAKE_MOVE,

    /** "Play" — an arena board that is ready. */
    PLAY_GAME,

    /** "Go to lobby" — the tournament about to start. */
    OPEN_TOURNAMENT,
}

/**
 * The button for [type], or none.
 *
 * None when [link] fell back to the home route: the row's game or tournament
 * did not survive onto it, and a "Make your move" that lands on the lobby is a
 * promise the tap does not keep.
 */
fun ctaFor(
    type: NotificationType,
    link: String,
): NotificationCta? {
    if (link == "/") return null

    return when (type) {
        NotificationType.YOUR_MOVE -> NotificationCta.MAKE_MOVE
        NotificationType.TOURNAMENT_GAME_READY -> NotificationCta.PLAY_GAME
        NotificationType.TOURNAMENT_STARTING -> NotificationCta.OPEN_TOURNAMENT
        else -> null
    }
}
