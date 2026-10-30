package com.playchess2earn.chess.notification

import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AutoWithdrawalFiledEvent
import com.playchess2earn.chess.shared.event.AutoWithdrawalPausedEvent
import com.playchess2earn.chess.shared.event.DepositCreditedEvent
import com.playchess2earn.chess.shared.event.DirectMessageSentEvent
import com.playchess2earn.chess.shared.event.FairPlayRefundPaidEvent
import com.playchess2earn.chess.shared.event.FollowedEvent
import com.playchess2earn.chess.shared.event.FriendshipRemovedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestAcceptedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestDeclinedEvent
import com.playchess2earn.chess.shared.event.FriendshipRequestedEvent
import com.playchess2earn.chess.shared.event.GameStakeSettledEvent
import com.playchess2earn.chess.shared.event.KycDecidedEvent
import com.playchess2earn.chess.shared.event.LobbyGameAcceptedEvent
import com.playchess2earn.chess.shared.event.LobbyGameCanceledEvent
import com.playchess2earn.chess.shared.event.LobbyGameInvitedEvent
import com.playchess2earn.chess.shared.event.LobbyGameOutbidEvent
import com.playchess2earn.chess.shared.event.ResponsibleBreakEndedEvent
import com.playchess2earn.chess.shared.event.ResponsibleLimitRaiseAppliedEvent
import com.playchess2earn.chess.shared.event.SponsorMemberInvitedEvent
import com.playchess2earn.chess.shared.event.TournamentGameReadyEvent
import com.playchess2earn.chess.shared.event.TournamentPrizeWonEvent
import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
import com.playchess2earn.chess.shared.event.TournamentStartingEvent
import com.playchess2earn.chess.shared.event.TribunalAppealDecidedEvent
import com.playchess2earn.chess.shared.event.TribunalCaseOpenedEvent
import com.playchess2earn.chess.shared.event.TribunalVerdictEvent
import com.playchess2earn.chess.shared.event.YourMoveEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.util.Optional

/**
 * Every notification listener tells a repeat from the next notice of its kind
 * (EG-544).
 *
 * Each one gives its delivery a key: the type, the recipient and what makes
 * the notice that notice -- the friend request's row, the deposit's id, the
 * round that settled, the ply the opponent made. The same event heard twice
 * finds its key taken and delivers nothing; the next event of the kind --
 * another deposit, a new request after a decline, the opponent's next move --
 * has a key of its own and is delivered.
 *
 * Driven through the real listeners, over a key store in memory; how the keys
 * are kept, and in which transaction, is [NotificationDeliveryRepeatTest]'s
 * business.
 */
