package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal

data class SendEmailEvent(
    val email: EmailDto,
)

/**
 * The game's room, for round [roundNumber]. Every round of a rematch series
 * plays in the one room named after the game (EG-546). Null only in a
 * publication stored before the field existed.
 */
data class CreateLiveKitRoomEvent(
    val gameId: String,
    val roundNumber: Int? = null,
)

/**
 * Round [roundNumber] of the game has ended; its room can go, unless the next
 * round has begun in it (EG-546). Null only in a publication stored before the
 * field existed.
 */
data class DeleteLiveKitRoomEvent(
    val gameId: String,
    val roundNumber: Int? = null,
)

data class StartRecordingEvent(
    val gameId: String,
    val roundNumber: Int,
)

data class StopRecordingEvent(
    val gameId: String,
    val roundNumber: Int,
)

data class EvaluatePositionEvent(
    val gameId: String,
    val roundNumber: Int,
    val moveNumber: Int?,
    val fen: String,
    val variant: GameVariant,
)

data class AnalyzeGameEvent(
    val gameId: String,
    val roundNumber: Int,
)

/**
 * A round reached a real conclusion — one of `GameStatus.FINISHED`, never a
 * cancellation.
 *
 * Re-published on every terminal save, because a rematch round re-saves the
 * already-concluded game. Consumers must therefore be idempotent, exactly as
 * `GameService.creditReferrals` and `creditTrophies` already are.
 *
 * [staked] is carried rather than looked up so a consumer never has to reach
 * into `lobby` to answer "was there money on this".
 */
data class GameConcludedEvent(
    val gameId: String,
    val roundNumber: Int,
    val variant: GameVariant,
    val staked: Boolean,
    val plies: Int,
    /** A seat is one of the platform's bots (EG-882): no deep analysis, no fair-play input. */
    val botGame: Boolean = false,
)

/** A round's deep analysis reached READY, so its per-ply data can be read. */
data class GameAnalysisReadyEvent(
    val gameId: String,
    val roundNumber: Int,
)

data class StompSendEvent(
    val destination: String,
    val payload: Any,
)

data class StompSendToUserEvent(
    val user: String,
    val destination: String,
    val payload: Any,
)

/**
 * A direct message landed.
 *
 * Rides `shared/event` in both directions so `chat` and `notification` never
 * import each other — the recurring `ModularityTests` failure this package
 * exists to prevent.
 *
 * [isFirstUnread] is the debounce: true only when the thread goes from
 * all-read to has-unread. Without it a ten-message burst is ten bell rows and
 * ten pushes.
 */
data class DirectMessageSentEvent(
    val conversationId: Long,
    val fromUserId: Long,
    val toUserId: Long,
    val preview: String,
    val isFirstUnread: Boolean,
)

/** A thread was read, so the notification about it has nothing left to say. */
data class DirectConversationReadEvent(
    val conversationId: Long,
    val readerUserId: Long,
)

data class LobbyGameCreatedEvent(
    val lobbyGameId: String,
)

data class LobbyGameInvitedEvent(
    val invitedUserId: Long,
    val lobbyGameId: String,
)

data class LobbyGameAcceptedEvent(
    val acceptedByUserId: Long,
    val lobbyGameId: String,
)

data class LobbyGameReadyToStartEvent(
    val lobbyGameId: String,
)

/**
 * Somebody's boost moved [lobbyGameId] down the waiting list, past a bid its
 * own owner had paid for (EG-372).
 *
 * Raised by the lobby, which owns the ordering rule, rather than computed
 * where it is delivered: who was overtaken is a question only `LobbyListOrder`
 * can answer. One event per game that slipped.
 *
 * [byCommission] is the bid that did it — on the row, not the increment — and
 * is part of what tells one slip from the next, so a second boost past the
 * same game is a second notification rather than a repeat.
 */
data class LobbyGameOutbidEvent(
    val outbidUserId: Long,
    val lobbyGameId: String,
    val byUserId: Long,
    val byCommission: BigDecimal,
)

data class LobbyGameCanceledEvent(
    val canceledByUserId: Long,
    val lobbyGameId: String,
)

data class NotificationInviteDeclinedEvent(
    val declinedByUserId: Long,
    val lobbyGameId: String,
)

