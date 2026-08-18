package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal

data class SendEmailEvent(
    val email: EmailDto,
)

data class CreateLiveKitRoomEvent(
    val gameId: String,
)

data class DeleteLiveKitRoomEvent(
    val gameId: String,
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

data class LobbyGameCanceledEvent(
    val canceledByUserId: Long,
    val lobbyGameId: String,
)

data class NotificationInviteDeclinedEvent(
    val declinedByUserId: Long,
    val lobbyGameId: String,
)

data class FriendshipRequestedEvent(
    val requesterId: Long,
    val addresseeId: Long,
)

data class FriendshipRequestAcceptedEvent(
    val requesterId: Long,
    val addresseeId: Long,
)

data class FriendshipRequestDeclinedEvent(
    val requesterId: Long,
    val addresseeId: Long,
)

data class FriendshipRemovedEvent(
    val removedByUserId: Long,
    val otherUserId: Long,
)

data class FollowedEvent(
    val followerId: Long,
    val followeeId: Long,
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
)