class NotificationListenerRepeatTest {
    private val notificationRepository = mock(NotificationRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val lobbies = mock(LobbyRepository::class.java)
    private val games = mock(GameRepository::class.java)
    private val deliveries = mock(NotificationDeliveries::class.java)
    private val taken = mutableSetOf<String>()
    private val rows = mutableListOf<Notification>()

    private val service = notifications()

    @BeforeEach
    fun stub() {
        given(deliveries.claim(anyString())).willAnswer { taken.add(it.getArgument(0)) }
        given(
            notificationRepository.saveAndFlush(nn(any(Notification::class.java))),
        ).willAnswer { it.getArgument<Notification>(0).also(rows::add) }
        given(notificationRepository.findAllByToUserIdAndTypeAndTargetId(anyLong(), nn(any()), anyString())).willAnswer { call ->
            rows.filter {
                it.toUser.id == call.getArgument<Long>(0) && it.type == call.getArgument(1) && it.targetId == call.getArgument(2)
            }
        }
        USERS.forEach { given(users.findById(it.id!!)).willReturn(Optional.of(it)) }
        listOf("g1", "g2").forEach { id ->
            given(lobbies.findById(id)).willReturn(Optional.of(lobby(id)))
            // Bob, white, is on move.
            given(games.findById(id)).willReturn(Optional.of(board(id)))
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("listeners")
    fun `a listener that hears the same event twice delivers once, and the next event of its kind again`(case: Case) {
        case.hear(service, false)

        val once = rows.size

        assertThat(once).`as`("delivered the first time").isPositive()

        case.hear(service, false)

        assertThat(rows).`as`("delivered again for the same event").hasSize(once)

        case.hear(service, true)

        assertThat(rows.size).`as`("delivered for the next event of the kind").isGreaterThan(once)
    }

    @Test
    fun `a verdict names the case it decided, so its link can open it`() {
        // The client has parsed ?case= and expanded that verdict in the archive
        // since the archive shipped, and nothing ever built the address. The
        // link is derived from targetId, so the row has to carry the case
        // (EG-673).
        service.onTribunalVerdict(TribunalVerdictEvent(1531L, BOB.id!!, guilty = true))

        assertThat(rows.single { it.type == NotificationType.TRIBUNAL_VERDICT }.targetId).isEqualTo("1531")
    }

    @Test
    fun `a message is not announced again while its thread's notice is still unread, and is once the thread was read`() {
        val sent =
            DirectMessageSentEvent(conversationId = 5, fromUserId = ALICE.id!!, toUserId = BOB.id!!, preview = "hi", isFirstUnread = true)

        service.onDirectMessageSent(sent)
        service.onDirectMessageSent(sent)

        assertThat(rows).hasSize(1)

        // Reading the thread takes its notice away (onDirectConversationRead).
        rows.clear()
        service.onDirectMessageSent(sent)

        assertThat(rows).hasSize(1)
    }

    /** One listener: [hear] delivers its event, or with `next` the next event of the kind. */
    class Case(
        private val name: String,
        val hear: (NotificationService, Boolean) -> Unit,
    ) {
        override fun toString() = name
    }

    private fun notifications(): NotificationService {
        lateinit var real: NotificationService

        val self =
            mock(NotificationService::class.java) { call ->
                try {
                    call.method.invoke(real, *call.arguments)
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        val mapper = mock(NotificationMapper::class.java)

        given(mapper.mapToStompDto(nn(any(Notification::class.java)))).willReturn(mock(StompNotificationDto::class.java))

        real =
            NotificationService(
                notificationMapper = mapper,
                notificationRepository = notificationRepository,
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                userService = mock(UserService::class.java),
                userRepository = users,
                lobbyRepository = lobbies,
                gameRepository = games,
                lobbyService = mock(LobbyService::class.java),
                friendService = mock(FriendService::class.java),
                userSettingsRepository = mock(UserSettingsRepository::class.java),
                pushService = mock(PushService::class.java),
                notificationDeliveries = deliveries,
                webClientBaseUrl = "https://web.test",
                self = self,
            )

        return real
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    companion object {
        private val ALICE = User(id = 3L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 7L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))
        private val CAROL = User(id = 8L, email = "carol@example.com", nickname = "carol", roles = listOf(UserRole.USER))
        private val USERS = listOf(ALICE, BOB, CAROL)
        private val TEN = BigDecimal("10")

        /** Alice's challenge to Bob: Bob white, Alice black. */
        private fun lobby(id: String) =
            LobbyGame(
                id = id,
                bet = TEN,
                timeLimit = GameTimeLimit.UNLIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.CHALLENGE,
                creator = ALICE,
                whitePlayer = BOB,
                blackPlayer = ALICE,
            )

        private fun board(id: String) =
            Game(
                id = id,
                lobby = lobby(id),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = GameStatus.PROGRESS,
                currentSide = GameSide.WHITE,
                whitePlayerNickname = "bob",
                blackPlayerNickname = "alice",
            )

        private fun case(
            name: String,
            hear: (NotificationService, Boolean) -> Unit,
        ) = Case(name, hear)

        /** The id of the event heard: the first one, or the next of its kind. */
        private fun id(next: Boolean) = if (next) 2L else 1L

        private fun game(next: Boolean) = if (next) "g2" else "g1"

        @JvmStatic
        fun listeners(): List<Case> =
            listOf(
                case("an invitation to play") { s, next -> s.onLobbyGameInvited(LobbyGameInvitedEvent(BOB.id!!, game(next))) },
                case("a challenge accepted") { s, next -> s.onLobbyGameAccepted(LobbyGameAcceptedEvent(BOB.id!!, game(next))) },
                case("a challenge declined") { s, next -> s.onLobbyGameCanceled(LobbyGameCanceledEvent(BOB.id!!, game(next))) },
                case("a tournament board ready") { s, next -> s.onTournamentGameReady(TournamentGameReadyEvent(BOB.id!!, game(next))) },
                // The next event of the kind is the same game outbid again, by
                // a higher bid: that is a second slip, not a repeat of the
                // first, which is why the bid is part of the key (EG-372).
                case("a game outbid") { s, next ->
                    s.onLobbyGameOutbid(
                        LobbyGameOutbidEvent(BOB.id!!, "g1", ALICE.id!!, if (next) BigDecimal("20") else TEN),
                    )
                },
                case("a tournament prize") { s, next ->
                    s.onTournamentPrizeWon(TournamentPrizeWonEvent(BOB.id!!, if (next) "t2" else "t1", "Cup", 1))
                },
                case("a tournament about to start") { s, next ->
                    s.onTournamentStarting(TournamentStartingEvent(listOf(BOB.id!!, CAROL.id!!), "t1", "Cup", if (next) 5 else 30))
                },
                case("your move") { s, next ->
                    s.onYourMove(YourMoveEvent(BOB.id!!, "g1", ALICE.id!!, roundNumber = 1, ply = if (next) 4 else 2))
                },
                case("a stake settled") { s, next ->
                    s.onGameStakeSettled(
                        GameStakeSettledEvent(
                            lobbyGameId = "g1",
                            winnerUserId = BOB.id!!,
                            loserUserId = ALICE.id!!,
                            whiteUserId = BOB.id!!,
                            blackUserId = ALICE.id!!,
                            stake = TEN,
                            rake = BigDecimal("0.50"),
                            isDraw = false,
                            roundNumber = if (next) 2 else 1,
                        ),
                    )
                },
                case("a deposit credited") { s, next ->
                    s.onDepositCredited(DepositCreditedEvent(BOB.id!!, TEN, "USDT", "TRX", depositId = id(next)))
                },
                case("a KYC decision") { s, next ->
                    s.onKycDecided(KycDecidedEvent(BOB.id!!, isApproved = true, verificationId = id(next)))
                },
                case("an auto-withdrawal filed") { s, next ->
                    s.onAutoWithdrawalFiled(AutoWithdrawalFiledEvent(BOB.id!!, TEN, autoApproved = false, withdrawalId = id(next)))
                },
                case("an auto-withdrawal paused") { s, next ->
                    s.onAutoWithdrawalPaused(AutoWithdrawalPausedEvent(BOB.id!!, failed = true, withdrawalId = id(next)))
                },
                case("a limit raise applied") { s, next ->
                    s.onResponsibleLimitRaiseApplied(ResponsibleLimitRaiseAppliedEvent(BOB.id!!, "DEPOSIT_DAILY", TEN, changeId = id(next)))
                },
                case("a timeout over") { s, next -> s.onResponsibleBreakEnded(ResponsibleBreakEndedEvent(BOB.id!!, breakId = id(next))) },
                case("a brand's team joined") { s, next ->
                    s.onSponsorMemberInvited(
                        SponsorMemberInvitedEvent(BOB.id!!, "nordwing", "Nordwing", ALICE.id!!, "MEMBER", memberId = id(next)),
                    )
                },
                case("a sponsorship settled") { s, next ->
                    s.onTournamentSponsorSettled(
                        TournamentSponsorSettledEvent(
                            if (next) "t2" else "t1",
                            9,
                            "nordwing",
                            "Nordwing",
                            BOB.id!!,
                            TEN,
                            TEN,
                            BigDecimal.ZERO,
                        ),
                    )
                },
                case("a friend request") { s, next ->
                    s.onFriendshipRequested(FriendshipRequestedEvent(ALICE.id!!, BOB.id!!, friendshipId = id(next)))
                },
                case("a friend request accepted") { s, next ->
                    s.onFriendshipRequestAccepted(FriendshipRequestAcceptedEvent(BOB.id!!, ALICE.id!!, friendshipId = id(next)))
                },
                case("a friend request declined") { s, next ->
                    s.onFriendshipRequestDeclined(FriendshipRequestDeclinedEvent(BOB.id!!, ALICE.id!!, friendshipId = id(next)))
                },
                case("a friendship ended") { s, next ->
                    s.onFriendshipRemoved(FriendshipRemovedEvent(ALICE.id!!, BOB.id!!, friendshipId = id(next)))
                },
                case("a new follower") { s, next -> s.onFollowed(FollowedEvent(ALICE.id!!, BOB.id!!, followId = id(next))) },
                case("a tribunal verdict") { s, next -> s.onTribunalVerdict(TribunalVerdictEvent(id(next), BOB.id!!, guilty = true)) },
                case("an appeal decided") { s, next ->
                    s.onTribunalAppealDecided(TribunalAppealDecidedEvent(id(next), 1, BOB.id!!, overturned = false))
                },
                case("a fair-play refund") { s, next ->
                    s.onFairPlayRefundPaid(FairPlayRefundPaidEvent(id(next), BOB.id!!, "g1", TEN, null))
                },
                case("a tribunal case to review") { s, next ->
                    s.onTribunalCaseOpened(TribunalCaseOpenedEvent(id(next), listOf(BOB.id!!, CAROL.id!!)))
                },
            )
    }
}
