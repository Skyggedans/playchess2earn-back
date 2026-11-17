package com.playchess2earn.chess.notification

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.lobby.copy
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.GameStakeSettledEvent
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.event.YourMoveEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional

/**
 * Verifies the per-category gate in [NotificationService.deliverInApp], driven
 * through `sendFriendshipRequest` (a `FRIENDS_SOCIAL` type). Push governs the
 * in-app notification as a whole; email is independent.
 */
class NotificationServiceTest {

    private val notificationMapper = mock(NotificationMapper::class.java)
    private val notificationRepository = mock(NotificationRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val userSettingsRepository = mock(UserSettingsRepository::class.java)
    private val pushService = mock(PushService::class.java)
    private val userService = mock(UserService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val self = mock(NotificationService::class.java)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(NotificationService::class.java) as Logger

    private val service = NotificationService(
        notificationMapper = notificationMapper,
        notificationRepository = notificationRepository,
        eventPublisher = eventPublisher,
        userService = userService,
        userRepository = userRepository,
        lobbyRepository = lobbyRepository,
        gameRepository = gameRepository,
        lobbyService = mock(LobbyService::class.java),
        friendService = mock(FriendService::class.java),
        userSettingsRepository = userSettingsRepository,
        pushService = pushService,
        notificationDeliveries = mock(NotificationDeliveries::class.java).also { given(it.claim(anyString())).willReturn(true) },
        webClientBaseUrl = "https://web.test",
        self = self,
    )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long, nickname: String) =
        User(id = id, email = "$nickname@test", nickname = nickname, roles = emptyList())

    private fun lobbyGame(id: String) = LobbyGame(
        id = id,
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.UNLIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = GameType.PUBLIC,
        creator = user(3, "alice"),
    )

    /** The entity handed to `saveAndFlush` — what actually got persisted. */
    private fun savedNotification(): Notification {
        val captor = ArgumentCaptor.forClass(Notification::class.java)

        verify(notificationRepository).saveAndFlush(nn(captor.capture()))

        return captor.value
    }

    private fun friendsSocial(userId: Long, push: Boolean, email: Boolean) =
        UserSettings(userId = userId, notifyFriendsSocialPush = push, notifyFriendsSocialEmail = email)

    private fun publishedEvents(): List<Any> {
        val captor = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(nn(captor.capture()))

        return captor.allValues
    }

    @BeforeEach
    fun stubPersistenceAndMapping() {
        given(notificationRepository.saveAndFlush(nn(any(Notification::class.java))))
            .willAnswer { it.getArgument(0) }
        given(notificationMapper.mapToStompDto(nn(any(Notification::class.java))))
            .willReturn(mock(StompNotificationDto::class.java))
    }

    @Test
    fun `a filed auto-withdrawal carries the request id onto the row`() {
        // Without the id on the row, linkFor falls back to the wallet at large
        // and the fix to the route map is silently dead. This is the half that
        // a test of the map alone cannot see.
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverAutoWithdrawalFiled(
            user(7, "bob"),
            BigDecimal("42.50"),
            autoApproved = false,
            withdrawalId = 88,
            about = listOf(88L),
        )

        val saved = savedNotification()

        assertThat(saved.type).isEqualTo(NotificationType.AUTO_WITHDRAWAL_FILED)
        assertThat(saved.targetId).isEqualTo("88")
        assertThat(linkFor(saved)).isEqualTo("/wallet/withdraw/88")
    }

    @Test
    fun `an approved auto-withdrawal points at the same request`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverAutoWithdrawalFiled(
            user(7, "bob"),
            BigDecimal("42.50"),
            autoApproved = true,
            withdrawalId = 88,
            about = listOf(88L),
        )

        val saved = savedNotification()

        assertThat(saved.type).isEqualTo(NotificationType.AUTO_WITHDRAWAL_APPROVED)
        assertThat(linkFor(saved)).isEqualTo("/wallet/withdraw/88")
    }

    @Test
    fun `push on persists, pushes over STOMP and to devices, and sends no email`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(friendsSocial(7, push = true, email = false))

        service.sendFriendshipRequest(user(3, "alice"), user(7, "bob"), listOf(41L))