/**
 * [friendshipId]: the request's row, which tells this request from one sent
 * again after a decline. Null only in a publication stored before the field existed (EG-544).
 */
data class FriendshipRequestedEvent(
    val requesterId: Long,
    val addresseeId: Long,
    val friendshipId: Long? = null,
)

/** [friendshipId]: the request's row. Null only in a publication stored before the field existed (EG-544). */
data class FriendshipRequestAcceptedEvent(
    val requesterId: Long,
    val addresseeId: Long,
    val friendshipId: Long? = null,
)

/** [friendshipId]: the declined request's row, now deleted. Null only in a publication stored before the field existed (EG-544). */
data class FriendshipRequestDeclinedEvent(
    val requesterId: Long,
    val addresseeId: Long,
    val friendshipId: Long? = null,
)

/**
 * The requester withdrew a request the addressee had not answered.
 *
 * Deliberately NOT the mirror of [FriendshipRequestDeclinedEvent]: declining is
 * an answer and the requester is told, withdrawing is a retraction and the
 * addressee is not. All it does is take back the pending notification, which may
 * well never have been read.
 */
data class FriendshipRequestCancelledEvent(
    val requesterId: Long,
    val addresseeId: Long,
)

/** [friendshipId]: the ended friendship's row, now deleted. Null only in a publication stored before the field existed (EG-544). */
data class FriendshipRemovedEvent(
    val removedByUserId: Long,
    val otherUserId: Long,
    val friendshipId: Long? = null,
)

/** [followId]: the follow's row; following again after an unfollow is a new one. Null only in a publication stored before the field existed (EG-544). */
data class FollowedEvent(
    val followerId: Long,
    val followeeId: Long,
    val followId: Long? = null,
)

data class TribunalCaseOpenedEvent(
    val caseId: Long,
    val reviewerUserIds: List<Long>,
)

data class TribunalVerdictEvent(
    val caseId: Long,
    val accusedUserId: Long,
    val guilty: Boolean,
)

/**
 * An appeal has been decided.
 *
 * Deliberately NOT a [TribunalVerdictEvent] on the appeal case, even though an
 * appeal IS a case. That event's only consumer says "A Tribunal upheld a case
 * about you" / "dismissed a case about you", and neither sentence is true of an
 * appeal: upholding an appeal is good news for the accused, and dismissing one
 * is not the case being dropped. Same shape, opposite meaning, so it needs its
 * own event rather than a boolean nobody reading the listener would notice.
 *
 * [overturned] is the appellant's outcome, not the panel's verdict: it is true
 * when the appeal panel voted NOT_GUILTY on the original accusation.
 */
data class TribunalAppealDecidedEvent(
    val appealCaseId: Long,
    val originalCaseId: Long,
    val accusedUserId: Long,
    val overturned: Boolean,
)

/**
 * A confirmed cheat's victim has been paid back.
 *
 * Carries [gameId] rather than the case, because the game is what the player
 * remembers and what the notification links to. [ratingRestored] is null when
 * there was nothing to work from — a casual game, or no rating history row for
 * it — and the copy must then simply not mention rating.
 */
data class FairPlayRefundPaidEvent(
    val caseId: Long,
    val victimUserId: Long,
    val gameId: String,
    val amountUsd: java.math.BigDecimal,
    val ratingRestored: Int?,
)

/**
 * A guilty fair-play verdict was overturned on appeal, and [opponentUserId] —
 * the player on the other side of the board — is told (EG-571).
 *
 * [caseId] is the overturned case, the number the opponent was told about when
 * it paid them. [refundUsd] is what that verdict refunded them, which they keep;
 * null when it refunded nothing, and the copy must then not mention money.
 */
data class FairPlayVerdictOverturnedEvent(
    val caseId: Long,
    val opponentUserId: Long,
    val refundUsd: BigDecimal?,
)

/**
 * The arena opened a board for [userId].
 *
 * Carries the lobby game id rather than the tournament, because what the player
 * needs is the way to the board — the notification's call to action is the game
 * itself.
 */
data class TournamentGameReadyEvent(
    val userId: Long,
    val lobbyGameId: String,
)

