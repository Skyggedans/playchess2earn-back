package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.redis.WindowHit
import com.playchess2earn.chess.shared.redis.stubWindowCounter
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional
import java.util.stream.Stream

/**
 * Every STOMP command, delivered twice.
 *
 * A command can reach the server a second time — a double tap, a frame
 * replayed after a reconnect, a player who "may resend" after
 * GAME_STATE_STALE. The interaction payload is `{a, i}` with no key to tell
 * a copy from a fresh command, so the only thing that can make the second
 * copy harmless is the board's own state: the first delivery must leave the
 * game in a state the same command is refused on, and the refusal must come
 * before anything is written — no second save, no second settlement, no
 * second frame, no second event.
 *
 * Each scenario plays the first delivery for real (the service, its domain
 * code and a board rebuilt from the game's SAN list), then hands the saved
 * game back as the repository would after the commit and delivers the
 * identical payload again. The one command this does not hold for is
 * ADD_TIME, by decision: a gift of time is additive, each delivered press
 * counts, and the cap of five per round is the bound — pinned as such below.
 *
 * The board's state cannot refuse a copy that arrives after the state has
 * come back round to where the command is valid again — a fresh offer, a new
 * round. For those a current client names what it saw (EG-478): every
 * command the round its board was in (`rn`), every answer the offer it
 * answers (`oid`). The late scenarios play a script of such commands for
 * real, then deliver one that comes back late: a copy of a step, or a command
 * sent while the board was as an earlier step left it.
 */
class GameCommandIdempotencyTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val reputationPort = mock(ReputationPort::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = userService,
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = reputationPort,
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    /** Each "+15 s" counted, and what each counter stands at: the per-round cap is judged on it. */
    private val counted = mutableListOf<WindowHit>()
    private val gifts = mutableMapOf<String, Long>()

    /** Everything a refused second delivery must leave untouched; the cache is read on the way in, so its writes are checked apart. */
    private val effects: Array<Any> =
        arrayOf(self, moneyService, ratingService, reputationPort, eventPublisher, gamePresenceService, zSet, valueOps)

    @BeforeEach
    fun stubInfrastructure() {
        // One cache mock serves both the lichess board and the timers: a miss
        // on the board means it is rebuilt from the game's own SAN list, which
        // is what makes the second delivery see the board the first one left.
        given(cacheManager.getCache(anyString())).willReturn(cache)
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        stubWindowCounter(redisTemplate) { hit ->
            counted += hit

            gifts.merge(hit.key, hit.by, Long::plus)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("interactions")
    @GameRule("GR-INTER-08")
    fun `a second delivery of an interaction is refused before it writes`(scenario: Scenario) {
        deliveredTwice(scenario)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("moves")
    @GameRule("GR-INTER-09")
    fun `a second delivery of a move is refused before it writes`(scenario: Scenario) {
        deliveredTwice(scenario)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("lateAnswers")
    @GameRule("GR-INTER-17")
    fun `a late answer naming an offer since replaced is refused before it writes`(scenario: LateScenario) {
        refusedLate(scenario)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("lateRounds")
    @GameRule("GR-INTER-18")
    fun `a late command for a round the board has left is refused before it writes`(scenario: LateScenario) {
        refusedLate(scenario)
    }

    @Test
    fun `a command that names no offer and no round is not checked`() {
        // What an older web build sends: `{a, i}` alone. Its answer goes
        // through on a board whose offer has an id, as it always did.
        val offered = deliver(bob, interaction(GameAction.OFFER, GameInteraction.DRAW), board(GameStatus.PROGRESS))

        assertThat(offered.offerId).isNotNull()

        val declined = deliver(alice, interaction(GameAction.CANCEL, GameInteraction.DRAW), offered)

        assertThat(declined.status).isEqualTo(GameStatus.PROGRESS)
        assertThat(declined.offerNickname).isNull()
    }

    @Test
    fun `every offer has an id of its own`() {
        // A decline in between, so the second offer is made on the same board
        // the first one stood on.
        val first = deliver(bob, interaction(GameAction.OFFER, GameInteraction.DRAW), board(GameStatus.PROGRESS))
        val declined = deliver(alice, interaction(GameAction.CANCEL, GameInteraction.DRAW), first)
        val second = deliver(bob, interaction(GameAction.OFFER, GameInteraction.DRAW), declined)

        assertThat(first.offerId).isNotNull()
        assertThat(second.offerId).isNotNull().isNotEqualTo(first.offerId)
    }

    @Test
    @GameRule("GR-CLOCK-05")
    fun `a second gift of time is a second gift, and the sixth is nothing`() {
        // Black is on the clock; alice (white) gives, five times, then once more.
        // The per-round counter is Redis's: what it answers is what the cap is
        // judged on, so it counts 1..6 and the key it counted under is read
        // back — the game, the round and the giver, or the cap would span
        // rounds or be shared by both players.
        given(cache.get(nn(any()), nn(eq(GameTimers::class.java))))
            .willReturn(GameTimers(GameSide.BLACK, System.currentTimeMillis() + 60_000))
        val command = Command.Interaction(GameAction.OFFER, GameInteraction.ADD_TIME)

        val first = deliver(alice, command, clockedBoard())
        assertThat(first.blackPlayerTime).isEqualTo(215_000)

        val second = deliver(alice, command, first)
        assertThat(second.blackPlayerTime).isEqualTo(230_000)
        assertThat(second.whitePlayerTime).isEqualTo(300_000)

        val fifth = deliver(alice, command, deliver(alice, command, deliver(alice, command, second)))
        assertThat(fifth.blackPlayerTime).isEqualTo(275_000)

        val sixth = deliver(alice, command, fifth)
        assertThat(sixth.blackPlayerTime).isEqualTo(275_000)

        assertThat(counted.map { it.key })
            .hasSize(6)
            .allSatisfy { assertThat(it).contains(GAME, "::1::", GameSide.WHITE.name) }
    }

    private fun deliveredTwice(scenario: Scenario) {
        val afterFirst = deliver(scenario.sender, scenario.command, scenario.before)

        assertThat(afterFirst.status).isEqualTo(scenario.afterFirst)
        clearInvocations(*effects)
        counted.clear()

        given(gameRepository.findById(GAME)).willReturn(Optional.of(afterFirst))

        clearInvocations(cache)

        assertThatThrownBy { scenario.command.deliver(service, authentication) }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(scenario.secondRefusal)
            }
        verifyNoInteractions(*effects)
        assertThat(counted).isEmpty()
        verify(cache, never()).put(nn(any()), any())
        verify(cache, never()).evict(nn(any()))
    }

    private fun refusedLate(scenario: LateScenario) {
        // seen[k] is the board after the first k steps: what a command written
        // then would have named.
        val seen = mutableListOf(scenario.before)
        val sent = mutableListOf<Command>()

        scenario.script.forEach { step ->
            val command = step.compose(seen.last())

            sent += command
            seen += deliver(step.sender, command, seen.last())
        }

        val (sender, late) =
            when (val late = scenario.late) {
                is Late.CopyOf -> scenario.script[late.step].sender to sent[late.step]
                is Late.SentSeeing -> late.step.sender to late.step.compose(seen[late.stepsDone])
            }

        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(seen.last()))
        clearInvocations(*effects)
        counted.clear()
        clearInvocations(cache)

        assertThatThrownBy { late.deliver(service, authentication) }
            .isInstanceOfSatisfying(GameException::class.java) {
                assertThat(it.code).isEqualTo(scenario.refusal)
            }
        verifyNoInteractions(*effects)
        assertThat(counted).isEmpty()
        verify(cache, never()).put(nn(any()), any())
        verify(cache, never()).evict(nn(any()))
    }

    /** Plays [command] by [sender] on [board] for real and returns what the service saved. */
    private fun deliver(
        sender: User,
        command: Command,
        board: Game,
    ): Game {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board))
        clearInvocations(self)

        command.deliver(service, authentication)

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun <T> eq(value: T): T = org.mockito.ArgumentMatchers.eq(value)

    /** How a scenario reaches the service: the two STOMP destinations. */
    sealed interface Command {
        fun deliver(
            service: GameService,
            authentication: Authentication,
        )

        /** An interaction; an older client names no offer and no round. */
        data class Interaction(
            val action: GameAction,
            val interaction: GameInteraction,
            val offerId: String? = null,
            val roundNumber: Int = 0,
        ) : Command {
            override fun deliver(
                service: GameService,
                authentication: Authentication,
            ) {
                service.persistInteraction(
                    authentication,
                    GAME,
                    StompGameInteractionDto(action, interaction, offerId = offerId, roundNumber = roundNumber),
                )
            }
        }

        data class Move(
            val from: String,
            val to: String,
            val number: Int,
            val roundNumber: Int = 0,
        ) : Command {
            override fun deliver(
                service: GameService,
                authentication: Authentication,
            ) {
                service.persistMove(
                    authentication,
                    GAME,
                    StompGameMoveDto(
                        fromSquare = from,
                        toSquare = to,
                        uci = from + to,
                        time = 0L,
                        number = number,
                        roundNumber = roundNumber,
                    ),
                )
            }
        }
    }

    /** One command of a script: [sender] sends what [compose] writes against the board they see. */
    class Step(
        val sender: User,
        val compose: (Game) -> Command,
    )

    /** What comes back once the script has been played. */
    sealed interface Late {
        /** A copy of what step [step] sent (counted from 0), delivered again. */
        data class CopyOf(
            val step: Int,
        ) : Late

        /** [step], written against the board as the first [stepsDone] steps left it and delivered only now. */
        class SentSeeing(
            val stepsDone: Int,
            val step: Step,
        ) : Late
    }

    class LateScenario(
        private val name: String,
        val before: Game,
        val script: List<Step>,
        val late: Late,
        val refusal: StompErrorCode,
    ) {
        override fun toString() = name
    }

    class Scenario(
        private val name: String,
        val sender: User,
        val before: Game,
        val command: Command,
        val afterFirst: GameStatus,
        val secondRefusal: StompErrorCode,
    ) {
        override fun toString() = name
    }

    /** A ply as the database keeps it, for boards that must carry their moves. */
    private data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
    )

    companion object {
        private const val GAME = "g1"
        private const val CLOCK = 300_000

        private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        /** The lobby behind every board here; [staked] puts $10 on it and both players in their seats. */
        private fun lobby(
            timeLimit: GameTimeLimit,
            staked: Boolean = false,
        ) = LobbyGame(
            id = GAME,
            bet = if (staked) BigDecimal("10") else BigDecimal.ZERO,
            timeLimit = timeLimit,
            time = CLOCK,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = "alice",
            type = GameType.PUBLIC,
            creator = alice,
            whitePlayer = alice.takeIf { staked },
            blackPlayer = bob.takeIf { staked },
        )

        /** A casual untimed board — nothing to settle — alice white, bob black, with [plies] already played. */
        private fun board(
            status: GameStatus,
            offerNickname: String? = null,
            rematchOffered: Boolean? = null,
            plies: List<Ply> = emptyList(),
        ): Game {
            val game =
                Game(
                    id = GAME,
                    lobby = lobby(GameTimeLimit.UNLIMITED),
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = status,
                    offerNickname = offerNickname,
                    rematchOffered = rematchOffered,
                    sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
                    halfMoves = plies.size,
                    whitePlayerNickname = "alice",
                    blackPlayerNickname = "bob",
                )

            return game.copy(
                allMoves =
                    plies.mapIndexed { index, ply ->
                        GameMove(
                            gameId = GAME,
                            roundNumber = 1,
                            number = index + 1,
                            game = game,
                            fromSquare = ply.from,
                            toSquare = ply.to,
                            piece = ply.piece,
                            san = ply.san,
                            uci = ply.from + ply.to,
                            side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                            time = 0L,
                            whitePlayerTime = 0,
                            blackPlayerTime = 0,
                        )
                    },
            )
        }

        /**
         * A finished staked board with both seats on the lobby — what a staked
         * rematch escrows against: alice white, bob black, $10 each.
         */
        private fun stakedBoard(
            status: GameStatus,
            offerNickname: String? = null,
            rematchOffered: Boolean? = null,
        ): Game =
            board(status, offerNickname = offerNickname, rematchOffered = rematchOffered)
                .copy(lobby = lobby(GameTimeLimit.UNLIMITED, staked = true))

        /** A live clocked board for the gift of time: alice white with 300 s, bob black with 200 s. */
        private fun clockedBoard() =
            Game(
                id = GAME,
                lobby = lobby(GameTimeLimit.LIMITED),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = CLOCK,
                blackPlayerTime = 200_000,
            )

        private val oneMove = listOf(Ply("e2", "e4", 'P', "e4"))

        /** 1.f3 e5 2.g4 — black mates next with Qh4#. */
        private val foolsMate =
            listOf(
                Ply("f2", "f3", 'P', "f3"),
                Ply("e7", "e5", 'P', "e5"),
                Ply("g2", "g4", 'P', "g4"),
            )

        /** 1.e4 e5 — both sides have moved. */
        private val openGame =
            listOf(
                Ply("e2", "e4", 'P', "e4"),
                Ply("e7", "e5", 'P', "e5"),
            )

        private fun interaction(
            action: GameAction,
            interaction: GameInteraction,
        ) = Command.Interaction(action, interaction)

        /** A current client's command: it names the round its board is in. */
        private fun User.sends(
            action: GameAction,
            interaction: GameInteraction,
        ) = Step(this) { board -> Command.Interaction(action, interaction, roundNumber = board.currentRoundNumber) }

        /** A current client's answer to an offer: the round, and the offer it answers. */
        private fun User.answers(
            action: GameAction,
            interaction: GameInteraction,
        ) = Step(this) { board ->
            Command.Interaction(action, interaction, offerId = board.offerId, roundNumber = board.currentRoundNumber)
        }

        /** A current client's move: the ply it is, and the round. */
        private fun User.plays(
            from: String,
            to: String,
        ) = Step(this) { board ->
            Command.Move(from, to, number = board.moves.size + 1, roundNumber = board.currentRoundNumber)
        }

        private fun lateAnswer(
            name: String,
            before: Game,
            script: List<Step>,
            late: Late,
        ) = Arguments.of(LateScenario(name, before, script, late, StompErrorCode.OFFER_MISMATCH))

        private fun lateRound(
            name: String,
            before: Game,
            script: List<Step>,
            late: Late,
        ) = Arguments.of(LateScenario(name, before, script, late, StompErrorCode.ROUND_MISMATCH))

        private fun scenario(
            name: String,
            sender: User,
            before: Game,
            command: Command,
            afterFirst: GameStatus,
            secondRefusal: StompErrorCode,
        ) = Arguments.of(Scenario(name, sender, before, command, afterFirst, secondRefusal))

        @JvmStatic
        fun interactions(): Stream<Arguments> =
            Stream.of(
                scenario(
                    "offering a draw twice",
                    alice,
                    board(GameStatus.PROGRESS),
                    interaction(GameAction.OFFER, GameInteraction.DRAW),
                    GameStatus.OFFER_DRAW,
                    StompErrorCode.OFFER_ALREADY_SENT,
                ),
                scenario(
                    "accepting a draw twice",
                    alice,
                    board(GameStatus.OFFER_DRAW, offerNickname = "bob"),
                    interaction(GameAction.CONFIRM, GameInteraction.DRAW),
                    GameStatus.DRAW,
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                ),
                scenario(
                    "declining a draw twice",
                    alice,
                    board(GameStatus.OFFER_DRAW, offerNickname = "bob"),
                    interaction(GameAction.CANCEL, GameInteraction.DRAW),
                    GameStatus.PROGRESS,
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                ),
                scenario(
                    "resigning twice",
                    alice,
                    board(GameStatus.PROGRESS),
                    interaction(GameAction.CONFIRM, GameInteraction.RESIGN),
                    GameStatus.RESIGN,
                    StompErrorCode.GAME_NOT_STARTED,
                ),
                scenario(
                    "aborting twice",
                    alice,
                    board(GameStatus.START),
                    interaction(GameAction.CANCEL, GameInteraction.CANCEL_GAME),
                    GameStatus.CANCEL,
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                ),
                scenario(
                    "asking for a takeback twice",
                    alice,
                    board(GameStatus.PROGRESS, plies = oneMove),
                    interaction(GameAction.OFFER, GameInteraction.REVERT_MOVE),
                    GameStatus.OFFER_REVERT_MOVE,
                    StompErrorCode.OFFER_ALREADY_SENT,
                ),
                scenario(
                    "granting a takeback twice",
                    alice,
                    board(GameStatus.OFFER_REVERT_MOVE, offerNickname = "bob", plies = oneMove),
                    interaction(GameAction.CONFIRM, GameInteraction.REVERT_MOVE),
                    GameStatus.REVERT_MOVE,
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                ),
                scenario(
                    "declining a takeback twice",
                    alice,
                    board(GameStatus.OFFER_REVERT_MOVE, offerNickname = "bob", plies = oneMove),
                    interaction(GameAction.CANCEL, GameInteraction.REVERT_MOVE),
                    GameStatus.PROGRESS,
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                ),
                scenario(
                    "offering a rematch twice",
                    alice,
                    board(GameStatus.RESIGN),
                    interaction(GameAction.OFFER, GameInteraction.REMATCH),
                    GameStatus.RESIGN,
                    StompErrorCode.OFFER_ALREADY_SENT,
                ),
                scenario(
                    "accepting a rematch twice",
                    alice,
                    board(GameStatus.RESIGN, offerNickname = "bob", rematchOffered = true),
                    interaction(GameAction.CONFIRM, GameInteraction.REMATCH),
                    GameStatus.START,
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                ),
                scenario(
                    "accepting a staked rematch twice",
                    alice,
                    stakedBoard(GameStatus.RESIGN, offerNickname = "bob", rematchOffered = true),
                    interaction(GameAction.CONFIRM, GameInteraction.REMATCH),
                    GameStatus.START,
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                ),
                scenario(
                    "declining a rematch twice",
                    alice,
                    board(GameStatus.RESIGN, offerNickname = "bob", rematchOffered = true),
                    interaction(GameAction.CANCEL, GameInteraction.REMATCH),
                    GameStatus.RESIGN,
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                ),
            )

        @JvmStatic
        fun moves(): Stream<Arguments> =
            Stream.of(
                scenario(
                    "the opening move twice",
                    alice,
                    board(GameStatus.START),
                    Command.Move("e2", "e4", number = 1),
                    GameStatus.START,
                    StompErrorCode.NOT_YOUR_TURN,
                ),
                scenario(
                    "the mating move twice",
                    bob,
                    board(GameStatus.PROGRESS, plies = foolsMate),
                    Command.Move("d8", "h4", number = 4),
                    GameStatus.FINISH,
                    StompErrorCode.GAME_NOT_STARTED,
                ),
            )

        /** Same round, another offer: only the offer's id tells the answer's from the one standing. */
        @JvmStatic
        fun lateAnswers(): Stream<Arguments> =
            Stream.of(
                lateAnswer(
                    "a decline naming a draw offer since declined and made again",
                    board(GameStatus.PROGRESS),
                    listOf(
                        bob.sends(GameAction.OFFER, GameInteraction.DRAW),
                        alice.answers(GameAction.CANCEL, GameInteraction.DRAW),
                        bob.sends(GameAction.OFFER, GameInteraction.DRAW),
                    ),
                    Late.CopyOf(step = 1),
                ),
                lateAnswer(
                    // Alice pressed Accept on the first offer; her command
                    // arrives after bob withdrew it and offered again.
                    "an accept naming a draw offer since withdrawn and made again",
                    board(GameStatus.PROGRESS),
                    listOf(
                        bob.sends(GameAction.OFFER, GameInteraction.DRAW),
                        bob.answers(GameAction.CANCEL, GameInteraction.DRAW),
                        bob.sends(GameAction.OFFER, GameInteraction.DRAW),
                    ),
                    Late.SentSeeing(stepsDone = 1, alice.answers(GameAction.CONFIRM, GameInteraction.DRAW)),
                ),
                lateAnswer(
                    "a grant naming a takeback request since granted and asked again",
                    board(GameStatus.PROGRESS, plies = openGame),
                    listOf(
                        alice.plays("g1", "f3"),
                        alice.sends(GameAction.OFFER, GameInteraction.REVERT_MOVE),
                        bob.answers(GameAction.CONFIRM, GameInteraction.REVERT_MOVE),
                        alice.plays("b1", "c3"),
                        alice.sends(GameAction.OFFER, GameInteraction.REVERT_MOVE),
                    ),
                    Late.CopyOf(step = 2),
                ),
                lateAnswer(
                    // Accepting escrows both stakes and starts a round: the
                    // refusal has to come before any of it.
                    "an acceptance naming a staked rematch offer since withdrawn and made again",
                    stakedBoard(GameStatus.RESIGN),
                    listOf(
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        bob.answers(GameAction.CANCEL, GameInteraction.REMATCH),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                    ),
                    Late.SentSeeing(stepsDone = 1, alice.answers(GameAction.CONFIRM, GameInteraction.REMATCH)),
                ),
                lateAnswer(
                    "a withdrawal naming a rematch offer since withdrawn, once the opponent offers",
                    board(GameStatus.RESIGN),
                    listOf(
                        alice.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        alice.answers(GameAction.CANCEL, GameInteraction.REMATCH),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                    ),
                    Late.CopyOf(step = 1),
                ),
            )

        /** The next round reopened the board: only the round tells the command's board from this one. */
        @JvmStatic
        fun lateRounds(): Stream<Arguments> =
            Stream.of(
                lateRound(
                    "a resignation from the round before, once the next is under way",
                    board(GameStatus.PROGRESS, plies = openGame),
                    listOf(
                        alice.sends(GameAction.OFFER, GameInteraction.RESIGN),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        alice.answers(GameAction.CONFIRM, GameInteraction.REMATCH),
                        // Round 2 swaps the colours (EG-501): bob has white.
                        bob.plays("e2", "e4"),
                        alice.plays("e7", "e5"),
                    ),
                    Late.CopyOf(step = 0),
                ),
                lateRound(
                    // Sent at the start of round 1, held up while round 1 was
                    // played out, and arriving at the start of round 2 — where
                    // an abort is allowed again.
                    "an abort from the start of the round before, at the start of the next",
                    board(GameStatus.START),
                    listOf(
                        alice.plays("e2", "e4"),
                        bob.plays("e7", "e5"),
                        alice.sends(GameAction.OFFER, GameInteraction.RESIGN),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        alice.answers(GameAction.CONFIRM, GameInteraction.REMATCH),
                    ),
                    Late.SentSeeing(stepsDone = 0, alice.sends(GameAction.CONFIRM, GameInteraction.CANCEL_GAME)),
                ),
                lateRound(
                    "a gift of time from the round before, once the next one's clock runs",
                    clockedBoard(),
                    listOf(
                        alice.sends(GameAction.OFFER, GameInteraction.ADD_TIME),
                        alice.sends(GameAction.OFFER, GameInteraction.RESIGN),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        alice.answers(GameAction.CONFIRM, GameInteraction.REMATCH),
                        bob.plays("e2", "e4"),
                        alice.plays("e7", "e5"),
                    ),
                    Late.CopyOf(step = 0),
                ),
                lateRound(
                    "an acceptance from the round before, once the next rematch offer stands",
                    board(GameStatus.RESIGN),
                    listOf(
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        alice.answers(GameAction.CONFIRM, GameInteraction.REMATCH),
                        bob.plays("e2", "e4"),
                        alice.plays("e7", "e5"),
                        alice.sends(GameAction.OFFER, GameInteraction.RESIGN),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                    ),
                    Late.CopyOf(step = 1),
                ),
                lateRound(
                    // The ply number matches — 1 in either round — and alice
                    // is white and to move in both: every rematch swaps the
                    // colours (EG-501), so the next round with her seats is
                    // the one after next. Only the round is left to tell them.
                    "the first move of a round, at the start of the next one with the same seats",
                    board(GameStatus.START),
                    listOf(
                        alice.plays("e2", "e4"),
                        bob.plays("e7", "e5"),
                        alice.sends(GameAction.OFFER, GameInteraction.RESIGN),
                        bob.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        alice.answers(GameAction.CONFIRM, GameInteraction.REMATCH),
                        bob.plays("e2", "e4"),
                        alice.plays("e7", "e5"),
                        bob.sends(GameAction.OFFER, GameInteraction.RESIGN),
                        alice.sends(GameAction.OFFER, GameInteraction.REMATCH),
                        bob.answers(GameAction.CONFIRM, GameInteraction.REMATCH),
                    ),
                    Late.CopyOf(step = 0),
                ),
            )
    }
}
