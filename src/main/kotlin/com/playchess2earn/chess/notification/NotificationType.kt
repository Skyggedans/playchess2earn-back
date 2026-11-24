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
     * The appeal you filed has been decided, either way.
     *
     * Separate from [TRIBUNAL_VERDICT] because it is the answer to a question the
     * player asked, not a judgement passed on them — and because the appeal screen
     * promises in writing that the decision arrives by e-mail as well as on the
     * page, which is a promise only its own type can keep.
     */
    TRIBUNAL_APPEAL_DECIDED,

    /**
     * A Tribunal confirmed that somebody cheated you, and your stake and rating
     * have been put back. Nothing is asked of the player — it is a receipt.
     */
    FAIRPLAY_REFUND_PAID,

    /**
     * A guilty verdict on the other player of one of your games was overturned
     * on appeal (EG-571): the game's result stands again. When that verdict had
     * refunded you, the refund stays yours — the platform gives the accused back
     * what it took off them, and takes nothing off you.
     */
    FAIRPLAY_VERDICT_OVERTURNED,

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

    /**
     * The opponent moved and the board is waiting on you.
     *
     * Deliberately restricted to untimed (correspondence) games at the
     * publisher. On a clocked board both players are already sitting there and
     * a notification per half-move would be one row, one STOMP frame and one
     * device push every few seconds — the notification that fires on every
     * blitz move is the notification a user turns off, taking the useful ones
     * with it. The correspondence board is the one nobody is watching, which
     * is the only case where this earns its interruption.
     */
    YOUR_MOVE,

    /**
     * A tournament you entered starts shortly. Sent once per tournament, from
     * the schedule tick, to everyone on the entrant list — a seat nobody
     * remembers to claim is an entry fee paid for nothing.
     */
    TOURNAMENT_STARTING,

    /**
     * A staked game settled in your favour: the pot is on your balance, minus
     * the house rake. Split from [GAME_STAKE_LOST] rather than carrying a sign
     * in the message so the tile's colour, icon and copy are decided by the
     * type instead of by parsing money out of a string.
     */
    GAME_STAKE_WON,

    /** A staked game settled against you and your stake went to the opponent. */
    GAME_STAKE_LOST,

    /**
     * An on-chain deposit confirmed and was credited to the balance. The chain
     * confirms on its own schedule, so without this the user is left refreshing
     * the wallet page to find out whether their money arrived.
     */
    DEPOSIT_CREDITED,

    /**
     * A limit raise the player asked for 24 hours ago is now in force.
     *
     * Earns its interruption because the wait is the whole mechanism: the
     * player deliberately deferred a decision, and the only other way to learn
     * it landed is to happen to reopen the settings screen. Never sent for a
     * lowering — that one takes effect while they are looking at it.
     */
    RESPONSIBLE_LIMIT_RAISED,

    /**
     * A timeout the player started has run out, so money play is open again.
     *
     * Only ever for a timeout. A self-exclusion does not end on its own, and
     * telling somebody theirs had "ended" would be worse than saying nothing.
     */
    RESPONSIBLE_BREAK_ENDED,

    /**
     * Somebody added you to a brand's team.
     *
     * Worth an interruption because it is a capability you did not have a
     * second ago: depending on the role it may let you commit that brand's
     * money, and nothing else on the platform would tell you.
     */
    SPONSOR_INVITE,

    /**
     * A tournament your brand funded has settled: this is what became of the
     * contribution.
     *
     * The one moment the brand's money actually moves, and the only way to
     * learn it without opening the dashboard and comparing figures.
     */
    SPONSORSHIP_SETTLED,

    /**
     * Somebody sent you a direct message.
     *
     * Heavily debounced: written only when a thread goes from all-read to
     * has-unread, and DELETED again the moment that thread is read. Without
     * both, a ten-message burst would be ten bell rows and ten pushes, and an
     * inbox already showing the conversation would still be shouting about it.
     */
    DIRECT_MESSAGE,

    /**
     * A person read your identity documents and verified the account.
     *
     * The no-verification cap stops applying; nothing else about the account
     * changes. Worth an interruption because it is the end of a wait somebody
     * was told would take about two hours.
     */
    KYC_APPROVED,

    /**
     * Somebody's boost pushed your own boosted game down the waiting list
     * (EG-372).
     *
     * The one notification the interface promises in writing before it is
     * earned: the boost panel sells the bid with "another player can boost
     * past you. We'll tell you if you slip, so you can decide whether to top
     * up." Only ever sent to a player who had paid for the place they lost.
     */
    LOBBY_GAME_OUTBID,

    /**
     * A document did not pass and needs taking again.
     *
     * The REASON is deliberately not in this notification, nor in the e-mail it
     * triggers. It is free text one person wrote about another's identity
     * papers, and an inbox is a place things get shown to other people — the
     * same call [NotificationService.emailContentFor] already makes for
     * [DIRECT_MESSAGE]. The copy says a decision was made and links to where it
     * can be read behind a login.
     */
    KYC_REJECTED,

    /**
     * Your paid-puzzle winnings cleared their fair-play review and are on the
     * balance (EG-824) — by the automatic check, or by a person. The result
     * card said "under fair-play review"; this is the end of that wait.
     */
    PUZZLE_PAYOUT_CREDITED,

    /**
     * Your paid-puzzle winnings were refused on review (EG-824): they were not
     * credited, and a Tribunal case is open where it can be answered. The
     * reason stays behind the login, as a KYC rejection's does.
     */
    PUZZLE_PAYOUT_REFUSED,
}