/** [userId] finished in the money in [tournamentId]. */
data class TournamentPrizeWonEvent(
    val userId: Long,
    val tournamentId: String,
    val tournamentName: String,
    val place: Int,
)

/**
 * A standing instruction filed a withdrawal of [amountUsd] for [userId].
 *
 * [autoApproved] mirrors the withdrawal's resulting status without this event
 * — or any of its `notification`-module consumers — importing `crypto`'s own
 * status type: `true` when the amount cleared under the auto-approve
 * threshold with no fair-play hold open, `false` when it is waiting on a
 * human. Neither case means the money has moved — approval is not a send;
 * `CryptoWithdrawalProcessor` still has to broadcast it.
 */
data class AutoWithdrawalFiledEvent(
    val userId: Long,
    val amountUsd: BigDecimal,
    val autoApproved: Boolean,
    /**
     * The withdrawal the notification is about, so its bell can land on the
     * request's own status screen rather than on the wallet at large.
     */
    val withdrawalId: Long,
)

/**
 * A standing auto-withdrawal instruction was switched off because the
 * withdrawal it filed for [userId] ended without paying out.
 *
 * The instruction's reserve is the scheduler's whole idempotency mechanism —
 * the next tick reads a lower balance and files nothing — but both terminal
 * non-COMPLETED outcomes give the reserve back, with nobody in the loop for
 * an on-chain failure. Left running, the same excess would re-file against
 * the same destination on every following tick; this event both records that
 * the instruction stopped and tells its owner why.
 *
 * [failed] mirrors the withdrawal's resulting status without this event — or
 * its `notification`-module consumer — importing `crypto`'s own status type:
 * `true` when the on-chain transaction reverted, `false` when an admin
 * rejected the request. [withdrawalId]: the withdrawal that paused it. Null only in a publication stored before the field existed (EG-544).
 */
data class AutoWithdrawalPausedEvent(
    val userId: Long,
    val failed: Boolean,
    val withdrawalId: Long? = null,
)

/**
 * The opponent moved and [userId]'s board is waiting on them.
 *
 * Published **only for untimed (correspondence) boards** — see
 * [com.playchess2earn.chess.notification.NotificationType.YOUR_MOVE]. The gate
 * lives at the publisher rather than in the notification module so the event
 * itself never has to be filtered: if this fires, it is worth an interruption.
 */
data class YourMoveEvent(
    val userId: Long,
    val lobbyGameId: String,
    val fromUserId: Long,
    /**
     * The round and the ply the move made, which tell one nudge from the
     * next. Null only in a publication stored before the fields existed
     * (EG-544).
     */
    val roundNumber: Int? = null,
    val ply: Int? = null,
)

/**
 * [tournamentId] starts shortly and [userIds] are entered in it.
 *
 * Fanned out as one event rather than one per entrant so the schedule tick can
 * stamp the tournament as reminded in the same transaction that decides who to
 * remind — the alternative leaks a duplicate reminder to everybody whenever the
 * tick is retried.
 */
data class TournamentStartingEvent(
    val userIds: List<Long>,
    val tournamentId: String,
    val tournamentName: String,
    val startsInMinutes: Long,
    /**
     * When it starts, in epoch milliseconds — what the row counts down to
     * (EG-761). Null only in a publication stored before the field existed;
     * the row then counts down from [startsInMinutes].
     */
    val startsAt: Long? = null,
    /** The pool it advertises, rake taken; null in an older publication. */
    val prizeFund: BigDecimal? = null,
)

/**
 * A staked game settled: [winnerUserId] took the pot from [loserUserId], or
 * both got their stake back when [isDraw].
 *
 * [stake] and [rake] are carried rather than looked up so a consumer never has
 * to reach into `lobby` for the economics — the same reasoning as
 * [GameConcludedEvent.staked]. Published whether or not the ledger actually
 * moved: with `money.enforce` off the arithmetic is identical and the result
 * screen already shows the same breakdown, so the notification would otherwise
 * disagree with the screen it links to.
 */
data class GameStakeSettledEvent(
    val lobbyGameId: String,
    val winnerUserId: Long?,
    val loserUserId: Long?,
    val whiteUserId: Long,
    val blackUserId: Long,
    val stake: BigDecimal,
    val rake: BigDecimal,
    val isDraw: Boolean,
    /** The round that settled. Null only in a publication stored before the field existed (EG-544). */
    val roundNumber: Int? = null,
)

