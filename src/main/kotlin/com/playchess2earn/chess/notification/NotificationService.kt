package com.playchess2earn.chess.notification

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.event.DirectConversationReadEvent
import com.playchess2earn.chess.shared.event.DirectMessageSentEvent
import com.playchess2earn.chess.shared.event.ResponsibleLimitRaiseAppliedEvent
import com.playchess2earn.chess.shared.event.ResponsibleBreakEndedEvent
import com.playchess2earn.chess.shared.event.SponsorMemberInvitedEvent
import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
import com.playchess2earn.chess.shared.event.*
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

@Service
class NotificationService(
    private val notificationMapper: NotificationMapper,
    private val notificationRepository: NotificationRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val userService: UserService,
    private val userRepository: UserRepository,
    private val lobbyRepository: LobbyRepository,
    private val gameRepository: GameRepository,
    private val lobbyService: LobbyService,
    private val friendService: FriendService,
    private val userSettingsRepository: UserSettingsRepository,
    private val pushService: PushService,
    private val notificationDeliveries: NotificationDeliveries,
    @param:Value("\${urls.web-client:https://playinchess.com}")
    private val webClientBaseUrl: String,
    @param:Lazy private val self: NotificationService,
) {
    private val log = LoggerFactory.getLogger(NotificationService::class.java)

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

    /**
     * The inbox feed behind the bell and the notifications page: read and
     * unread together, newest first.
     *
     * Separate from [getAllUnread], which stays unread-only because it backs
     * the STOMP seed and the badge. Without a feed that keeps read rows, "mark
     * as read" and "delete" would be the same gesture — which is why the `read`
     * column sat unused for as long as it did.
     */
    fun getRecent(
        authentication: Authentication,
        pageable: Pageable,
    ): Page<StompNotificationDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return notificationRepository
            .findAllByToUserIdOrderByCreatedAtDesc(user.id!!, pageable)
            .map { notificationMapper.mapToStompDto(it) }
    }

    /** What the bell badge shows. */
    fun unreadCount(authentication: Authentication): Long {
        val user = userService.getAuthenticatedUser(authentication)

        return notificationRepository.countByToUserIdAndRead(user.id!!, false)
    }

    /**
     * Marks one notification read.
     *
     * Ownership is enforced inside the update statement rather than by loading
     * the row first, so there is no window between the check and the write. A
     * zero row count means the id is not this user's (or no longer exists),
     * which is a 404 for the same reason [getById] is: telling a caller their
     * guess named somebody else's real notification is itself a leak.
     */
    @Transactional
    fun markRead(
        authentication: Authentication,
        id: Long,
    ) {
        val user = userService.getAuthenticatedUser(authentication)

        if (notificationRepository.markRead(id, user.id!!) == 0) {
            throw ApiException(HttpStatus.NOT_FOUND, "Notification not found")
        }
    }

    /** Clears the badge in one statement. A no-op when nothing is unread. */
    @Transactional
    fun markAllRead(authentication: Authentication) {
        val user = userService.getAuthenticatedUser(authentication)

        notificationRepository.markAllRead(user.id!!)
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
                // onLobbyGameAccepted. The seated game it returns is what the
                // challenges panel renders; the bell has nothing to show it in.
                val _ = lobbyService.acceptGame(user, notification.lobbyGame!!.id)
            }

            NotificationType.FRIENDSHIP_REQUESTED -> {
                // The FRIENDSHIP_ACCEPTED reply to the requester is sent by
                // onFriendshipRequestAccepted, so accepting from the bell and
                // from the friends screen notify the requester identically.
                // false only when a concurrent accept already resolved it.
                val _ = friendService.accept(user, notification.fromUser!!.id!!)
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

        self.sendInviteToGame(toUser, game, listOf(game.id))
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
        self.sendGameAccepted(byUser, game, listOf(game.id))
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

            self.sendGameDeclined(byUser, game, listOf(game.id))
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

        self.deliverTournamentGameReady(user, lobbyGame, listOf(lobbyGame.id))
    }

    @Transactional
    fun deliverTournamentGameReady(
        user: User,
        lobbyGame: LobbyGame,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TOURNAMENT_GAME_READY,
                toUser = user,
                lobbyGame = lobbyGame,
            ),
            about,
        )
    }

    /**
     * A boost pushed this player's own boosted game down the list (EG-372).
     *
     * The bid is what makes it worth an interruption: they paid for the place
     * and the panel promised to say when it went. [LobbyGameOutbidEvent.byCommission]
     * is part of the repeat key, so a second boost past the same game is a
     * second notification rather than a repeat of the first.
     */
    @ApplicationModuleListener
    fun onLobbyGameOutbid(event: LobbyGameOutbidEvent) {
        val user = userRepository.findById(event.outbidUserId).orElse(null) ?: return
        val lobbyGame = lobbyRepository.findById(event.lobbyGameId).orElse(null) ?: return
        val booster = userRepository.findById(event.byUserId).orElse(null)

        self.deliverLobbyGameOutbid(
            user,
            lobbyGame,
            booster,
            listOf(lobbyGame.id, event.byCommission.stripTrailingZeros().toPlainString()),
        )
    }

    @Transactional
    fun deliverLobbyGameOutbid(
        user: User,
        lobbyGame: LobbyGame,
        booster: User?,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.LOBBY_GAME_OUTBID,
                fromUser = booster,
                toUser = user,
                lobbyGame = lobbyGame,
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onTournamentPrizeWon(event: TournamentPrizeWonEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverTournamentPrizeWon(user, event.tournamentId, event.tournamentName, event.place, listOf(event.tournamentId))
    }

    @Transactional
    fun deliverTournamentPrizeWon(
        user: User,
        tournamentId: String,
        tournamentName: String,
        place: Int,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TOURNAMENT_PRIZE_WON,
                toUser = user,
                targetId = tournamentId,
                message = "$tournamentName · #$place",
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onTournamentStarting(event: TournamentStartingEvent) {
        event.userIds.forEach { userId ->
            val user = userRepository.findById(userId).orElse(null) ?: return@forEach

            self.deliverTournamentStarting(
                user,
                event.tournamentId,
                event.tournamentName,
                event.startsInMinutes,
                listOf(event.tournamentId, event.startsInMinutes),
                startsAt = event.startsAt?.let(Instant::ofEpochMilli),
                prizeFund = event.prizeFund,
            )
        }
    }

    /**
     * The reminder counts down to [startsAt] (EG-761). A publication stored
     * before the event carried it counts down from [startsInMinutes] instead —
     * a minute out at worst, which is the resolution the copy names anyway.
     * The meta line names the prize fund, and is left off when there is none.
     */
    @Transactional
    fun deliverTournamentStarting(
        user: User,
        tournamentId: String,
        tournamentName: String,
        startsInMinutes: Long,
        about: List<Any?>,
        startsAt: Instant? = null,
        prizeFund: BigDecimal? = null,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TOURNAMENT_STARTING,
                toUser = user,
                targetId = tournamentId,
                message = "$tournamentName starts in $startsInMinutes min",
                meta = prizeFund?.takeIf { it.signum() > 0 }?.let { "${formatUsd(it)} prize fund" },
                deadlineAt = startsAt ?: Instant.now().plus(Duration.ofMinutes(startsInMinutes)),
            ),
            about,
        )
    }

    /** `$250`, or `$12.50` when there are cents to show. */
    private fun formatUsd(amount: BigDecimal): String {
        val scaled = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        val whole = scaled.stripTrailingZeros()

        return if (whole.scale() <= 0) "$${whole.toPlainString()}" else "$$scaled"
    }

    @ApplicationModuleListener
    fun onYourMove(event: YourMoveEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return
        val fromUser = userRepository.findById(event.fromUserId).orElse(null) ?: return
        val lobbyGame = lobbyRepository.findById(event.lobbyGameId).orElse(null) ?: return

        if (!isOnMove(event.lobbyGameId, user)) {
            log.warn("Your-move nudge to {} on {} came after the turn passed; nothing delivered", user.id, event.lobbyGameId)

            return
        }

        // The ply tells one nudge from the next one on the same board.
        self.deliverYourMove(user, fromUser, lobbyGame, listOf(lobbyGame.id, event.roundNumber, event.ply))
    }

    /**
     * Whether it is still [user]'s move on [lobbyGameId] (EG-510).
     *
     * A nudge is heard as the move commits (EG-547), but it can come again:
     * a replica that stops between the delivery and Modulith marking it done
     * leaves the publication to the resubmission job, five minutes or more
     * later. By then the player may have moved or the game be over, and the
     * nudge would say the opposite of the board (the owner's decision,
     * 2026-10-09: no effect, a WARN).
     */
    private fun isOnMove(
        lobbyGameId: String,
        user: User,
    ): Boolean {
        val game = gameRepository.findById(lobbyGameId).orElse(null) ?: return false

        if (!game.status.isInProgress) {
            return false
        }

        val onMove =
            when (game.currentSide) {
                GameSide.WHITE -> game.lobby.whitePlayer
                GameSide.BLACK -> game.lobby.blackPlayer
                null -> null
            }

        return onMove?.id == user.id
    }

    /**
     * One outstanding "your move" per board, not one per move.
     *
     * A correspondence game runs for days; without the sweep, a player who does
     * not open the bell for a week comes back to a row for every half-move the
     * opponent made, all of them saying the same thing about the same board.
     * The old ones are deleted rather than left read, because a superseded
     * nudge is not history — it is the same nudge.
     */
    @Transactional
    fun deliverYourMove(
        user: User,
        fromUser: User,
        lobbyGame: LobbyGame,
        about: List<Any?>,
    ) {
        notificationRepository
            .findAllByLobbyGameIdAndType(lobbyGame.id, NotificationType.YOUR_MOVE)
            .filter { it.toUser.id == user.id }
            .let(::retract)

        deliverInApp(
            Notification(
                type = NotificationType.YOUR_MOVE,
                toUser = user,
                fromUser = fromUser,
                lobbyGame = lobbyGame,
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onGameStakeSettled(event: GameStakeSettledEvent) {
        val lobbyGame = lobbyRepository.findById(event.lobbyGameId).orElse(null) ?: return

        // A draw refunds both stakes untouched. There is no winner to
        // congratulate and no loser to console, and "your stake came back" is
        // not worth an interruption — the result screen already says so.
        if (event.isDraw) return

        val winner = event.winnerUserId?.let { userRepository.findById(it).orElse(null) }
        val loser = event.loserUserId?.let { userRepository.findById(it).orElse(null) }

        if (winner != null) {
            self.deliverStakeSettled(
                user = winner,
                lobbyGame = lobbyGame,
                type = NotificationType.GAME_STAKE_WON,
                // What actually landed: the opponent's stake less the house cut.
                amount = event.stake.subtract(event.rake),
                about = listOf(lobbyGame.id, event.roundNumber),
            )
        }

        if (loser != null) {
            self.deliverStakeSettled(
                user = loser,
                lobbyGame = lobbyGame,
                type = NotificationType.GAME_STAKE_LOST,
                amount = event.stake.negate(),
                about = listOf(lobbyGame.id, event.roundNumber),
            )
        }
    }

    @Transactional
    fun deliverStakeSettled(
        user: User,
        lobbyGame: LobbyGame,
        type: NotificationType,
        amount: BigDecimal,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = type,
                toUser = user,
                lobbyGame = lobbyGame,
                message = formatSignedUsd(amount),
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onDepositCredited(event: DepositCreditedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverDepositCredited(user, event.amountUsd, event.token, event.network, listOf(event.depositId))
    }

    @Transactional
    fun deliverDepositCredited(
        user: User,
        amountUsd: BigDecimal,
        token: String,
        network: String,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.DEPOSIT_CREDITED,
                toUser = user,
                message = "${formatSignedUsd(amountUsd)} · $token $network",
            ),
            about,
        )
    }

    /** A paid-puzzle payout's fair-play review was decided (EG-824). */
    @ApplicationModuleListener
    fun onPuzzlePayoutDecided(event: PuzzlePayoutDecidedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverPuzzlePayoutDecided(user, event.amount, event.credited, listOf(event.sessionId, event.credited))
    }

    /**
     * The end of the wait the result card announced. A refusal names the
     * amount and nothing of why: the reason is an admin's note about a person,
     * read behind the login.
     */
    @Transactional
    fun deliverPuzzlePayoutDecided(
        user: User,
        amount: BigDecimal,
        credited: Boolean,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = if (credited) NotificationType.PUZZLE_PAYOUT_CREDITED else NotificationType.PUZZLE_PAYOUT_REFUSED,
                toUser = user,
                // Signed only when it arrived: a refused amount moved nowhere.
                message = if (credited) formatSignedUsd(amount) else "$" + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
            ),
            about,
        )
    }

    /**
     * Money as the tile shows it: always signed, so the row's copy never has to
     * say which direction it went.
     */
    private fun formatSignedUsd(amount: BigDecimal): String {
        val scaled = amount.setScale(2, java.math.RoundingMode.HALF_UP)

        return if (scaled.signum() < 0) "-$${scaled.abs()}" else "+$$scaled"
    }

    /**
     * A person decided on somebody's identity documents.
     *
     * No second `@Transactional` here: `@ApplicationModuleListener` already
     * means REQUIRES_NEW, and adding one stops the application from starting.
     */
    @ApplicationModuleListener
    fun onKycDecided(event: KycDecidedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverKycDecision(user, event.isApproved, listOf(event.verificationId))
    }

    @Transactional
    fun deliverKycDecision(
        user: User,
        isApproved: Boolean,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = if (isApproved) NotificationType.KYC_APPROVED else NotificationType.KYC_REJECTED,
                toUser = user,
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onAutoWithdrawalFiled(event: AutoWithdrawalFiledEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverAutoWithdrawalFiled(
            user,
            event.amountUsd,
            event.autoApproved,
            event.withdrawalId,
            listOf(event.withdrawalId),
        )
    }

    @Transactional
    fun deliverAutoWithdrawalFiled(
        user: User,
        amountUsd: BigDecimal,
        autoApproved: Boolean,
        withdrawalId: Long,
        about: List<Any?>,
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
                // Without this the bell lands on the wallet at large, while the
                // screen that renders this very request already exists.
                targetId = withdrawalId.toString(),
            ),
            about,
        )
    }

    /**
     * A limit raise the player deferred 24 hours ago has landed.
     *
     * Delivered whatever their notification preferences say — see
     * [com.playchess2earn.chess.notification.category], where these two types
     * are deliberately left unmapped.
     */
    @ApplicationModuleListener
    fun onResponsibleLimitRaiseApplied(event: ResponsibleLimitRaiseAppliedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverResponsibleLimitRaised(user, event.field, event.toUsd, listOf(event.changeId))
    }

    @Transactional
    fun deliverResponsibleLimitRaised(
        user: User,
        field: String,
        toUsd: BigDecimal?,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.RESPONSIBLE_LIMIT_RAISED,
                toUser = user,
                message = "${responsibleLimitLabel(field)} of ${responsibleLimitValue(toUsd)}",
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onResponsibleBreakEnded(event: ResponsibleBreakEndedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverResponsibleBreakEnded(user, listOf(event.breakId))
    }

    @Transactional
    fun deliverResponsibleBreakEnded(
        user: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.RESPONSIBLE_BREAK_ENDED,
                toUser = user,
                message = "your timeout has run out",
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onSponsorMemberInvited(event: SponsorMemberInvitedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverSponsorInvite(user, event.sponsorSlug, event.sponsorName, listOf(event.memberId))
    }

    @Transactional
    fun deliverSponsorInvite(
        user: User,
        sponsorSlug: String,
        sponsorName: String,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.SPONSOR_INVITE,
                toUser = user,
                targetId = sponsorSlug,
                message = sponsorName,
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onTournamentSponsorSettled(event: TournamentSponsorSettledEvent) {
        val user = userRepository.findById(event.funderUserId).orElse(null) ?: return

        self.deliverSponsorshipSettled(user, event, listOf(event.tournamentId, event.sponsorId))
    }

    @Transactional
    fun deliverSponsorshipSettled(
        user: User,
        event: TournamentSponsorSettledEvent,
        about: List<Any?>,
    ) {
        // Paid and returned, both named. A brand reconciles against the pair,
        // and a single net figure answers neither question.
        val paid = event.boostPaid.stripTrailingZeros().toPlainString()
        val refunded = event.boostRefunded.stripTrailingZeros().toPlainString()

        deliverInApp(
            Notification(
                type = NotificationType.SPONSORSHIP_SETTLED,
                toUser = user,
                targetId = event.sponsorSlug,
                message = "${event.sponsorName} paid $$paid to the winners; $$refunded came back",
            ),
            about,
        )
    }

    /**
     * One bell row per unread RUN, not per message.
     *
     * `isFirstUnread` is true only when the thread went from all-read to
     * has-unread, so a burst of ten lines is one notification. No
     * `@Transactional` here: `@ApplicationModuleListener` already implies
     * REQUIRES_NEW, and a second annotation stops the application from starting
     * — which no test catches.
     */
    @ApplicationModuleListener
    fun onDirectMessageSent(event: DirectMessageSentEvent) {
        if (!event.isFirstUnread) return

        val fromUser = userRepository.findById(event.fromUserId).orElse(null) ?: return
        val toUser = userRepository.findById(event.toUserId).orElse(null) ?: return

        self.deliverDirectMessage(fromUser, toUser, event.conversationId, event.preview)
    }

    /**
     * Reading the thread takes the notification with it.
     *
     * The same move `deleteRequestNotifications` makes for a resolved friend
     * request: a bell still pointing at a conversation the reader is looking at
     * is noise, not a record.
     */
    @ApplicationModuleListener
    fun onDirectConversationRead(event: DirectConversationReadEvent) {
        notificationRepository
            .findAllByToUserIdAndTypeAndTargetId(
                event.readerUserId,
                NotificationType.DIRECT_MESSAGE,
                event.conversationId.toString(),
            ).let(::retract)
    }

    /**
     * Nothing new while the thread's notice is still unread (EG-544): the run
     * it announces is the same one, whether this is the next line of it or the
     * same line heard again. The event names no message, so the notice itself
     * is the check.
     */
    @Transactional
    fun deliverDirectMessage(
        fromUser: User,
        toUser: User,
        conversationId: Long,
        preview: String,
    ) {
        val announced =
            notificationRepository
                .findAllByToUserIdAndTypeAndTargetId(toUser.id!!, NotificationType.DIRECT_MESSAGE, conversationId.toString())
                .any { !it.read }

        if (announced) {
            log.warn("Conversation {} is announced to {} already, unread; no second notice", conversationId, toUser.id)

            return
        }

        deliverInApp(
            Notification(
                type = NotificationType.DIRECT_MESSAGE,
                fromUser = fromUser,
                toUser = toUser,
                targetId = conversationId.toString(),
                message = preview,
            ),
            about = null,
        )
    }

    @ApplicationModuleListener
    fun onAutoWithdrawalPaused(event: AutoWithdrawalPausedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverAutoWithdrawalPaused(user, event.failed, listOf(event.withdrawalId))
    }

    @Transactional
    fun deliverAutoWithdrawalPaused(
        user: User,
        failed: Boolean,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.AUTO_WITHDRAWAL_PAUSED,
                toUser = user,
                message = if (failed) "the on-chain send failed" else "it was rejected on review",
            ),
            about,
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

        self.sendFriendshipRequest(fromUser, toUser, listOf(event.friendshipId))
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

        self.sendFriendshipAccepted(addressee, requester, listOf(event.friendshipId))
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

        self.sendFriendshipDeclined(byUser, toUser, listOf(event.friendshipId))
    }

    /**
     * A withdrawn request takes its notification with it, and sends none of its
     * own: the addressee is not told about a request that no longer stands.
     */
    @ApplicationModuleListener
    fun onFriendshipRequestCancelled(event: FriendshipRequestCancelledEvent) {
        deleteRequestNotifications(toUserId = event.addresseeId, fromUserId = event.requesterId)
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

        self.sendFriendshipRemoved(byUser, toUser, listOf(event.friendshipId))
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

        self.sendFollowed(fromUser, toUser, listOf(event.followId))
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
            .let(::retract)
    }

    @Transactional
    fun sendFriendshipRequest(
        fromUser: User,
        toUser: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_REQUESTED,
                fromUser = fromUser,
                toUser = toUser,
            ),
            about,
        )
    }

    @Transactional
    fun sendFriendshipAccepted(
        byUser: User,
        toUser: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_ACCEPTED,
                fromUser = byUser,
                toUser = toUser,
            ),
            about,
        )
    }

    @Transactional
    fun sendFriendshipRemoved(
        byUser: User,
        toUser: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_REMOVED,
                fromUser = byUser,
                toUser = toUser,
            ),
            about,
        )
    }

    @Transactional
    fun sendFriendshipDeclined(
        byUser: User,
        toUser: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FRIENDSHIP_DECLINED,
                fromUser = byUser,
                toUser = toUser,
            ),
            about,
        )
    }

    @Transactional
    fun sendFollowed(
        byUser: User,
        toUser: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.FOLLOWED,
                fromUser = byUser,
                toUser = toUser,
            ),
            about,
        )
    }

    @ApplicationModuleListener
    fun onTribunalVerdict(event: TribunalVerdictEvent) {
        val accused =
            userRepository.findById(event.accusedUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.accusedUserId} not found")
            }

        self.sendTribunalVerdict(accused, event.guilty, event.caseId, listOf(event.caseId))
    }

    /**
     * No `@Transactional` here, and there must not be one: `@ApplicationModuleListener`
     * already implies REQUIRES_NEW, and adding a second annotation stops the whole
     * application from starting — a failure no test catches.
     */
    @ApplicationModuleListener
    fun onTribunalAppealDecided(event: TribunalAppealDecidedEvent) {
        val accused =
            userRepository.findById(event.accusedUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.accusedUserId} not found")
            }

        self.sendTribunalAppealDecided(accused, event.overturned, listOf(event.appealCaseId))
    }

    /** No `@Transactional` — `@ApplicationModuleListener` already implies REQUIRES_NEW. */
    @ApplicationModuleListener
    fun onFairPlayRefundPaid(event: FairPlayRefundPaidEvent) {
        val victim =
            userRepository.findById(event.victimUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.victimUserId} not found")
            }

        self.sendFairPlayRefund(victim, event.gameId, event.amountUsd, event.ratingRestored, listOf(event.caseId, event.gameId))
    }

    /** No `@Transactional` — `@ApplicationModuleListener` already implies REQUIRES_NEW. */
    @ApplicationModuleListener
    fun onFairPlayVerdictOverturned(event: FairPlayVerdictOverturnedEvent) {
        val opponent =
            userRepository.findById(event.opponentUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.opponentUserId} not found")
            }

        self.sendFairPlayVerdictOverturned(opponent, event.caseId, event.refundUsd, listOf(event.caseId))
    }

    @ApplicationModuleListener
    fun onTribunalCaseOpened(event: TribunalCaseOpenedEvent) {
        event.reviewerUserIds.forEach { reviewerId ->
            val reviewer = userRepository.findById(reviewerId).orElse(null) ?: return@forEach

            self.sendTribunalCaseOpened(reviewer, listOf(event.caseId))
        }
    }

    @Transactional
    fun sendTribunalVerdict(
        toUser: User,
        guilty: Boolean,
        caseId: Long,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TRIBUNAL_VERDICT,
                toUser = toUser,
                // What [NotificationLink] turns into `?case=`, so the message
                // opens the verdict it is about rather than the tab (EG-673).
                targetId = caseId.toString(),
                message =
                    if (guilty) {
                        "A Tribunal upheld a case about you — see your reputation."
                    } else {
                        "A Tribunal dismissed a case about you."
                    },
            ),
            about,
        )
    }

    @Transactional
    fun sendTribunalAppealDecided(
        toUser: User,
        overturned: Boolean,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TRIBUNAL_APPEAL_DECIDED,
                toUser = toUser,
                message =
                    if (overturned) {
                        "Your appeal was upheld — the verdict against you has been overturned."
                    } else {
                        "Your appeal was reviewed by a fresh panel, and the original verdict stands."
                    },
            ),
            about,
        )
    }

    @Transactional
    fun sendFairPlayRefund(
        toUser: User,
        gameId: String,
        amountUsd: java.math.BigDecimal,
        ratingRestored: Int?,
        about: List<Any?>,
    ) {
        // "Credited back", never "corrected": rd, volatility, games played and
        // every game since are untouched — see RatingService.adjust.
        val rating = ratingRestored?.let { " and $it rating points credited back" }.orEmpty()

        deliverInApp(
            Notification(
                type = NotificationType.FAIRPLAY_REFUND_PAID,
                toUser = toUser,
                targetId = gameId,
                message = "A Tribunal confirmed cheating in one of your games — \$$amountUsd is back on your balance$rating.",
            ),
            about,
        )
    }

    /**
     * The player on the other side of an overturned verdict (EG-571). The refund
     * the verdict paid them is named and promised to stay, and nothing about
     * money is said when it paid none.
     */
    @Transactional
    fun sendFairPlayVerdictOverturned(
        toUser: User,
        caseId: Long,
        refundUsd: java.math.BigDecimal?,
        about: List<Any?>,
    ) {
        val refund =
            refundUsd
                ?.setScale(2, java.math.RoundingMode.HALF_UP)
                ?.let { " The \$${it.toPlainString()} refund stays yours." }
                .orEmpty()

        deliverInApp(
            Notification(
                type = NotificationType.FAIRPLAY_VERDICT_OVERTURNED,
                toUser = toUser,
                targetId = caseId.toString(),
                message = "Tribunal case #$caseId was overturned on appeal, and your game's result stands again.$refund",
            ),
            about,
        )
    }

    @Transactional
    fun sendTribunalCaseOpened(
        toUser: User,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.TRIBUNAL_CASE_OPENED,
                toUser = toUser,
                message = "A new Tribunal case is awaiting your review.",
            ),
            about,
        )
    }

    /**
     * Drop the challenged user's still-open invite card once the challenge is
     * resolved (accepted from any surface, declined, or cancelled by the
     * challenger), so the bell doesn't keep offering Accept for a game that
     * already started or no longer exists. A no-op when the bell path already
     * deleted it.
     */
    /**
     * Deletes [rows] and takes them off their owners' open pages (EG-736).
     *
     * For a row the server removes of its own accord — an invite whose
     * challenge was withdrawn, a request answered from another screen, a nudge
     * superseded by the next. The live topic only ever added rows, so a page
     * left open kept showing one that no longer existed, with an Accept that
     * could only fail. The ids go out on the owner's own
     * `/notifications/removed`; a client that does not listen there is no
     * worse off than before.
     */
    private fun retract(rows: List<Notification>) {
        if (rows.isEmpty()) return

        rows.forEach(notificationRepository::delete)

        rows
            .groupBy({ it.toUser.id }, { it.id })
            .forEach { (userId, ids) ->
                val removed = ids.filterNotNull()

                if (userId != null && removed.isNotEmpty()) {
                    eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_NOTIFICATIONS_REMOVED, removed))
                }
            }
    }

    @Transactional
    fun deleteInviteNotifications(lobbyGameId: String) {
        notificationRepository
            .findAllByLobbyGameIdAndType(lobbyGameId, NotificationType.INVITE_TO_GAME)
            .let(::retract)
    }

    @Transactional
    fun sendGameDeclined(
        byUser: User,
        game: LobbyGame,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.GAME_DECLINED,
                fromUser = byUser,
                toUser = game.creator,
                lobbyGame = game,
            ),
            about,
        )
    }

    @Transactional
    fun sendGameAccepted(
        byUser: User,
        game: LobbyGame,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.GAME_ACCEPTED,
                fromUser = byUser,
                toUser = game.creator,
                lobbyGame = game,
            ),
            about,
        )
    }

    @Transactional
    fun sendInviteToGame(
        toUser: User,
        game: LobbyGame,
        about: List<Any?>,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.INVITE_TO_GAME,
                fromUser = game.creator,
                toUser = toUser,
                lobbyGame = game,
            ),
            about,
        )
    }

    /**
     * Fan a notification out across the channels the recipient has enabled for
     * its category. The **Push** toggle governs the in-app notification as a
     * whole — a muted category is not persisted, so it never surfaces in the
     * bell nor is re-pushed on reconnect. The **Email** toggle is independent.
     * Types with no category ([NotificationType.category] == null) always
     * deliver in-app and never email.
     *
     * Once per notice (EG-544). [about] is what makes the notice that notice
     * -- a friend request's row, a deposit's id, a round -- and with its type
     * and recipient it keys the delivery in [NotificationDeliveries], before
     * anything goes out: a listener heard again finds the key taken and
     * delivers nothing, neither row nor e-mail nor push. A null in [about] is
     * a publication stored before its event carried the id; nothing else in
     * it tells a repeat from the next notice of the kind, so it is delivered
     * without the check, with a WARN. [about] itself is null only where the
     * caller has a check of its own.
     *
     * The device push goes out once the transaction has committed: it cannot
     * be taken back, and one sent before a rollback was sent again by the
     * retry.
     */
    private fun deliverInApp(
        notification: Notification,
        about: List<Any?>?,
    ) {
        if (about != null && !isFirstDelivery(notification, about)) {
            return
        }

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
        val push = pushService.prepare(saved.toUser.id!!, dto, title, body) ?: return

        afterCommit { pushService.send(push) }
    }

    private fun isFirstDelivery(
        notification: Notification,
        about: List<Any?>,
    ): Boolean {
        val recipientId = notification.toUser.id

        if (about.any { it == null }) {
            log.warn(
                "A {} to {} names nothing to tell a repeat by (published before EG-544); delivered without the repeat check",
                notification.type,
                recipientId,
            )

            return true
        }

        val key = (listOf(notification.type.name, recipientId) + about).joinToString(":")

        if (notificationDeliveries.claim(key)) {
            return true
        }

        log.warn("Notification {} was delivered already; the repeat delivers nothing", key)

        return false
    }

    /**
     * Runs [action] once the surrounding transaction commits, and never if it
     * rolls back; outside a transaction, at once. On completion rather than in
     * `afterCommit`, as `GameService` does it.
     */
    private fun afterCommit(action: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action()

            return
        }

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) action()
                }
            },
        )
    }

    /**
     * A limit field's name in words. Kept here rather than in `responsible`
     * because the event carries a String precisely so the two modules do not
     * share an enum, and this is the only place the wording is read.
     */
    private fun responsibleLimitLabel(field: String): String =
        when (field) {
            "DEPOSIT_DAILY" -> "Your daily deposit limit"
            "DEPOSIT_WEEKLY" -> "Your weekly deposit limit"
            "DEPOSIT_MONTHLY" -> "Your monthly deposit limit"
            "STAKE_PER_GAME" -> "Your per-game stake limit"
            "LOSS_DAILY" -> "Your daily loss limit"
            "LOSS_WEEKLY" -> "Your weekly loss limit"
            else -> "Your limit"
        }

    /** Null is "No limit", which is a setting, not a missing value. */
    private fun responsibleLimitValue(toUsd: BigDecimal?): String =
        toUsd?.let { "$" + it.stripTrailingZeros().toPlainString() } ?: "No limit"

    private fun pushCopyFor(notification: Notification): Pair<String, String> {
        val from = notification.fromUser?.nickname ?: "Someone"

        return when (notification.type) {
            // The push is the point for this one: it reaches a player who has
            // the tab in the background, which is exactly the case the FAQ says
            // is safe.
            NotificationType.TOURNAMENT_GAME_READY -> {
                "Your game is ready" to "The arena paired you — get to the board."
            }

            NotificationType.KYC_APPROVED -> {
                "You're verified" to "The withdrawal cap on unverified accounts no longer applies."
            }

            // No reason here, and none in the e-mail: it is free text a person
            // wrote about somebody's identity papers, and a lock screen is the
            // least private surface there is.
            NotificationType.KYC_REJECTED -> {
                "Your documents need another look" to "Open verification to see which one, and why."
            }

            NotificationType.TOURNAMENT_PRIZE_WON -> {
                "You won a prize" to "${notification.message.orEmpty()} — it is on your balance."
            }

            NotificationType.AUTO_WITHDRAWAL_FILED -> {
                "Auto-withdrawal requested" to "${notification.message.orEmpty()} — awaiting review."
            }

            NotificationType.RESPONSIBLE_LIMIT_RAISED -> {
                "Your limit changed" to "${notification.message.orEmpty()} is now in effect."
            }

            NotificationType.RESPONSIBLE_BREAK_ENDED -> {
                "Your break is over" to "Money play is open again — whenever you want it."
            }

            NotificationType.SPONSOR_INVITE -> {
                "You are on a brand's team" to
                    "$from added you to ${notification.message.orEmpty()}."
            }

            NotificationType.SPONSORSHIP_SETTLED -> {
                "A sponsored tournament settled" to
                    "${notification.message.orEmpty()}."
            }

            // The preview, not the whole message: a push is a lock-screen
            // banner, and a private conversation should not be readable from
            // one without unlocking the phone.
            NotificationType.DIRECT_MESSAGE -> {
                "$from sent you a message" to notification.message.orEmpty()
            }

            NotificationType.AUTO_WITHDRAWAL_APPROVED -> {
                "Auto-withdrawal approved" to "${notification.message.orEmpty()} was approved — it will be sent shortly."
            }

            NotificationType.AUTO_WITHDRAWAL_PAUSED -> {
                "Auto-withdrawal paused" to
                    "Your standing instruction was paused — ${notification.message.orEmpty()}. " +
                    "Turn it back on in Settings once it's fixed."
            }

            // Says what to do about it, because that is the whole point of
            // telling them: the place is bought back by topping up the bid.
            NotificationType.LOBBY_GAME_OUTBID -> {
                "Your game slipped" to "$from boosted past it — top up to take the place back."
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

            NotificationType.TRIBUNAL_APPEAL_DECIDED -> {
                "Your appeal was decided" to (notification.message ?: "A fresh panel has decided your appeal.")
            }

            NotificationType.FAIRPLAY_REFUND_PAID -> {
                "Fair play — your stake is back" to (notification.message ?: "A game you lost was found unfair.")
            }

            NotificationType.FAIRPLAY_VERDICT_OVERTURNED -> {
                "Fair play — a verdict was overturned" to
                    (notification.message ?: "A Tribunal verdict about one of your games was overturned on appeal.")
            }

            // Only ever fired for an untimed board, so "your turn" is the whole
            // message — there is no clock to report against.
            NotificationType.YOUR_MOVE -> {
                "It's your move" to "$from moved. The board is waiting on you."
            }

            NotificationType.TOURNAMENT_STARTING -> {
                "Tournament starting" to "${notification.message.orEmpty()} — take your seat."
            }

            NotificationType.GAME_STAKE_WON -> {
                "You won the pot" to "${notification.message.orEmpty()} is on your balance."
            }

            NotificationType.GAME_STAKE_LOST -> {
                "Stake settled" to "${notification.message.orEmpty()} — the pot went to your opponent."
            }

            NotificationType.DEPOSIT_CREDITED -> {
                "Deposit credited" to "${notification.message.orEmpty()} is available to stake."
            }

            NotificationType.PUZZLE_PAYOUT_CREDITED -> {
                "Puzzle winnings credited" to "${notification.message.orEmpty()} cleared fair-play review and is on your balance."
            }

            NotificationType.PUZZLE_PAYOUT_REFUSED -> {
                "Puzzle winnings refused" to "${notification.message.orEmpty()} was not credited after fair-play review."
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
                    subject = "New challenge on PlayInChess",
                    title = "You've been challenged",
                    body = "$from invited you to play. Open PlayInChess to accept or decline.",
                    ctaLabel = "View challenge",
                    ctaPath = "/",
                )
            }

            // Deliberately no email either: a message is a conversation, and
            // mailing somebody a copy of one line of it — with the text in the
            // subject line of an inbox they may share — is a privacy decision
            // nobody asked for. The bell and the push are the whole delivery.
            NotificationType.DIRECT_MESSAGE -> null

            // Unreachable — the type has no category, and `deliverInApp` only
            // composes an e-mail inside the `category != null` branch — and
            // right even so: a place in a waiting list is worth a bell and a
            // push, not a letter.
            NotificationType.LOBBY_GAME_OUTBID -> null

            NotificationType.KYC_APPROVED -> {
                NotificationEmail(
                    subject = "Your identity has been verified",
                    title = "You're verified",
                    body =
                        "A member of our team checked your documents and verified your account. " +
                            "The withdrawal cap that applies to unverified accounts no longer applies to yours.",
                    ctaLabel = "View verification",
                    ctaPath = "/settings/verification",
                )
            }

            // The reason is deliberately absent, exactly as it is for
            // DIRECT_MESSAGE above and for the same reason: a sentence about
            // why somebody's passport photograph could not be read does not
            // belong in an inbox they might show to another person. The e-mail
            // says a decision exists and where to read it.
            NotificationType.KYC_REJECTED -> {
                NotificationEmail(
                    subject = "Your verification needs another document",
                    title = "One of your documents didn't pass",
                    body =
                        "We looked at what you sent and need one of the photos taken again. " +
                            "Open verification to see which one and why, and to upload a new one.",
                    ctaLabel = "Open verification",
                    ctaPath = "/settings/verification",
                )
            }

            // Deliberately no email: a board is open now, and an email that
            // lands after the clock has run out is worse than none. The in-app
            // notification and the push are the whole delivery.
            NotificationType.TOURNAMENT_GAME_READY -> {
                null
            }

            // Deliberately no email for either sponsorship type. Both land on
            // a dashboard the recipient opens deliberately, and neither is
            // time-critical the way a board or a payout is — an inbox message
            // about a figure they will read in context anyway is noise.
            NotificationType.SPONSOR_INVITE,
            NotificationType.SPONSORSHIP_SETTLED,
            -> {
                null
            }

            NotificationType.RESPONSIBLE_LIMIT_RAISED -> {
                NotificationEmail(
                    subject = "Your limit change is now in effect",
                    title = "The change you asked for has landed",
                    body = "${notification.message.orEmpty()} is now in effect. " +
                        "You can lower it again at any time, and that takes effect straight away.",
                    ctaLabel = "Review your limits",
                    ctaPath = "/settings/responsible-play",
                )
            }

            // Deliberately no email: nothing has to be done about it, and an
            // inbox reminder that the money side is open again is exactly the
            // nudge a player taking a break did not ask for. The in-app row is
            // there when they look.
            NotificationType.RESPONSIBLE_BREAK_ENDED -> {
                null
            }

            NotificationType.TOURNAMENT_PRIZE_WON -> {
                NotificationEmail(
                    subject = "You won a prize on PlayInChess",
                    title = "You finished in the money",
                    body = "${notification.message.orEmpty()} — the prize is on your balance.",
                    ctaLabel = "View balance",
                    ctaPath = "/@me/wallet",
                )
            }

            NotificationType.AUTO_WITHDRAWAL_FILED -> {
                NotificationEmail(
                    subject = "Auto-withdrawal requested on PlayInChess",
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
                    subject = "Auto-withdrawal approved on PlayInChess",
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
                    subject = "Auto-withdrawal paused on PlayInChess",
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
                    subject = "New friend request on PlayInChess",
                    title = "New friend request",
                    body = "$from sent you a friend request.",
                    ctaLabel = "View request",
                    ctaPath = "/@${notification.fromUser?.nickname.orEmpty()}",
                )
            }

            NotificationType.FRIENDSHIP_ACCEPTED -> {
                NotificationEmail(
                    subject = "Friend request accepted on PlayInChess",
                    title = "Friend request accepted",
                    body = "$from accepted your friend request.",
                    ctaLabel = "View profile",
                    ctaPath = "/@${notification.fromUser?.nickname.orEmpty()}",
                )
            }

            NotificationType.FRIENDSHIP_DECLINED -> {
                NotificationEmail(
                    subject = "Friend request declined on PlayInChess",
                    title = "Friend request declined",
                    body = "$from declined your friend request.",
                    ctaLabel = "Open PlayInChess",
                    ctaPath = "/",
                )
            }

            NotificationType.FRIENDSHIP_REMOVED -> {
                NotificationEmail(
                    subject = "A friend was removed on PlayInChess",
                    title = "Friend removed",
                    body = "$from is no longer in your friends.",
                    ctaLabel = "Open PlayInChess",
                    ctaPath = "/",
                )
            }

            NotificationType.FOLLOWED -> {
                NotificationEmail(
                    subject = "You have a new follower on PlayInChess",
                    title = "New follower",
                    body = "$from started following you.",
                    ctaLabel = "View profile",
                    ctaPath = "/@${notification.fromUser?.nickname.orEmpty()}",
                )
            }

            NotificationType.TOURNAMENT_STARTING -> {
                NotificationEmail(
                    subject = "Your tournament starts soon on PlayInChess",
                    title = "Your tournament starts soon",
                    body = "${notification.message.orEmpty()} — take your seat before the first pairing.",
                    ctaLabel = "Go to the lobby",
                    ctaPath = linkFor(notification),
                )
            }

            NotificationType.GAME_STAKE_WON -> {
                NotificationEmail(
                    subject = "You won the pot on PlayInChess",
                    title = "You won the pot",
                    body = "${notification.message.orEmpty()} is on your balance, after the house rake.",
                    ctaLabel = "View the game",
                    ctaPath = linkFor(notification),
                )
            }

            // The one Tribunal type that DOES get an e-mail. The appeal screen
            // promises the decision "by email and on this page", and unlike the
            // other two this is the answer to a question the player asked and may
            // well be waiting on while logged out — a permanent lock has no other
            // reason to bring them back.
            NotificationType.TRIBUNAL_APPEAL_DECIDED -> {
                NotificationEmail(
                    subject = "Your appeal was decided on PlayInChess",
                    title = "Your appeal was decided",
                    body = notification.message.orEmpty(),
                    ctaLabel = "Read the decision",
                    ctaPath = linkFor(notification),
                )
            }

            // Money the player did not ask for and cannot have been expecting,
            // about a game they lost weeks ago. Unlike GAME_STAKE_LOST there is
            // nothing to rub in here, and unlike the other Tribunal types this
            // one carries an amount.
            NotificationType.FAIRPLAY_REFUND_PAID -> {
                NotificationEmail(
                    subject = "Fair play — your stake is back on PlayInChess",
                    title = "A game you lost was found unfair",
                    body = notification.message.orEmpty(),
                    ctaLabel = "View the game",
                    ctaPath = linkFor(notification),
                )
            }

            NotificationType.PUZZLE_PAYOUT_CREDITED -> {
                NotificationEmail(
                    subject = "Your puzzle winnings are on your balance on PlayInChess",
                    title = "Your winnings cleared review",
                    body = "${notification.message.orEmpty()} cleared the fair-play review and is on your balance.",
                    ctaLabel = "View balance",
                    ctaPath = linkFor(notification),
                )
            }

            NotificationType.PUZZLE_PAYOUT_REFUSED -> {
                NotificationEmail(
                    subject = "A puzzle payout was refused on PlayInChess",
                    title = "Your winnings were not credited",
                    body =
                        "${notification.message.orEmpty()} was refused after the fair-play review. " +
                            "A Tribunal case is open where you can answer it.",
                    ctaLabel = "Open the case",
                    ctaPath = linkFor(notification),
                )
            }

            NotificationType.DEPOSIT_CREDITED -> {
                NotificationEmail(
                    subject = "Deposit credited on PlayInChess",
                    title = "Your deposit arrived",
                    body = "${notification.message.orEmpty()} was credited and is available to stake.",
                    ctaLabel = "View balance",
                    ctaPath = linkFor(notification),
                )
            }

            // Deliberately no email.
            //
            // YOUR_MOVE fires on every half-move of a correspondence game: as
            // an email that is a mailbox full of one-line nudges, and the push
            // already reaches the player who is not looking at the board.
            //
            // GAME_STAKE_LOST is a loss the player watched happen on the board
            // they were sitting at. Mailing it is rubbing it in, and it is the
            // one notification most likely to make someone mute the category
            // that also carries their winnings.
            NotificationType.YOUR_MOVE,
            NotificationType.GAME_STAKE_LOST,
            NotificationType.GAME_ACCEPTED,
            NotificationType.GAME_DECLINED,
            NotificationType.TRIBUNAL_VERDICT,
            NotificationType.TRIBUNAL_CASE_OPENED,
            NotificationType.FAIRPLAY_VERDICT_OVERTURNED,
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

        /** Ids the server took back; under the owner's own topic, so the same subscribe rule covers it. */
        private const val USER_NOTIFICATIONS_REMOVED = "/notifications/removed"
    }
}
