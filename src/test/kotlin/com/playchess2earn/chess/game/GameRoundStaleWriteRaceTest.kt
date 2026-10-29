package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.analysis.AnalysisEngineClient
import com.playchess2earn.chess.analysis.AnalysisProperties
import com.playchess2earn.chess.analysis.AnalysisService
import com.playchess2earn.chess.analysis.AnalyzePositionResponse
import com.playchess2earn.chess.analysis.PositionEvaluationRepository
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.livekit.GameRecording
import com.playchess2earn.chess.livekit.GameRecordingRepository
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingAccess
import com.playchess2earn.chess.livekit.RecordingReviewPort
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.livekit.RecordingStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.SettlementSummary
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.storage.S3Properties
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import livekit.LivekitEgress
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * Writers of one round crossing each other (EG-519).
 *
 * Three paths outside the game's own transactions changed one thing on a
 * round and saved the whole row back: the live evaluation of a move, the start
 * of its recording (the LiveKit webhook) and a fair-play verdict's annulment.
 * Read before a write of the game committed and saved after it, each put the
 * round back as it had read it — over the result, the conclusion, the money
 * and the rating stamp of a round that had just ended, or over the seats a
 * rematch had just given an old row. The game's own writes did the same the
 * other way round: a round read before an evaluation, a recording start or a
 * verdict committed was written back whole after it, and lost what they set.
 *
 * Against Postgres, because what is under test is what the row holds once
 * both sides have committed. The game's side is GameService's own — a
 * resignation and an accepted rematch, through `persistInteraction` and the
 * real round writes — with what lies outside the database mocked: caches,
 * Redis, and the rating and money services, which hand back a settlement. The
 * class runs outside the ambient `@DataJpaTest` transaction so each side
 * commits on its own, as two replicas do, and the rows are removed after
 * each test.
 *
 * The interleaving is pinned as the other race tests pin it: the first side
 * does its work and holds its transaction, the round's row with it, until the
 * other is parked behind that row (Postgres reports it waiting on a lock) or
 * done. Either way the other read the round before the first committed.
 *
 * The games row's own evaluation had the same hole the other way round
 * (EG-548): written by a targeted update, but an ordinary column of `Game`,
 * so any command that read the game before the last ply's evaluation
 * committed merged the evaluation it had read back over it -- the update
 * leaves the version alone, so nothing refused the merge.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GameRoundStaleWriteRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var positionEvaluations: PositionEvaluationRepository

    @Autowired private lateinit var recordings: GameRecordingRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userService = mock(UserService::class.java)
    private val self = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private lateinit var gameService: GameService
    private lateinit var analysis: AnalysisService
    private lateinit var recording: RecordingService
    private lateinit var annulment: RoundAnnulmentService
    private lateinit var ann: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        ann = users.save(User(email = "eg519-ann@example.com", nickname = "eg519ann", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "eg519-bob@example.com", nickname = "eg519bob", roles = listOf(UserRole.USER)))

        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(mock(StompGameShortDto::class.java))
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willAnswer { call ->
            val name = (call.arguments[0] as Authentication).name

            listOf(ann, bob).first { it.nickname == name }
        }

        // What a rated round settles for: ann, white, resigns to bob.
        given(
            ratingService.settle(
                nn(any(User::class.java)),
                nn(any(User::class.java)),
                nn(any(GameCategory::class.java)),
                anyDouble(),
                anyString(),
            ),
        ).willReturn(RatingService.Settlement(whiteDelta = -9, blackDelta = 9, whiteAfter = 1491, blackAfter = 1509))
        given(moneyService.settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), any()))
            .willReturn(SettlementSummary(stake = STAKE, rake = RAKE, settled = true))

        gameService =
            GameService(
                cacheManager = cacheManager,
                entityManager = entityManager,
                gameMapper = gameMapper,
                gameMoveMapper = mock(GameMoveMapper::class.java),
                gameRepository = games,
                gamePresenceService = mock(GamePresenceService::class.java),
                gameRoundRepository = rounds,
                lichessMapper = object : LichessMapper() {},
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
                moneyService = moneyService,
                maintenanceState = mock(MaintenanceStatePort::class.java),
                ratingService = ratingService,
                redisTemplate = redisTemplate,
                runningGamesService = mock(RunningGamesService::class.java),
                userService = userService,
                lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
                self = self,
                lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
                reputationPort = mock(ReputationPort::class.java),
                referralPort = mock(ReferralPort::class.java),
                trophyPort = mock(TrophyPort::class.java),
                tournamentPort = mock(TournamentPort::class.java),
                gameLimits = GameLimitsProperties(),
                antiCheat = AntiCheatProperties(),
            )

        // The save goes through the real one, as Spring's proxy would.
        given(self.saveGame(nn(any(Game::class.java)))).willAnswer { gameService.saveGame(it.arguments[0] as Game) }

        analysis =
            AnalysisService(
                cacheManager = cacheManager,
                client = mock(AnalysisEngineClient::class.java),
                gameMapper = gameMapper,
                gameRepository = games,
                positionEvaluationRepository = positionEvaluations,
                properties = AnalysisProperties(),
                roundRepository = rounds,
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                self = mock(AnalysisService::class.java),
            )
        recording =
            RecordingService(
                liveKitService = mock(LiveKitService::class.java),
                repo = recordings,
                gameRepository = games,
                roundRepository = rounds,
                s3Props = S3Properties(bucket = "recordings"),
                s3Presigner = mock(S3Presigner::class.java),
                recordingAccess = RecordingAccess(mock(RecordingReviewPort::class.java)),
                transactionManager = transactionManager,
            )
        annulment =
            RoundAnnulmentService(
                gameRepository = games,
                gameRoundRepository = rounds,
                cacheManager = cacheManager,
                gameService = mock(GameService::class.java),
            )
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        listOf("position_evaluations", "game_recording", "moves", "game_rounds").forEach {
            jdbc.update("delete from $it where game_id = ?", GAME)
        }
        jdbc.update("delete from games where id = ?", GAME)
        jdbc.update("delete from lobby where id = ?", GAME)

        users.deleteAll(listOf(ann, bob))
    }

    @Test
    fun `an evaluation that read the round before the game ended does not write the ending back out`() {
        liveBoard()

        val race = race(first = { resign(ann) }, rival = { evaluate() })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val round = roundOne()

        assertTheResignationStands(round)
        assertTheEvaluationStands(round)
    }

    @Test
    fun `a recording start that read the round before the game ended does not write the ending back out`() {
        liveBoard()

        val race = race(first = { resign(ann) }, rival = { recordingStarted() })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val round = roundOne()

        assertTheResignationStands(round)
        assertThat(round.recordingStartedAt).isEqualTo(STARTED_AT)
    }

    /**
     * The verdict takes the round out of the score while the rematch that
     * seats its row — one an older build wrote without seats — commits: the
     * seats are what credits the round to its winner once the colours swap.
     */
    @Test
    fun `an annulment that read the round before a rematch seated it does not unseat it`() {
        finishedBoard(seated = false)

        val race = race(first = { acceptRematch(bob) }, rival = { annulment.annulWonBy(CASE, GAME, 1, ann.nickname) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.getOrNull()).isEqualTo(true)

        val round = roundOne()

        assertThat(round.annulledByCaseId).isEqualTo(CASE)
        assertThat(round.whitePlayerId).isEqualTo(ann.id)
        assertThat(round.blackPlayerId).isEqualTo(bob.id)
        assertThat(round.whitePlayerNickname).isEqualTo(ann.nickname)
        assertThat(round.blackPlayerNickname).isEqualTo(bob.nickname)
    }

    @Test
    fun `the ending written from a round read before an evaluation and a recording start keeps both`() {
        liveBoard()

        val race =
            race(
                first = {
                    evaluate()
                    recordingStarted()
                },
                rival = { resign(ann) },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val round = roundOne()

        assertTheResignationStands(round)
        assertTheEvaluationStands(round)
        assertThat(round.recordingStartedAt).isEqualTo(STARTED_AT)
    }

    @Test
    fun `a rematch that read the round before a verdict took it out does not put it back`() {
        finishedBoard(seated = false)

        val race = race(first = { annulment.annulWonBy(CASE, GAME, 1, ann.nickname) }, rival = { acceptRematch(bob) })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.exceptionOrNull()).isNull()

        val round = roundOne()

        assertThat(round.annulledByCaseId).isEqualTo(CASE)
        assertThat(round.whitePlayerId).isEqualTo(ann.id)
        assertThat(round.blackPlayerId).isEqualTo(bob.id)
    }

    /**
     * Two verdicts on one round at once (two cases against the same player):
     * one takes it out, the other finds it taken. An overturn lifts only its
     * own case's mark.
     */
    @Test
    fun `a round is taken out once, by the verdict that got there first, and put back only by that case`() {
        finishedBoard(seated = true)

        val race =
            race(
                first = { annulment.annulWonBy(CASE, GAME, 1, ann.nickname) },
                rival = { annulment.annulWonBy(OTHER_CASE, GAME, 1, ann.nickname) },
            )

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.getOrNull()).isEqualTo(false)
        assertThat(roundOne().annulledByCaseId).isEqualTo(CASE)

        // Again, one after the other: still the first case's.
        assertThat(inTransaction { annulment.annulWonBy(OTHER_CASE, GAME, 1, ann.nickname) }).isFalse()
        assertThat(roundOne().annulledByCaseId).isEqualTo(CASE)

        // The other case's overturn has nothing to lift; the first's lifts it.
        assertThat(inTransaction { annulment.restoreAnnulledBy(OTHER_CASE) }).isEmpty()
        assertThat(roundOne().annulledByCaseId).isEqualTo(CASE)
        assertThat(inTransaction { annulment.restoreAnnulledBy(CASE) }).containsExactly(GameRoundId(GAME, 1))
        assertThat(roundOne().annulledByCaseId).isNull()
    }

    @Test
    fun `a move that read the game before the last ply's evaluation committed leaves that evaluation on the games row`() {
        liveBoard()
        plies()

        val race = race(first = { evaluate() }, rival = { move(ann, from = "g1", to = "f3", number = 3) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val game = games.findById(GAME).get()

        assertThat(game.sans).isEqualTo("e4 e5 Nf3")
        assertTheEvaluationStands(game)
    }

    @Test
    fun `a resignation that read the game before the last ply's evaluation committed leaves that evaluation on the games row`() {
        liveBoard()

        val race = race(first = { evaluate() }, rival = { resign(ann) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val game = games.findById(GAME).get()

        assertThat(game.status).isEqualTo(GameStatus.RESIGN)
        assertTheEvaluationStands(game)
    }

    @Test
    fun `a rematch opens its round with no evaluation on the games row`() {
        finishedBoard(seated = true)
        evaluated()

        inTransaction { acceptRematch(bob) }

        val game = games.findById(GAME).get()

        assertThat(game.currentRoundNumber).isEqualTo(2)
        assertThat(listOf(game.evaluationCp, game.evaluationMate, game.evaluationDepth, game.evaluationBestMove, game.evaluationEngine))
            .containsOnlyNulls()
    }

    /**
     * Why GameRound carries no version of its own (EG-519). The game's own
     * writes of a round all go with a merge of its games row, and a round is
     * never read without its game: [GameRound.game] is an eager many-to-one,
     * so a transaction that read a round holds the game as of that same read.
     * A command over a round that another write of the game has changed since
     * — a draw offer, here — is refused as stale by the games row's version,
     * and writes nothing, the round included. Made lazy, the game would be read
     * fresh after the round, and the stale round written back whole.
     */
    @Test
    fun `a resignation over a round read before a draw offer committed is refused as stale, and writes nothing`() {
        liveBoard()

        assertTheResignationIsRefusedAsStale()
    }

    /**
     * Ann resigns through `processInteraction`, as the STOMP handler calls it,
     * in a transaction that read round 1 before bob's draw offer committed —
     * as a round read early in the command's transaction would be.
     */
    private fun assertTheResignationIsRefusedAsStale() {
        given(
            self.persistInteraction(
                nn(any(Authentication::class.java)),
                anyString(),
                nn(any(StompGameInteractionDto::class.java)),
            ),
        ).willAnswer { call ->
            inTransaction {
                rounds.findByGameIdAndNumber(GAME, 1)

                inTransaction(TransactionDefinition.PROPAGATION_REQUIRES_NEW) {
                    command(bob, StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.DRAW))
                }

                gameService.persistInteraction(
                    call.arguments[0] as Authentication,
                    call.arguments[1] as String,
                    call.arguments[2] as StompGameInteractionDto,
                )
            }
        }

        given(self.getGame(GAME)).willReturn(
            StompGameDto(id = GAME, fen = AFTER_E5, halfMoves = 2, currentRoundNumber = 1),
        )

        assertThatThrownBy {
            gameService.processInteraction(
                authOf(ann),
                GAME,
                StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN),
            )
        }.isInstanceOf(GameException::class.java)
            .extracting { (it as GameException).code }
            .isEqualTo(StompErrorCode.GAME_STATE_STALE)

        // Bob's offer stands, on the board and on its round.
        val round = roundOne()
        val game = games.findById(GAME).get()

        assertThat(game.status).isEqualTo(GameStatus.OFFER_DRAW)
        assertThat(round.status).isEqualTo(GameStatus.OFFER_DRAW)
        assertThat(round.winnerSide).isNull()
        assertThat(round.whiteRatingDelta).isNull()
    }

    private fun assertTheResignationStands(round: GameRound) {
        assertThat(round.status).isEqualTo(GameStatus.RESIGN)
        assertThat(round.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(round.conclusionReason).isEqualTo(GameConclusionReason.RESIGNATION)
        assertThat(round.concludedBy).isEqualTo(ann.nickname)
        assertThat(round.endedAt).isNotNull()
        assertThat(round.stakeAmount).isEqualByComparingTo(STAKE)
        assertThat(round.rakeAmount).isEqualByComparingTo(RAKE)
        assertThat(round.settled).isTrue()
        assertThat(round.settledAt).isNotNull()
        assertThat(round.whiteRatingDelta).isEqualTo(-9)
        assertThat(round.blackRatingDelta).isEqualTo(9)
        assertThat(round.whiteRatingAfter).isEqualTo(1491)
        assertThat(round.blackRatingAfter).isEqualTo(1509)
        assertThat(round.whitePlayerId).isEqualTo(ann.id)
        assertThat(round.blackPlayerId).isEqualTo(bob.id)
    }

    private fun assertTheEvaluationStands(round: GameRound) {
        assertThat(round.evaluationCp).isEqualTo(EVALUATION.cp)
        assertThat(round.evaluationDepth).isEqualTo(EVALUATION.depth)
        assertThat(round.evaluationBestMove).isEqualTo(EVALUATION.bestMove)
        assertThat(round.evaluationEngine).isEqualTo(EVALUATION.engine)
    }

    private fun assertTheEvaluationStands(game: Game) {
        assertThat(game.evaluationCp).isEqualTo(EVALUATION.cp)
        assertThat(game.evaluationDepth).isEqualTo(EVALUATION.depth)
        assertThat(game.evaluationBestMove).isEqualTo(EVALUATION.bestMove)
        assertThat(game.evaluationEngine).isEqualTo(EVALUATION.engine)
    }

    private fun roundOne(): GameRound = rounds.findByGameIdAndNumber(GAME, 1)!!

    private fun resign(by: User) = command(by, StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN))

    private fun acceptRematch(by: User) =
        command(by, StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REMATCH))

    /** A move [from] [to], ply [number], from [by], through the move's real transaction body. */
    private fun move(
        by: User,
        from: String,
        to: String,
        number: Int,
    ) = gameService.persistMove(
        authOf(by),
        GAME,
        StompGameMoveDto(
            fromSquare = from,
            toSquare = to,
            uci = from + to,
            time = System.currentTimeMillis(),
            number = number,
            roundNumber = 1,
        ),
    )

    /** [interaction] from [by], through the command's real transaction body. */
    private fun command(
        by: User,
        interaction: StompGameInteractionDto,
    ) = gameService.persistInteraction(authOf(by), GAME, interaction)

    private fun authOf(user: User): Authentication = UsernamePasswordAuthenticationToken(user.nickname, null, emptyList())

    /** The engine's answer for the position after 1…e5, as the evaluation listener stores it. */
    private fun evaluate() =
        analysis.storeEvaluation(
            EvaluatePositionEvent(GAME, roundNumber = 1, moveNumber = 2, fen = AFTER_E5, variant = GameVariant.CLASSIC),
            EVALUATION,
        )

    /** LiveKit's egress_started webhook for round 1's recording. */
    private fun recordingStarted() =
        recording.markStarted(
            LivekitEgress.EgressInfo
                .newBuilder()
                .setEgressId(EGRESS)
                .setRoomName(GAME)
                .setStartedAt(STARTED_AT.epochSecond * 1_000_000_000 + STARTED_AT.nano)
                .build(),
        )

    /**
     * Round 1 of a staked board, ann white and bob black, two plies in and
     * white to move — the round's row as the last move's save left it — with
     * its recording requested.
     */
    private fun liveBoard(bet: BigDecimal = STAKE) =
        inTransaction {
            val game =
                Game(
                    id = GAME,
                    lobby = board(bet),
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = GameStatus.PROGRESS,
                    currentSide = GameSide.WHITE,
                    whitePlayerNickname = ann.nickname,
                    blackPlayerNickname = bob.nickname,
                    fen = AFTER_E5,
                    sans = "e4 e5",
                    halfMoves = 2,
                    fullMoves = 2,
                )

            entityManager.persist(game)
            entityManager.persist(
                GameRound(game = game, number = 1, status = GameStatus.PROGRESS, fen = AFTER_E5, sans = "e4 e5").also {
                    it.halfMoves = 2
                    it.fullMoves = 2
                    it.currentSide = GameSide.WHITE
                    seat(it)
                },
            )
            entityManager.persist(
                GameRecording(
                    id = "$GAME:1",
                    gameId = GAME,
                    roundNumber = 1,
                    status = RecordingStatus.STARTING,
                    egressId = EGRESS,
                ),
            )
        }

    /**
     * Round 1 of a free board, won by ann as white when bob resigned, and ann
     * offering the next. With [seated] false the round's row has no seats: one
     * a build before EG-501 wrote, which the rematch seats before it swaps.
     */
    private fun finishedBoard(seated: Boolean) =
        inTransaction {
            val game =
                Game(
                    id = GAME,
                    lobby = board(BigDecimal.ZERO),
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = GameStatus.RESIGN,
                    winnerSide = GameSide.WHITE,
                    conclusionReason = GameConclusionReason.RESIGNATION,
                    concludedBy = bob.nickname,
                    whitePlayerNickname = ann.nickname,
                    blackPlayerNickname = bob.nickname,
                    whitePlayerScore = 1,
                    offerNickname = ann.nickname,
                    rematchOffered = true,
                )

            entityManager.persist(game)
            entityManager.persist(
                GameRound(game = game, number = 1, status = GameStatus.RESIGN).also {
                    it.winnerSide = GameSide.WHITE
                    it.conclusionReason = GameConclusionReason.RESIGNATION
                    it.concludedBy = bob.nickname
                    it.endedAt = Instant.now()

                    if (seated) seat(it)
                },
            )
        }

    /** The two plies' own rows under [liveBoard], which a move replays the board from (EG-542). */
    private fun plies() =
        inTransaction {
            val game = entityManager.find(Game::class.java, GAME)

            listOf(Triple("e2", "e4", 'P'), Triple("e7", "e5", 'p')).forEachIndexed { index, (from, to, piece) ->
                entityManager.persist(
                    GameMove(
                        gameId = GAME,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = piece,
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = System.currentTimeMillis() - 10_000 + index * 5_000L,
                        whitePlayerTime = 600_000,
                        blackPlayerTime = 600_000,
                    ),
                )
            }
        }

    /** The last ply's evaluation on the games row, as the analysis listener lands it. */
    private fun evaluated() =
        inTransaction {
            games.updateEvaluation(GAME, 1, EVALUATION.cp, EVALUATION.mate, EVALUATION.depth, EVALUATION.bestMove, EVALUATION.engine)
        }

    private fun seat(round: GameRound) {
        round.whitePlayerId = ann.id
        round.blackPlayerId = bob.id
        round.whitePlayerNickname = ann.nickname
        round.blackPlayerNickname = bob.nickname
    }

    /** The board ann posted and bob took, ann seated white. */
    private fun board(bet: BigDecimal): LobbyGame =
        LobbyGame(
            id = GAME,
            bet = bet,
            timeLimit = GameTimeLimit.UNLIMITED,
            time = 600_000,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.WHITE,
            whitePlayer = ann,
            blackPlayer = bob,
            creatorNickname = ann.nickname,
            creator = ann,
            type = GameType.PUBLIC,
        ).also { entityManager.persist(it) }

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * — the round's row written and held — but not committed, [rival] in
     * another. The first commits once the rival is done or parked on a lock:
     * bounded, so a rival that does neither cannot hang the suite.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Race {
        val firstWorked = CountDownLatch(1)
        val rivalDone = AtomicBoolean(false)

        val firstOutcome =
            executor.submit<Any?> {
                inTransaction {
                    first().also {
                        // Whatever the first side still holds in memory goes
                        // to the row now, so the row is locked while it waits.
                        entityManager.flush()
                        firstWorked.countDown()
                        holdUntil { rivalDone.get() || someoneWaitsOnALock() }
                    }
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first side did its work").isTrue()

        val rivalOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { rival() }
                } finally {
                    rivalDone.set(true)
                }
            }

        return Race(
            first = outcome { firstOutcome.get(20, TimeUnit.SECONDS) },
            rival = outcome { rivalOutcome.get(20, TimeUnit.SECONDS) },
        )
    }

    private fun holdUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (condition()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(
        propagation: Int = TransactionDefinition.PROPAGATION_REQUIRED,
        block: () -> T,
    ): T =
        TransactionTemplate(transactionManager)
            .apply { propagationBehavior = propagation }
            .execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "eg519g"
        const val EGRESS = "EG_eg519"
        const val CASE = 7L
        const val OTHER_CASE = 8L
        const val AFTER_E5 = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2"
        val STAKE = BigDecimal("2.00")
        val RAKE = BigDecimal("0.20")
        val STARTED_AT: Instant = Instant.parse("2026-10-09T10:15:30.123456Z")
        val EVALUATION = AnalyzePositionResponse(cp = 31, depth = 18, bestMove = "g1f3", engine = "fairy-stockfish")
    }
}
