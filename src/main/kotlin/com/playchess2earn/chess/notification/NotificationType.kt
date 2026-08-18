package com.playchess2earn.chess.notification

enum class NotificationType {
    INVITE_TO_GAME,
    GAME_ACCEPTED,
    GAME_DECLINED,
    FRIENDSHIP_REQUESTED,
    FRIENDSHIP_ACCEPTED,
    FRIENDSHIP_REMOVED,
    FRIENDSHIP_DECLINED,
    FOLLOWED,
    TRIBUNAL_VERDICT,
    TRIBUNAL_CASE_OPENED,

    /**
     * The arena paired you and your board is open. The tournament FAQ tells
     * players it is safe to play in another tab while they wait, which is a
     * promise only this notification keeps.
     */
    TOURNAMENT_GAME_READY,

    /** A tournament settled and you were in the money. */
    TOURNAMENT_PRIZE_WON,

    /**
     * A standing auto-withdrawal instruction filed a request. Money leaving on a
     * schedule that nobody announced is money the owner learns about from the
     * chain, which is too late to object.
     */
    AUTO_WITHDRAWAL_FILED,
}