        verify(notificationRepository).saveAndFlush(nn(any(Notification::class.java)))
        verify(pushService).prepare(eq(7L), nn(any(StompNotificationDto::class.java)), anyString(), anyString())

        val events = publishedEvents()

        assertThat(events).anyMatch { it is StompSendToUserEvent }
        assertThat(events).noneMatch { it is SendEmailEvent }
    }

    @Test
    fun `push off suppresses the in-app notification entirely`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(friendsSocial(7, push = false, email = false))

        service.sendFriendshipRequest(user(3, "alice"), user(7, "bob"), listOf(41L))

        verify(notificationRepository, never()).saveAndFlush(nn(any(Notification::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any()))
        verifyNoInteractions(pushService)
    }

    @Test
    fun `email on sends an email independently of a muted push channel`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(friendsSocial(7, push = false, email = true))

        service.sendFriendshipRequest(user(3, "alice"), user(7, "bob"), listOf(41L))

        // Push muted: no persistence, no STOMP, no device push...
        verify(notificationRepository, never()).saveAndFlush(nn(any(Notification::class.java)))
        verifyNoInteractions(pushService)

        // ...but the email still goes out.
        val events = publishedEvents()

        assertThat(events).anyMatch { it is SendEmailEvent }
        assertThat(events).noneMatch { it is StompSendToUserEvent }
    }

    // ---- read state ------------------------------------------------------

    @Test
    fun `mark read scopes the update to the owner and reports a miss as not-found`() {
        // Ownership is enforced inside the UPDATE rather than by loading the
        // row first, so there is no window between the check and the write.
        // Zero rows means the id is not this user's — answering anything other
        // than 404 would confirm that somebody else's notification exists.
        val auth = mock(Authentication::class.java)

        given(userService.getAuthenticatedUser(auth)).willReturn(user(7, "bob"))
        given(notificationRepository.markRead(99, 7)).willReturn(0)

        assertThatThrownBy { service.markRead(auth, 99) }
            .isInstanceOf(ApiException::class.java)

        verify(notificationRepository).markRead(99, 7)
    }

    @Test
    fun `mark read succeeds when the row belongs to the caller`() {
        val auth = mock(Authentication::class.java)

        given(userService.getAuthenticatedUser(auth)).willReturn(user(7, "bob"))
        given(notificationRepository.markRead(12, 7)).willReturn(1)

        service.markRead(auth, 12)

        verify(notificationRepository).markRead(12, 7)
    }

    @Test
    fun `mark all read clears the badge in one statement`() {
        val auth = mock(Authentication::class.java)

        given(userService.getAuthenticatedUser(auth)).willReturn(user(7, "bob"))

        service.markAllRead(auth)

        verify(notificationRepository).markAllRead(7)
    }

    @Test
    fun `the feed reads both read and unread, newest first`() {
        // The whole point of the read column: marking something read must not
        // make it disappear out from under the cursor, which is what would
        // happen if the feed reused the unread-only query.
        val auth = mock(Authentication::class.java)
        val pageable = PageRequest.of(0, 30)

        given(userService.getAuthenticatedUser(auth)).willReturn(user(7, "bob"))
        given(notificationRepository.findAllByToUserIdOrderByCreatedAtDesc(7, pageable))
            .willReturn(PageImpl(emptyList()))

        service.getRecent(auth, pageable)

        verify(notificationRepository).findAllByToUserIdOrderByCreatedAtDesc(7, pageable)
        verify(notificationRepository, never()).findAllByToUserIdAndRead(eq(7L), org.mockito.ArgumentMatchers.anyBoolean())
    }

    @Test
    fun `the badge counts unread rows rather than the whole feed`() {
        val auth = mock(Authentication::class.java)

        given(userService.getAuthenticatedUser(auth)).willReturn(user(7, "bob"))
        given(notificationRepository.countByToUserIdAndRead(7, false)).willReturn(3)

        assertThat(service.unreadCount(auth)).isEqualTo(3)
    }

    // ---- the new feed types ----------------------------------------------

    @Test
    fun `a correspondence move supersedes the previous nudge for the same board`() {
        // A correspondence game runs for days. Without the sweep, a player who
        // does not open the bell for a week finds one row per half-move, all
        // of them saying the same thing about the same board — and a badge
        // counting a dozen "your move"s for a single game.
        val bob = user(7, "bob")
        val alice = user(3, "alice")
        val game = lobbyGame("g1")
        val stale = Notification(type = NotificationType.YOUR_MOVE, toUser = bob, lobbyGame = game)

        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))
        given(notificationRepository.findAllByLobbyGameIdAndType("g1", NotificationType.YOUR_MOVE))
            .willReturn(listOf(stale))

        service.deliverYourMove(bob, alice, game, listOf("g1", 1, 2))

        verify(notificationRepository).delete(stale)
        assertThat(savedNotification().type).isEqualTo(NotificationType.YOUR_MOVE)
    }

    @Test
    fun `a correspondence move leaves the other player's nudge alone`() {
        // findAllByLobbyGameIdAndType is not scoped by recipient: both players
        // get YOUR_MOVE rows for the same board over the game's life, and
        // deleting by game id alone would wipe the opponent's outstanding
        // nudge every time they moved.
        val bob = user(7, "bob")
        val alice = user(3, "alice")
        val game = lobbyGame("g1")
        val theirs = Notification(type = NotificationType.YOUR_MOVE, toUser = alice, lobbyGame = game)

        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))
        given(notificationRepository.findAllByLobbyGameIdAndType("g1", NotificationType.YOUR_MOVE))
            .willReturn(listOf(theirs))

        service.deliverYourMove(bob, alice, game, listOf("g1", 1, 2))

        verify(notificationRepository, never()).delete(theirs)
    }

    @Test
    fun `a settled stake tells the winner what landed, net of the rake`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverStakeSettled(
            user = user(7, "bob"),
            lobbyGame = lobbyGame("g1"),
            type = NotificationType.GAME_STAKE_WON,
            amount = BigDecimal("10.00").subtract(BigDecimal("1.00")),
            about = listOf("g1", 1),
        )

        assertThat(savedNotification().message).isEqualTo("+$9.00")
    }

    @Test
    fun `a lost stake is signed negative so the copy never has to say which way it went`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverStakeSettled(
            user = user(7, "bob"),
            lobbyGame = lobbyGame("g1"),
            type = NotificationType.GAME_STAKE_LOST,
            amount = BigDecimal("10.00").negate(),
            about = listOf("g1", 1),
        )

        assertThat(savedNotification().message).isEqualTo("-$10.00")
    }

    @Test
    fun `a drawn game notifies nobody`() {
        // A draw refunds both stakes untouched. There is no winner and no
        // loser, and "your stake came back" is not worth an interruption.
        given(lobbyRepository.findById("g1")).willReturn(java.util.Optional.of(lobbyGame("g1")))

        service.onGameStakeSettled(
            GameStakeSettledEvent(
                lobbyGameId = "g1",
                winnerUserId = null,
                loserUserId = null,
                whiteUserId = 3,
                blackUserId = 7,
                stake = BigDecimal("10.00"),
                rake = BigDecimal.ZERO,
                isDraw = true,
            ),
        )

        verifyNoInteractions(userRepository)
    }

    @Test
    fun `a credited deposit names the amount, token and network`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverDepositCredited(user(7, "bob"), BigDecimal("50.00"), "USDT", "TRON", listOf(5L))

        assertThat(savedNotification().message).isEqualTo("+$50.00 · USDT TRON")
    }

    @Test
    fun `a tournament reminder carries the tournament id so the row can be tapped`() {
        // The link is built from targetId. Without it the reminder renders as a
        // tappable row that goes to the home page — the one notification whose
        // entire purpose is to get the user to a specific lobby before it
        // starts.
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverTournamentStarting(user(7, "bob"), "t9", "Saturday Blitz Arena", 10, listOf("t9", 10L))

        val saved = savedNotification()

        assertThat(saved.targetId).isEqualTo("t9")
        assertThat(linkFor(saved)).isEqualTo("/tournament/t9")
        assertThat(saved.message).isEqualTo("Saturday Blitz Arena starts in 10 min")
    }

    @Test
    fun `a tournament reminder counts down to the start and names the prize fund on its meta line`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))
        val startsAt = Instant.parse("2026-11-21T18:00:00Z")

        service.deliverTournamentStarting(
            user(7, "bob"),
            "t9",
            "Saturday Blitz Arena",
            10,
            listOf("t9", 10L),
            startsAt = startsAt,
            prizeFund = BigDecimal("250.00"),
        )

        val saved = savedNotification()

        assertThat(saved.deadlineAt).isEqualTo(startsAt)
        assertThat(saved.meta).isEqualTo("$250 prize fund")
    }

    @Test
    fun `a tournament reminder published before it carried the start still counts down, from the minutes it named`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))
        val before = Instant.now()

        service.deliverTournamentStarting(user(7, "bob"), "t9", "Saturday Blitz Arena", 10, listOf("t9", 10L))

        val saved = savedNotification()

        assertThat(saved.deadlineAt).isBetween(before.plusSeconds(600), Instant.now().plusSeconds(600))
        assertThat(saved.meta).isNull()
    }

    @Test
    fun `a prize notification carries the tournament id too`() {
        given(userSettingsRepository.findByUserId(7)).willReturn(UserSettings(userId = 7))

        service.deliverTournamentPrizeWon(user(7, "bob"), "t9", "Saturday Blitz Arena", 2, listOf("t9"))

        assertThat(linkFor(savedNotification())).isEqualTo("/tournament/t9")
    }

    // ---- a your-move nudge that comes late (EG-510) ---------------------
    //
    // YourMoveEvent is heard as the move commits (EG-547), but a replica that
    // stops before Modulith marks the delivery done leaves it to a
    // resubmission -- minutes late. By then the player may have moved, or the
    // game be over: a nudge then says the opposite of the board (the owner's
    // decision, 2026-10-09: no effect, a WARN).

    /** Bob is white on board g1 against alice, the game [status] with [onMove] to play. */
    private fun board(
        status: GameStatus,
        onMove: GameSide?,
    ): LobbyGame {
        val bob = user(7, "bob")
        val alice = user(3, "alice")
        val board = lobbyGame("g1").copy(whitePlayer = bob, blackPlayer = alice)

        given(userRepository.findById(7L)).willReturn(Optional.of(bob))
        given(userRepository.findById(3L)).willReturn(Optional.of(alice))
        given(lobbyRepository.findById("g1")).willReturn(Optional.of(board))
        given(gameRepository.findById("g1")).willReturn(
            Optional.of(
                Game(
                    id = "g1",
                    lobby = board,
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = status,
                    whitePlayerNickname = "bob",
                    blackPlayerNickname = "alice",
                    currentSide = onMove,
                ),
            ),
        )

        return board
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    @Test
    fun `a your-move nudge is delivered while it is still that player's move`() {
        val board = board(GameStatus.PROGRESS, onMove = GameSide.WHITE)

        service.onYourMove(YourMoveEvent(userId = 7, lobbyGameId = "g1", fromUserId = 3))

        verify(self).deliverYourMove(nn(board.whitePlayer), nn(board.blackPlayer), board, listOf("g1", null, null))
    }

    @Test
    fun `a your-move nudge that comes after the player has moved delivers nothing, with a WARN`() {
        board(GameStatus.PROGRESS, onMove = GameSide.BLACK)
        appender.start()
        logger.addAppender(appender)

        try {
            service.onYourMove(YourMoveEvent(userId = 7, lobbyGameId = "g1", fromUserId = 3))
        } finally {
            logger.detachAppender(appender)
        }

        verifyNoInteractions(self)
        assertThat(warnings()).singleElement().asString().contains("g1")
    }

    @Test
    fun `a your-move nudge for a game that is over delivers nothing, with a WARN`() {
        board(GameStatus.RESIGN, onMove = null)
        appender.start()
        logger.addAppender(appender)

        try {
            service.onYourMove(YourMoveEvent(userId = 7, lobbyGameId = "g1", fromUserId = 3))
        } finally {
            logger.detachAppender(appender)
        }

        verifyNoInteractions(self)
        assertThat(warnings()).singleElement().asString().contains("g1")
    }
}
