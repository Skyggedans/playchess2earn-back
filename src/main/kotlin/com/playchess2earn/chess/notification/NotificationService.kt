package com.playchess2earn.chess.notification

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.event.*
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

@Service
class NotificationService(
    private val notificationMapper: NotificationMapper,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val userService: UserService,
    private val userRepository: UserRepository,
    private val lobbyRepository: LobbyRepository,
    private val lobbyService: LobbyService,
    private val friendService: FriendService,
    private val userSettingsRepository: UserSettingsRepository,
    private val pushService: PushService,
    @param:Value("\${urls.web-client:https://dev.playchess2earn.com}")
    private val webClientBaseUrl: String,
    @param:Lazy private val self: NotificationService,
) {
    fun getById(
        authentication: Authentication,
        id: Long,
    ): StompNotificationDto {
        val user = userService.getAuthenticatedUser(authentication)
        val notification =
            notificationRepository
                .findByIdAndToUserId(id, user.id!!)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        return notificationMapper.mapToStompDto(notification)
    }

    fun getAllUnread(authentication: Authentication): List<StompNotificationDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return getAllUnread(user.id!!)
    }

    fun getAllUnread(userId: Long): List<StompNotificationDto> =
        notificationRepository
            .findAllByToUserIdAndRead(userId, false)
            .map { notification ->
                notificationMapper.mapToStompDto(notification)
            }

    @Transactional
    fun delete(
        authentication: Authentication,
        id: Long,
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification =
            notificationRepository
                .findByIdAndToUserId(id, user.id!!)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        notificationRepository.delete(notification)
    }

    @Transactional
    fun deleteAll(authentication: Authentication) {
        val user = userService.getAuthenticatedUser(authentication)

        notificationRepository.deleteByToUserId(user.id!!)
    }

    @Transactional
    fun accept(
        authentication: Authentication,
        id: Long,
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification =
            notificationRepository.findByIdAndToUserId(id, user.id!!)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        when (notification.type) {
            NotificationType.INVITE_TO_GAME -> {
                // Same path as accepting from the challenges panel: reserves the
                // accepter's stake, seats them and starts the game. The
                // GAME_ACCEPTED reply to the challenger is sent by
                // onLobbyGameAccepted.
                lobbyService.acceptGame(user, notification.lobbyGame!!.id)
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                // The FRIENDSHIP_ACCEPTED reply to the requester is sent by
                // onFriendshipRequestAccepted, so accepting from the bell and
                // from the friends screen notify the requester identically.
                friendService.accept(user, notification.fromUser!!.id!!)
            }

            else -> {}
        }

        notificationRepository.delete(notification)
    }

    @Transactional
    fun decline(
        authentication: Authentication,
        id: Long,
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val notification =
            notificationRepository
                .findByIdAndToUserId(id, user.id!!)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")

        when (notification.type) {
            NotificationType.GAME_ACCEPTED,
            NotificationType.INVITE_TO_GAME,
            -> {
                val game = notification.lobbyGame!!

                eventPublisher.publishEvent(NotificationInviteDeclinedEvent(user.id!!, game.id))
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                friendService.decline(user, notification.fromUser!!.id!!)
            }

            else -> {}
        }

        notificationRepository.delete(notification)
    }

    fun sendAllUnread(userId: Long) {
        val notifications = getAllUnread(userId)

        eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_NOTIFICATIONS, notifications))
    }

    @ApplicationModuleListener
    fun onLobbyGameInvited(event: LobbyGameInvitedEvent) {
        val toUser =
            userRepository.findById(event.invitedUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.invitedUserId} not found")
            }
        val game =
            lobbyRepository.findById(event.lobbyGameId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Lobby game ${event.lobbyGameId} not found")
            }

        self.sendInviteToGame(toUser, game)
    }

    @ApplicationModuleListener
    fun onLobbyGameAccepted(event: LobbyGameAcceptedEvent) {
        val byUser =
            userRepository.findById(event.acceptedByUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.acceptedByUserId} not found")
            }
        val game =
            lobbyRepository.findById(event.lobbyGameId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Lobby game ${event.lobbyGameId} not found")
            }

        self.deleteInviteNotifications(game.id)
        self.sendGameAccepted(byUser, game)
    }

    @ApplicationModuleListener
    fun onLobbyGameCanceled(event: LobbyGameCanceledEvent) {
        val game =
            lobbyRepository.findById(event.lobbyGameId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Lobby game ${event.lobbyGameId} not found")
            }

        self.deleteInviteNotifications(game.id)

        // A challenge cancelled by the challenged user is a decline — tell the
        // challenger. Cancelled by the challenger themselves needs no reply.
        if (game.type == GameType.CHALLENGE && event.canceledByUserId != game.creator.id) {
            val byUser =
                userRepository.findById(event.canceledByUserId).orElseThrow {
                    ApiException(HttpStatus.NOT_FOUND, "User ${event.canceledByUserId} not found")
                }

            self.sendGameDeclined(byUser, game)
        }
    }

    /**
     * The arena paired this player and their board is open.
     *
     * The tournament FAQ tells players it is safe to play in another tab while
     * they wait, which is a promise only a notification can keep — the STOMP
     * push reaches only whoever still has the page in front of them.
     */
    @ApplicationModuleListener
    fun onTournamentGameReady(event: TournamentGameReadyEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return
        val lobbyGame = lobbyRepository.findById(event.lobbyGameId).orElse(null) ?: return

        self.deliverTournamentGameReady(user, lobbyGame)
    }

    @Transactional
    fun deliverTournamentGameReady(
        user: User,
        lobbyGame: LobbyGame,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TOURNAMENT_GAME_READY,
                toUser = user,
                lobbyGame = lobbyGame,
            ),
        )
    }

    @ApplicationModuleListener
    fun onTournamentPrizeWon(event: TournamentPrizeWonEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverTournamentPrizeWon(user, event.tournamentName, event.place)
    }

    @Transactional
    fun deliverTournamentPrizeWon(
        user: User,
        tournamentName: String,
        place: Int,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TOURNAMENT_PRIZE_WON,
                toUser = user,
                message = "$tournamentName · #$place",
            ),
        )
    }

    @ApplicationModuleListener
    fun onAutoWithdrawalFiled(event: AutoWithdrawalFiledEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverAutoWithdrawalFiled(user, event.amountUsd, event.autoApproved)
    }

    @Transactional
    fun deliverAutoWithdrawalFiled(
        user: User,
        amountUsd: BigDecimal,
        autoApproved: Boolean,
    ) {
        deliverInApp(
            Notification(
                // Approval is not a send: the two states get distinct types so
                // the copy below can never claim funds moved when they merely
                // cleared the threshold.
                type =
                    if (autoApproved) {
                        NotificationType.AUTO_WITHDRAWAL_APPROVED
                    } else {
                        NotificationType.AUTO_WITHDRAWAL_FILED
                    },
                toUser = user,
                // Escaped so the literal dollar sign survives the template.
                message = "${'$'}$amountUsd",
            ),
        )
    }

    @ApplicationModuleListener
    fun onAutoWithdrawalPaused(event: AutoWithdrawalPausedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverAutoWithdrawalPaused(user, event.failed)
    }

    @Transactional
    fun deliverAutoWithdrawalPaused(
        user: User,
        failed: Boolean,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.AUTO_WITHDRAWAL_PAUSED,
                toUser = user,
                message = if (failed) "the on-chain send failed" else "it was rejected on review",
            ),
        )
    }

    @ApplicationModuleListener
    fun onFriendshipRequested(event: FriendshipRequestedEvent) {
        val fromUser =
            userRepository.findById(event.requesterId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.requesterId} not found")
            }
        val toUser =
            userRepository.findById(event.addresseeId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.addresseeId} not found")
            }

        self.sendFriendshipRequest(fromUser, toUser)
    }

    @ApplicationModuleListener
    fun onFriendshipRequestAccepted(event: FriendshipRequestAcceptedEvent) {
        deleteRequestNotifications(toUserId = event.addresseeId, fromUserId = event.requesterId)

        val requester =
            userRepository.findById(event.requesterId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.requesterId} not found")
            }
        val addressee =
            userRepository.findById(event.addresseeId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.addresseeId} not found")
            }

        self.sendFriendshipAccepted(addressee, requester)
    }

    @ApplicationModuleListener
    fun onFriendshipRequestDeclined(event: FriendshipRequestDeclinedEvent) {
        deleteRequestNotifications(toUserId = event.addresseeId, fromUserId = event.requesterId)

        val byUser =
            userRepository.findById(event.addresseeId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.addresseeId} not found")
            }
        val toUser =
            userRepository.findById(event.requesterId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.requesterId} not found")
            }

        self.sendFriendshipDeclined(byUser, toUser)
    }

    @ApplicationModuleListener
    fun onFriendshipRemoved(event: FriendshipRemovedEvent) {
        val byUser =
            userRepository.findById(event.removedByUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.removedByUserId} not found")
            }
        val toUser =
            userRepository.findById(event.otherUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.otherUserId} not found")
            }

        self.sendFriendshipRemoved(byUser, toUser)
    }

    @ApplicationModuleListener
    fun onFollowed(event: FollowedEvent) {
        val fromUser =
            userRepository.findById(event.followerId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.followerId} not found")
            }
        val toUser =
            userRepository.findById(event.followeeId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.followeeId} not found")
            }

        self.sendFollowed(fromUser, toUser)
    }

    /**
     * Drop the addressee's incoming-request notification once the request is
     * resolved, so the bell card (and its live Accept/Decline buttons) doesn't
     * linger after the request was handled from the friends screen — the other
     * accept surface. A no-op when the bell path already deleted it.
     */
    private fun deleteRequestNotifications(
        toUserId: Long,
        fromUserId: Long,
    ) {
        notificationRepository
            .findAllByToUserIdAndFromUserIdAndType(toUserId, fromUserId, NotificationType.FRIENDSHIP_REQUESTED)
            .forEach(notificationRepository::delete)
    }

    @Transactional
    fun sendFriendshipRequest(
        fromUser: User,
        toUser: User,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_REQUESTED,
                fromUser = fromUser,
                toUser = toUser,
            ),
        )
    }

    @Transactional
    fun sendFriendshipAccepted(
        byUser: User,
        toUser: User,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_ACCEPTED,
                fromUser = byUser,
                toUser = toUser,
            ),
        )
    }

    @Transactional
    fun sendFriendshipRemoved(
        byUser: User,
        toUser: User,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_REMOVED,
                fromUser = byUser,
                toUser = toUser,
            ),
        )
    }

    @Transactional
    fun sendFriendshipDeclined(
        byUser: User,
        toUser: User,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_DECLINED,
                fromUser = byUser,
                toUser = toUser,
            ),
        )
    }

    @Transactional
    fun sendFollowed(
        byUser: User,
        toUser: User,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FOLLOWED,
                fromUser = byUser,
                toUser = toUser,
            ),
        )
    }

    @ApplicationModuleListener
    fun onTribunalVerdict(event: TribunalVerdictEvent) {
        val accused =
            userRepository.findById(event.accusedUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.accusedUserId} not found")
            }

        self.sendTribunalVerdict(accused, event.guilty)
    }

    @ApplicationModuleListener
    fun onTribunalCaseOpened(event: TribunalCaseOpenedEvent) {
        event.reviewerUserIds.forEach { reviewerId ->
            val reviewer = userRepository.findById(reviewerId).orElse(null) ?: return@forEach

            self.sendTribunalCaseOpened(reviewer)
        }
    }

    @Transactional
    fun sendTribunalVerdict(
        toUser: User,
        guilty: Boolean,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TRIBUNAL_VERDICT,
                toUser = toUser,
                message =
                    if (guilty) {
                        "A Tribunal upheld a case about you — see your reputation."
                    } else {
                        "A Tribunal dismissed a case about you."
                    },
            ),
        )
    }

    @Transactional
    fun sendTribunalCaseOpened(toUser: User) {
        deliverInApp(
            Notification(
                type = NotificationType.TRIBUNAL_CASE_OPENED,
                toUser = toUser,
                message = "A new Tribunal case is awaiting your review.",
            ),
        )
    }

    /**
     * Drop the challenged user's still-open invite card once the challenge is
     * resolved (accepted from any surface, declined, or cancelled by the
     * challenger), so the bell doesn't keep offering Accept for a game that
     * already started or no longer exists. A no-op when the bell path already
     * deleted it.
     */
    @Transactional
    fun deleteInviteNotifications(lobbyGameId: String) {
        notificationRepository
            .findAllByLobbyGameIdAndType(lobbyGameId, NotificationType.INVITE_TO_GAME)
            .forEach(notificationRepository::delete)
    }

    @Transactional
    fun sendGameDeclined(
        byUser: User,
        game: LobbyGame,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.GAME_DECLINED,
                fromUser = byUser,
                toUser = game.creator,
                lobbyGame = game,
            ),
        )
    }

    @Transactional
    fun sendGameAccepted(
        byUser: User,
        game: LobbyGame,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.GAME_ACCEPTED,
                fromUser = byUser,
                toUser = game.creator,
                lobbyGame = game,
            ),
        )
    }

    @Transactional
    fun sendInviteToGame(
        toUser: User,
        game: LobbyGame,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.INVITE_TO_GAME,
                fromUser = game.creator,
                toUser = toUser,
                lobbyGame = game,
            ),
        )
    }

    /**
     * Fan a notification out across the channels the recipient has enabled for
     * its category. The **Push** toggle governs the in-app notification as a
     * whole — a muted category is not persisted, so it never surfaces in the
     * bell nor is re-pushed on reconnect. The **Email** toggle is independent.
     * Types with no category ([NotificationType.category] == null) always
     * deliver in-app and never email.
     */
    private fun deliverInApp(notification: Notification) {
        val category = notification.type.category

        if (category != null) {
            val recipientId = notification.toUser.id!!
            val settings =
                userSettingsRepository.findByUserId(recipientId)
                    ?: UserSettings(userId = recipientId)

            if (settings.emailEnabled(category)) {
                sendEmail(notification)
            }

            if (!settings.pushEnabled(category)) {
                return
            }
        }

        val saved = notificationRepository.saveAndFlush(notification)
        val dto = notificationMapper.mapToStompDto(saved)

        eventPublisher.publishEvent(
            StompSendToUserEvent(saved.toUser.id.toString(), USER_NOTIFICATIONS, listOf(dto)),
        )

        // STOMP reaches a foregrounded client; gorush reaches backgrounded/closed
        // apps. The client dedups by id, so a doubly-delivered notification is
        // harmless.
        val (title, body) = pushCopyFor(saved)

        pushService.sendToUser(saved.toUser.id!!, dto, title, body)
    }

    private fun pushCopyFor(notification: Notification): Pair<String, String> {
        val from = notification.fromUser?.nickname ?: "Someone"

        return when (notification.type) {
            // The push is the point for this one: it reaches a player who has
            // the tab in the background, which is exactly the case the FAQ says
            // is safe.
            NotificationType.TOURNAMENT_GAME_READY -> {
                "Your game is ready" to "The arena paired you — get to the board."
            }

            NotificationType.TOURNAMENT_PRIZE_WON -> {
                "You won a prize" to "${notification.message.orEmpty()} — it is on your balance."
            }

            NotificationType.AUTO_WITHDRAWAL_FILED -> {
                "Auto-withdrawal requested" to "${notification.message.orEmpty()} — awaiting review."
            }

            NotificationType.AUTO_WITHDRAWAL_APPROVED -> {
                "Auto-withdrawal approved" to "${notification.message.orEmpty()} was approved — it will be sent shortly."
            }

            NotificationType.AUTO_WITHDRAWAL_PAUSED -> {
                "Auto-withdrawal paused" to
                    "Your standing instruction was paused — ${notification.message.orEmpty()}. " +
                    "Turn it back on in Settings once it's fixed."
            }

            NotificationType.INVITE_TO_GAME -> {
                "New challenge" to "$from invited you to play."
            }

            NotificationType.GAME_ACCEPTED -> {
                "Challenge accepted" to "$from accepted your challenge."
            }

            NotificationType.GAME_DECLINED -> {
                "Challenge declined" to "$from declined your challenge."
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                "New friend request" to "$from sent you a friend request."
            }

            NotificationType.FRIENDSHIP_ACCEPTED -> {
                "Friend request accepted" to "$from accepted your friend request."
            }

            NotificationType.FRIENDSHIP_REMOVED -> {
                "Friend removed" to "$from is no longer in your friends."
            }

            NotificationType.FRIENDSHIP_DECLINED -> {
                "Friend request declined" to "$from declined your friend request."
            }

            NotificationType.FOLLOWED -> {
                "New follower" to "$from started following you."
            }

            NotificationType.TRIBUNAL_VERDICT -> {
                "Tribunal verdict" to (notification.message ?: "A Tribunal case about you was decided.")
            }

            NotificationType.TRIBUNAL_CASE_OPENED -> {
                "Tribunal case to review" to "A new case is awaiting your review."
            }
        }
    }

    /**
     * Publish a notification email through the shared [com.playchess2earn.chess.email.EmailService]
     * path. A no-op for types without email copy. The CTA deep-links into the
     * web client, so the template uses `ctaUrl` directly rather than the
     * `mailProps.domain + url` base used by account-lifecycle emails.
     */
    private fun sendEmail(notification: Notification) {
        val content = emailContentFor(notification) ?: return

        val email =
            EmailDto(
                recipient = notification.toUser.email,
                subject = content.subject,
                templateName = "notification",
                variables =
                    mapOf(
                        "title" to content.title,
                        "body" to content.body,
                        "ctaLabel" to content.ctaLabel,
                        "ctaUrl" to webClientBaseUrl + content.ctaPath,
                    ),
            )

        eventPublisher.publishEvent(SendEmailEvent(email))
    }

    private fun emailContentFor(notification: Notification): NotificationEmail? {
        val from = notification.fromUser?.nickname ?: "Someone"

        return when (notification.type) {
            NotificationType.INVITE_TO_GAME -> {
                NotificationEmail(
                    subject = "New challenge on PlayChess2earn",
                    title = "You've been challenged",
                    body = "$from invited you to play. Open PlayChess2earn to accept or decline.",
                    ctaLabel = "View challenge",
                    ctaPath = "/",
                )
            }

            // Deliberately no email: a board is open now, and an email that
            // lands after the clock has run out is worse than none. The in-app
            // notification and the push are the whole delivery.
            NotificationType.TOURNAMENT_GAME_READY -> {
                null
            }

            NotificationType.TOURNAMENT_PRIZE_WON -> {
                NotificationEmail(
                    subject = "You won a prize on PlayChess2earn",
                    title = "You finished in the money",
                    body = "${notification.message.orEmpty()} — the prize is on your balance.",
                    ctaLabel = "View balance",
                    ctaPath = "/@me/wallet",
                )
            }

            NotificationType.AUTO_WITHDRAWAL_FILED -> {
                NotificationEmail(
                    subject = "Auto-withdrawal requested on PlayChess2earn",
                    title = "Auto-withdrawal requested",
                    body =
                        "Your standing instruction requested a withdrawal of " +
                            "${notification.message.orEmpty()} — it is awaiting review.",
                    ctaLabel = "View withdrawal",
                    ctaPath = "/@me/wallet",
                )
            }

            NotificationType.AUTO_WITHDRAWAL_APPROVED -> {
                NotificationEmail(
                    subject = "Auto-withdrawal approved on PlayChess2earn",
                    title = "Auto-withdrawal approved",
                    body =
                        "Your standing instruction's withdrawal of ${notification.message.orEmpty()} " +
                            "was auto-approved and will be sent shortly.",
                    ctaLabel = "View withdrawal",
                    ctaPath = "/@me/wallet",
                )
            }

            NotificationType.AUTO_WITHDRAWAL_PAUSED -> {
                NotificationEmail(
                    subject = "Auto-withdrawal paused on PlayChess2earn",
                    title = "Auto-withdrawal paused",
                    body =
                        "Your standing auto-withdrawal instruction was switched off because " +
                            "${notification.message.orEmpty()}. Turn it back on in Settings once it's fixed.",
                    ctaLabel = "Open Settings",
                    ctaPath = "/settings",
                )
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                NotificationEmail(
                    subject = "New friend request on PlayChess2earn",
                    title = "New friend request",
                    body = "$from sent you a friend request.",
                    ctaLabel = "View request",
                    ctaPath = "/@${notification.fromUser?.nickname.orEmpty()}",
                )
            }

            NotificationType.FRIENDSHIP_ACCEPTED -> {
                NotificationEmail(
                    subject = "Friend request accepted on PlayChess2earn",
                    title = "Friend request accepted",
                    body = "$from accepted your friend request.",
                    ctaLabel = "View profile",
                    ctaPath = "/@${notification.fromUser?.nickname.orEmpty()}",
                )
            }

            NotificationType.FRIENDSHIP_DECLINED -> {
                NotificationEmail(
                    subject = "Friend request declined on PlayChess2earn",
                    title = "Friend request declined",
                    body = "$from declined your friend request.",
                    ctaLabel = "Open PlayChess2earn",
                    ctaPath = "/",
                )
            }

            NotificationType.FRIENDSHIP_REMOVED -> {
                NotificationEmail(
                    subject = "A friend was removed on PlayChess2earn",
                    title = "Friend removed",
                    body = "$from is no longer in your friends.",
                    ctaLabel = "Open PlayChess2earn",
                    ctaPath = "/",
                )
            }

            NotificationType.FOLLOWED -> {
                NotificationEmail(
                    subject = "You have a new follower on PlayChess2earn",
                    title = "New follower",
                    body = "$from started following you.",
                    ctaLabel = "View profile",
                    ctaPath = "/@${notification.fromUser?.nickname.orEmpty()}",
                )
            }

            NotificationType.GAME_ACCEPTED,
            NotificationType.GAME_DECLINED,
            NotificationType.TRIBUNAL_VERDICT,
            NotificationType.TRIBUNAL_CASE_OPENED,
            -> {
                null
            }
        }
    }

    private data class NotificationEmail(
        val subject: String,
        val title: String,
        val body: String,
        val ctaLabel: String,
        val ctaPath: String,
    )

    companion object {
        private const val USER_NOTIFICATIONS = "/notifications"
    }
}