/**
 * A confirmed on-chain deposit of [amountUsd] was credited to [userId].
 *
 * The chain confirms on its own schedule, long after the user closed the
 * deposit screen — without this the only way to find out the money landed is to
 * keep reloading the wallet.
 */
data class DepositCreditedEvent(
    val userId: Long,
    val amountUsd: BigDecimal,
    val token: String,
    val network: String,
    /** The deposit's row. Null only in a publication stored before the field existed (EG-544). */
    val depositId: Long? = null,
)

/**
 * [userId] self-excluded. [breakId] identifies the row so the answer can be
 * stamped back onto it without the answering module reading the table.
 *
 * Carries [permanent] rather than an end date because that is the only part of
 * the term the money side cares about; the exclusion's own module owns the rest.
 * `crypto` listens and returns the balance — an event rather than a port so
 * `responsible` never imports a network or a token type, and `crypto` never
 * learns what a limit is.
 */
data class SelfExclusionStartedEvent(
    val userId: Long,
    val breakId: Long,
    val permanent: Boolean,
)

/**
 * What became of the balance a self-exclusion tried to return.
 *
 * The other half of [SelfExclusionStartedEvent]: it travels back so the
 * takeover panel can say what actually happened — filed, held for want of a
 * destination, or under the payout minimum — instead of promising a payout that
 * never left. [state] is the name of a `ResponsibleBreakPayoutState`, as a
 * String, so neither module has to own the other's enum.
 */
data class SelfExclusionPayoutSettledEvent(
    val userId: Long,
    val breakId: Long,
    val state: String,
    val withdrawalId: Long?,
    val amountUsd: BigDecimal?,
)

/**
 * A limit raise the player asked for 24 hours ago is now in force.
 *
 * Published by the schedule that tidies the change row — NOT by anything that
 * makes the raise take effect, which is computed on read. Without this the only
 * way to learn a raise landed is to open the settings screen and notice the
 * chip is gone.
 */
data class ResponsibleLimitRaiseAppliedEvent(
    val userId: Long,
    val field: String,
    val toUsd: BigDecimal?,
    /** The change row that landed. Null only in a publication stored before the field existed (EG-544). */
    val changeId: Long? = null,
)

/**
 * A timeout ran out, so money play is open again.
 *
 * Only ever fires for a timeout: a self-exclusion does not end on its own, and
 * telling someone their exclusion "ended" when it has not would be worse than
 * silence.
 */
data class ResponsibleBreakEndedEvent(
    val userId: Long,
    /** The timeout that ran out. Null only in a publication stored before the field existed (EG-544). */
    val breakId: Long? = null,
)

/**
 * A sponsored tournament has settled, and this is what became of the brand's
 * contribution.
 *
 * An event rather than a port because the receipt is bookkeeping: it must not
 * be able to break settlement, and it is reconstructible from the ledger if a
 * listener ever drops one. The money has already moved by the time this
 * travels — `sponsor` writes down what happened, it does not decide it.
 *
 * [boostPromised] always equals [boostPaid] plus [boostRefunded]. They are kept
 * apart rather than netted because a brand reconciles against all three.
 */
/**
 * A tournament reached its end, and who was still standing when it did.
 *
 * Distinct from every existing tournament event on purpose. `TournamentPrizeWonEvent`
 * fires only for the players who took money, and `TournamentSponsorSettledEvent`
 * only when a brand funded the thing — neither says "these people turned up and
 * saw it through", which is the only fact about an arena a sponsor may pay for.
 *
 * [finishers] deliberately carries no places and no scores. A listener that
 * wanted to reward the winner could not learn who that was from this event, and
 * that is the point: see `MissionSignal`.
 *
 * "Finished" means registered to the end and having played at least one game.
 * An arena has no rounds, so there is no completeness to measure — somebody who
 * withdrew did not finish, and somebody who joined and never got paired did not
 * either.
 */
/**
 * A referral became real: the invitee played a staked game.
 *
 * Published from inside the ACTIVE guard that already makes activation happen
 * once per invitee, so this fires exactly once however many rematch rounds
 * re-run the path that triggers it.
 *
 * The platform's own referral bonus is unaffected — a sponsor mission on top of
 * it pays the referrer twice for the same friend, which is the intent.
 */
