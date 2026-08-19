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
     * A standing auto-withdrawal instruction filed a request that is waiting on
     * a human. Money leaving on a schedule that nobody announced is money the
     * owner learns about from the chain, which is too late to object.
     */
    AUTO_WITHDRAWAL_FILED,

    /**
     * A standing auto-withdrawal instruction's request cleared the
     * auto-approve threshold with no fair-play hold open, so it skipped the
     * human review [AUTO_WITHDRAWAL_FILED] describes. It still has not been
     * sent, though — approval is not a broadcast, so the copy for this type
     * must not claim the funds have moved.
     */
    AUTO_WITHDRAWAL_APPROVED,

    /**
     * A standing auto-withdrawal instruction was switched off because the
     * withdrawal it filed was rejected on review or failed on-chain — either
     * way the reserved funds returned to the balance with nobody in the loop
     * to notice, so left running the instruction would refile the identical
     * request every following tick. This is what tells the owner it stopped,
     * and that they can turn it back on in Settings once whatever caused it
     * is fixed.
     */
    AUTO_WITHDRAWAL_PAUSED,
}
