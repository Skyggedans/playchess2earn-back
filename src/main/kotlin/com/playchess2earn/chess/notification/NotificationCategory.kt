package com.playchess2earn.chess.notification

import com.playchess2earn.chess.settings.UserSettings

/**
 * The user-facing notification categories shown as rows in the Settings →
 * Notifications matrix. Each category carries an independent push/email switch
 * on [com.playchess2earn.chess.settings.UserSettings]; this enum is the join key
 * between a concrete [NotificationType] and those switches.
 *
 * Every category now has at least one [NotificationType] behind it. Adding a
 * type only needs an entry in [category] for it to start respecting the user's
 * toggle automatically — which is how the tournament, correspondence-move,
 * stake-settled and deposit types were all wired in.
 */
enum class NotificationCategory {
    YOUR_MOVE,
    FRIEND_CHALLENGES,
    FRIENDS_SOCIAL,
    TOURNAMENT_STARTING,
    PAIRINGS,
    STAKE_SETTLED,
    DEPOSITS_WITHDRAWALS,
    TRIBUNAL,
}

/**
 * The category whose push/email switches govern this notification type, or
 * `null` when the type is always delivered regardless of preferences.
 *
 * `GAME_ACCEPTED` / `GAME_DECLINED` are intentionally unmapped: they are the
 * outcome of a challenge the recipient themselves sent, not an inbound
 * "friend challenge", so muting that category must not hide them.
 */
val NotificationType.category: NotificationCategory?
    get() =
        when (this) {
            NotificationType.INVITE_TO_GAME -> NotificationCategory.FRIEND_CHALLENGES

            NotificationType.FRIENDSHIP_REQUESTED,
            NotificationType.FRIENDSHIP_ACCEPTED,
            NotificationType.FRIENDSHIP_REMOVED,
            NotificationType.FRIENDSHIP_DECLINED,
            NotificationType.FOLLOWED,
            -> NotificationCategory.FRIENDS_SOCIAL

            NotificationType.TRIBUNAL_VERDICT,
            NotificationType.TRIBUNAL_CASE_OPENED,
            NotificationType.TRIBUNAL_APPEAL_DECIDED,
            -> NotificationCategory.TRIBUNAL

            // The categories were pre-wired for this; the types simply arrived
            // later. A pairing is the arena telling you a board is open, and a
            // prize is a stake settling.
            NotificationType.TOURNAMENT_GAME_READY -> NotificationCategory.PAIRINGS

            NotificationType.TOURNAMENT_PRIZE_WON -> NotificationCategory.STAKE_SETTLED

            // Money leaving the account belongs with deposits/withdrawals, not
            // with STAKE_SETTLED — that category is per-game settlement noise,
            // and deliverInApp() skips persisting the row entirely when its
            // push preference is off. Filed under the wrong category, a user
            // who muted game noise would have no record anywhere that money
            // left their account.
            NotificationType.AUTO_WITHDRAWAL_FILED,
            NotificationType.AUTO_WITHDRAWAL_APPROVED,
            NotificationType.AUTO_WITHDRAWAL_PAUSED,
            -> NotificationCategory.DEPOSITS_WITHDRAWALS

            // The last two categories that had no type behind them. Until
            // these arrived, "Your move" and "Tournament starting" were two
            // switches in Settings that governed nothing.
            NotificationType.YOUR_MOVE -> NotificationCategory.YOUR_MOVE

            NotificationType.TOURNAMENT_STARTING -> NotificationCategory.TOURNAMENT_STARTING

            NotificationType.GAME_STAKE_WON,
            NotificationType.GAME_STAKE_LOST,
            -> NotificationCategory.STAKE_SETTLED

            NotificationType.DEPOSIT_CREDITED -> NotificationCategory.DEPOSITS_WITHDRAWALS

            // Money arriving, or not arriving, after a wait the player was told
            // about (EG-824): filed with deposits for the reason below.
            NotificationType.PUZZLE_PAYOUT_CREDITED,
            NotificationType.PUZZLE_PAYOUT_REFUSED,
            -> NotificationCategory.DEPOSITS_WITHDRAWALS

            // Filed with deposits, not with STAKE_SETTLED, for exactly the reason
            // spelled out above: deliverInApp() skips PERSISTING the row when a
            // category's push switch is off, and STAKE_SETTLED is the per-game
            // noise people mute. Money arriving unannounced, with no record
            // anywhere, is not an acceptable outcome.
            NotificationType.FAIRPLAY_REFUND_PAID -> NotificationCategory.DEPOSITS_WITHDRAWALS

            // Filed with the refund it is about (EG-571): whoever was told the
            // money arrived is told it stays, under the same switch.
            NotificationType.FAIRPLAY_VERDICT_OVERTURNED -> NotificationCategory.DEPOSITS_WITHDRAWALS

            // Money leaving a member's own balance, so it belongs with the rest
            // of what moves on it.
            NotificationType.SPONSORSHIP_SETTLED -> NotificationCategory.DEPOSITS_WITHDRAWALS

            NotificationType.SPONSOR_INVITE -> NotificationCategory.FRIENDS_SOCIAL

            // An existing category rather than a new one, which is what saves a
            // `user_settings` column and a settings migration: somebody who has
            // muted social noise has muted this too, and that is the right
            // reading of what they asked for.
            NotificationType.DIRECT_MESSAGE -> NotificationCategory.FRIENDS_SOCIAL

            // Mapped rather than left null, and to this row specifically:
            // `deliverInApp` only sends e-mail inside the `category != null`
            // branch, so a null here would silently take away the channel a
            // rejected submission most needs. Money in and out is the right
            // home — a verification decision is the gate on money out.
            NotificationType.KYC_APPROVED,
            NotificationType.KYC_REJECTED,
            -> NotificationCategory.DEPOSITS_WITHDRAWALS

            // Deliberately unmapped, so `category == null` and these are always
            // delivered. A responsible-gaming notice is not product noise the
            // player can be allowed to mute: `deliverInApp` skips PERSISTING
            // the row when a category's push switch is off, and a compliance
            // message with no record anywhere is the one outcome that is not
            // acceptable.
            NotificationType.RESPONSIBLE_LIMIT_RAISED,
            NotificationType.RESPONSIBLE_BREAK_ENDED,
            -> null

            NotificationType.GAME_ACCEPTED,
            NotificationType.GAME_DECLINED,
            -> null

            // Deliberately unmapped, for the same reason as the two above:
            // this is the outcome of something the recipient paid for, under a
            // sentence the boost panel printed before it took their money
            // ("We'll tell you if you slip"). Filing it under a category would
            // let an unrelated switch — game noise, social noise — take away a
            // promise that was made unconditionally.
            NotificationType.LOBBY_GAME_OUTBID -> null
        }