/**
 * Somebody solved a puzzle, and where that leaves their streak.
 *
 * The first domain event the `puzzle` module has ever published — until now it
 * only broadcast over STOMP, which nothing server-side can listen to.
 *
 * [dayStreak] is the streak **after** folding this solve in, and it is a
 * calendar-day streak kept platform-wide. It is not "three during this event",
 * and a mission built on it has to say days.
 *
 * [isFirstToday] distinguishes the day's first solve from the fifth, so a
 * once-a-day mission does not have to guess.
 */
data class PuzzleSolvedEvent(
    val userId: Long,
    val dayStreak: Int,
    val isFirstToday: Boolean,
    /**
     * When the puzzle was solved, in epoch milliseconds, stamped by the
     * publisher.
     *
     * A listener that keys anything by day reads this, never its own clock: a
     * publication can be delivered again minutes later (EG-510), and keyed by
     * a delivery after UTC midnight it lands in the next day. Milliseconds
     * rather than an `Instant` because Modulith serialises events with the
     * primary `ObjectMapper`, which has no JSR-310 module.
     *
     * Null only on a publication stored before the field existed.
     */
    val occurredAt: Long? = null,
)

data class ReferralActivatedEvent(
    val referrerUserId: Long,
    val inviteeUserId: Long,
    /** When the referral activated; see [PuzzleSolvedEvent.occurredAt]. */
    val occurredAt: Long? = null,
)

data class TournamentCompletedEvent(
    val tournamentId: String,
    /** Who finished, and how many games each of them played. */
    val finishers: Map<Long, Int>,
    /** When the tournament completed; see [PuzzleSolvedEvent.occurredAt]. */
    val occurredAt: Long? = null,
)

data class TournamentSponsorSettledEvent(
    val tournamentId: String,
    val sponsorId: Long,
    /**
     * Carried on the event rather than looked up by the consumers.
     *
     * `notification` writes the message and the deep link from these, and
     * having to resolve a brand for them would mean `notification` importing
     * `sponsor` — for two strings that were already in hand when the event was
     * published.
     */
    val sponsorSlug: String,
    val sponsorName: String,
    val funderUserId: Long,
    val boostPromised: BigDecimal,
    val boostPaid: BigDecimal,
    val boostRefunded: BigDecimal,
)

/**
 * Somebody was added to a brand's team.
 *
 * An event rather than a direct call so `sponsor` never imports
 * `notification` — the same shape every other module here uses to tell
 * somebody something.
 */
data class SponsorMemberInvitedEvent(
    val userId: Long,
    val sponsorSlug: String,
    val sponsorName: String,
    val invitedByUserId: Long,
    val role: String,
    /** The membership row; added again after a removal is a new one. Null only in a publication stored before the field existed (EG-544). */
    val memberId: Long? = null,
)

/**
 * A person read somebody's identity documents and decided.
 *
 * An event rather than a direct call so `kyc` never imports `notification`, the
 * shape every other module here uses to tell somebody something.
 *
 * It carries the outcome and nothing else. The reviewer's reason stays behind
 * the login: it is free text one person wrote about another's identity papers,
 * and an inbox is not where that belongs.
 */
data class KycDecidedEvent(
    val userId: Long,
    val isApproved: Boolean,
    /** The verification decided; a new submission is a new one. Null only in a publication stored before the field existed (EG-544). */
    val verificationId: Long? = null,
)

/**
 * Somebody closed their account.
 *
 * Published so the modules holding data about them can let it go without `user`
 * having to know which ones those are. What each listener keeps and what it
 * destroys is its own decision — `kyc` destroys the photographs and keeps the
 * record that a decision was made.
 */
data class AccountClosedEvent(
    val userId: Long,
)

/**
 * A paid puzzle payout's fair-play review was decided (EG-824): [credited]
 * true when the winnings reached the balance — by the automatic check or an
 * admin — false when they were refused. [amount] is the winnings in question.
 */
data class PuzzlePayoutDecidedEvent(
    val userId: Long,
    val sessionId: String,
    val amount: BigDecimal,
    val credited: Boolean,
)