/**
 * Whether the user wants an in-app / device (push) alert for this [category].
 *
 * These live in the `notification` module (not on [UserSettings]) so the
 * settings module stays free of any notification-type dependency — the module
 * edge only ever points notification → settings.
 */
fun UserSettings.pushEnabled(category: NotificationCategory): Boolean =
    when (category) {
        NotificationCategory.YOUR_MOVE -> notifyYourMovePush
        NotificationCategory.FRIEND_CHALLENGES -> notifyFriendChallengesPush
        NotificationCategory.FRIENDS_SOCIAL -> notifyFriendsSocialPush
        NotificationCategory.TOURNAMENT_STARTING -> notifyTournamentStartingPush
        NotificationCategory.PAIRINGS -> notifyPairingsPush
        NotificationCategory.STAKE_SETTLED -> notifyStakeSettledPush
        NotificationCategory.DEPOSITS_WITHDRAWALS -> notifyDepositsWithdrawalsPush
        NotificationCategory.TRIBUNAL -> notifyTribunalPush
    }

/** Whether the user wants an email for this [category]. */
fun UserSettings.emailEnabled(category: NotificationCategory): Boolean =
    when (category) {
        NotificationCategory.YOUR_MOVE -> notifyYourMoveEmail
        NotificationCategory.FRIEND_CHALLENGES -> notifyFriendChallengesEmail
        NotificationCategory.FRIENDS_SOCIAL -> notifyFriendsSocialEmail
        NotificationCategory.TOURNAMENT_STARTING -> notifyTournamentStartingEmail
        NotificationCategory.PAIRINGS -> notifyPairingsEmail
        NotificationCategory.STAKE_SETTLED -> notifyStakeSettledEmail
        NotificationCategory.DEPOSITS_WITHDRAWALS -> notifyDepositsWithdrawalsEmail
        NotificationCategory.TRIBUNAL -> notifyTribunalEmail
    }
