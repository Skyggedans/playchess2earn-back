package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.crypto.CryptoAddress
import com.playchess2earn.chess.crypto.CryptoDeposit
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import com.playchess2earn.chess.crypto.CryptoWithdrawal
import com.playchess2earn.chess.fairplay.FairPlayReportRepository
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameRoundId
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.referral.Referral
import com.playchess2earn.chess.session.AuthSession
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.util.Date
import java.util.UUID

/**
 * Every native query the collusion work added, run against the engine that will
 * serve it.
 *
 * These queries are the one part of the feature that no other test can reach.
 * The rest of the suite mocks its repositories, so not a single line of this SQL
 * is executed anywhere else — and it is not simple SQL: `least`/`greatest` as
 * grouping keys, `count(*) FILTER (...)`, a `UNION ALL` subselect, an untyped
 * `NULL AS network` in a projection, `IN (:ids)` over strings, and interface
 * projections that have to map Postgres `bigint` onto Kotlin `Int`.
 *
 * The bug class is exactly the one described on [PostgresRepositoryTest]: a
 * mocked repository validates nothing, an in-memory database accepts things
 * Postgres rejects, and the failure surfaces in a scheduled job hours after
 * deploy. So the assertions here are deliberately shallow — the *values* are
 * covered by the unit tests. What is being proved is that the statement parses,
 * binds, executes and maps.
 *
 * The schema comes from Hibernate, which is also what maintains it in
 * production (`ddl-auto: update`), so a column name that drifted from the
 * entity fails here too.
 */
class CollusionSqlTest : PostgresRepositoryTest() {
    @Autowired private lateinit var rounds: CollusionRoundRepository

    @Autowired private lateinit var pairs: CollusionPairRepository

    @Autowired private lateinit var sources: AccountLinkSourceRepository

    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var reports: FairPlayReportRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val terminal = listOf("MATE", "RESIGN", "DRAW", "TIMEOUT")

    private val since: Instant = Instant.parse("2026-08-01T00:00:00Z")
    private val played: Instant = Instant.parse("2026-08-10T12:00:00Z")

    private lateinit var alice: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        alice = users.save(user("alice"))
        bob = users.save(user("bob"))
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private fun board(
        gameId: String,
        white: User,
        black: User,
        bet: BigDecimal = BigDecimal.TEN,
        type: GameType = GameType.PUBLIC,
        rounds: Int = 1,
        status: GameStatus = GameStatus.RESIGN,
        winner: GameSide? = GameSide.BLACK,
        cp: Int? = 500,
        concludedBy: String? = white.nickname,
    ): Game {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = bet,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = white.nickname,
                type = type,
                creator = white,
            )

        entityManager.persist(lobby)

        val game =
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                winnerSide = winner,
                currentRoundNumber = rounds,
                concludedBy = concludedBy,
            )

        entityManager.persist(game)

        (1..rounds).forEach { number ->
            entityManager.persist(
                GameRound(
                    gameId = gameId,
                    number = number,
                    game = game,
                    fen = "8/8/8/8/8/8/8/8 w - - 0 1",
                    halfMoves = 40,
                    status = status,
                    winnerSide = winner,
                    evaluationCp = cp,
                    endedAt = played,
                    concludedBy = concludedBy,
                ),
            )
        }

        entityManager.flush()

        return game
    }

    private fun flush() {
        entityManager.flush()
        entityManager.clear()
    }

    /** Round [number] of [gameId] as a rematch that swapped the colours left it (EG-501). */
    private fun reseat(
        gameId: String,
        number: Int,
        white: User,
        black: User,
    ) {
        val round = entityManager.find(GameRound::class.java, GameRoundId(gameId, number))

        round.whitePlayerId = white.id
        round.blackPlayerId = black.id
        round.whitePlayerNickname = white.nickname
        round.blackPlayerNickname = black.nickname

        entityManager.flush()
    }

    // ------------------------------------------------- CollusionRoundRepository

    @Test
    fun `concluded rounds join across game_rounds, games and lobby`() {
        board("g1", alice, bob)
        flush()

        val found =
            rounds.findConcludedRounds(
                statuses = terminal,
                since = since,
                minBet = BigDecimal.ZERO,
                limit = 100,
            )

        assertThat(found).hasSize(1)

        val row = found.single()

        // Every accessor, because an interface projection fails per-column: a
        // name that does not match the alias throws only when it is read.
        assertThat(row.getGameId()).isEqualTo("g1")
        assertThat(row.getRoundNumber()).isEqualTo(1)
        assertThat(row.getStatus()).isEqualTo("RESIGN")
        assertThat(row.getFen()).startsWith("8/8/8/8")
        assertThat(row.getEvaluationCp()).isEqualTo(500)
        assertThat(row.getEvaluationMate()).isNull()
        assertThat(row.getWinnerSide()).isEqualTo("BLACK")
        assertThat(row.getHalfMoves()).isEqualTo(40)
        assertThat(row.getConcludedBy()).isEqualTo("alice")
        assertThat(row.getWhiteNickname()).isEqualTo("alice")
        assertThat(row.getBlackNickname()).isEqualTo("bob")
        assertThat(row.getWhitePlayerId()).isEqualTo(alice.id)
        assertThat(row.getBlackPlayerId()).isEqualTo(bob.id)
        assertThat(row.getBet()).isEqualByComparingTo(BigDecimal.TEN)
    }

    @Test
    fun `a concluded round is read with the seats it was played in`() {
        board("g1", alice, bob, rounds = 2, concludedBy = "bob")
        reseat("g1", 2, white = bob, black = alice)
        flush()

        val round2 = rounds.findConcludedRounds(terminal, since, BigDecimal.ZERO, 100).single { it.getRoundNumber() == 2 }

        assertThat(round2.getWhiteNickname()).isEqualTo("bob")
        assertThat(round2.getBlackNickname()).isEqualTo("alice")
        assertThat(round2.getWhitePlayerId()).isEqualTo(bob.id)
        assertThat(round2.getBlackPlayerId()).isEqualTo(alice.id)
    }

    @Test
    fun `a casual game is excluded by the stake filter`() {
        board("g1", alice, bob, bet = BigDecimal.ZERO)
        flush()

        assertThat(rounds.findConcludedRounds(terminal, since, BigDecimal.ZERO, 100)).isEmpty()
    }

    // -------------------------------------------------- CollusionPairRepository

    @Test
    fun `pair enumeration groups on least and greatest, and counts boards`() {
        // Two lobby rows, and the seats swap between them — the whole reason the
        // grouping key is least/greatest rather than the colour columns.
        board("g1", alice, bob, rounds = 3)
        board("g2", bob, alice, rounds = 2, winner = GameSide.WHITE)
        flush()

        val found = pairs.findPairs(terminal, since, minBoards = 1, limit = 100)

        assertThat(found).hasSize(1)

        val pair = found.single()

        assertThat(pair.getLowId()).isEqualTo(minOf(alice.id!!, bob.id!!))
        assertThat(pair.getHighId()).isEqualTo(maxOf(alice.id!!, bob.id!!))
        assertThat(pair.getBoards()).isEqualTo(5)
        assertThat(pair.getDistinctGames()).isEqualTo(2)
        assertThat(pair.getChallengeBoards()).isZero()
        assertThat(pair.getDecisiveBoards()).isEqualTo(5)
        assertThat(pair.getDraws()).isZero()
        assertThat(pair.getStakeSum()).isEqualByComparingTo(BigDecimal("50"))

        // Black won three on g1 (that is bob) and White won two on g2 (also bob),
        // so all five went to the same person whichever seat they were in.
        val bobIsLow = bob.id!! < alice.id!!

        assertThat(pair.getLowWins()).isEqualTo(if (bobIsLow) 5 else 0)
    }

    @Test
    fun `a win goes to whoever sat on the winning side in that round`() {
        // White won both rounds of one match, but the rematch swapped the
        // colours: round 1 is alice's, round 2 is bob's.
        board("g1", alice, bob, rounds = 2, winner = GameSide.WHITE)
        reseat("g1", 2, white = bob, black = alice)
        flush()

        assertThat(pairs.findPairs(terminal, since, 1, 100).single().getLowWins()).isEqualTo(1)
    }

    @Test
    fun `the minBoards HAVING clause is applied`() {
        board("g1", alice, bob, rounds = 2)
        flush()

        assertThat(pairs.findPairs(terminal, since, minBoards = 3, limit = 100)).isEmpty()
        assertThat(pairs.findPairs(terminal, since, minBoards = 2, limit = 100)).hasSize(1)
    }

    @Test
    fun `a challenge board is counted separately`() {
        board("g1", alice, bob, type = GameType.CHALLENGE)
        flush()

        assertThat(pairs.findPairs(terminal, since, 1, 100).single().getChallengeBoards()).isEqualTo(1)
    }

    @Test
    fun `a draw counts as a board but not as a decisive one`() {
        board("g1", alice, bob, status = GameStatus.DRAW, winner = null, concludedBy = "bob")
        flush()

        val pair = pairs.findPairs(terminal, since, 1, 100).single()

        assertThat(pair.getBoards()).isEqualTo(1)
        assertThat(pair.getDraws()).isEqualTo(1)
        assertThat(pair.getDecisiveBoards()).isZero()
    }

    @Test
    fun `the UNION ALL subselect counts both seats`() {
        val carol = users.save(user("carol"))

        board("g1", alice, bob, rounds = 2)
        board("g2", alice, carol)
        flush()

        val counts = pairs.findStakedBoardCounts(terminal, since).associate { it.getUserId() to it.getBoards() }

        assertThat(counts[alice.id]).isEqualTo(3)
        assertThat(counts[bob.id]).isEqualTo(2)
        assertThat(counts[carol.id]).isEqualTo(1)
    }

    @Test
    fun `pair boards are found from either seat`() {
        board("g1", alice, bob)
        board("g2", bob, alice)
        flush()

        val boards = pairs.findPairBoards(alice.id!!, bob.id!!, terminal, since)

        assertThat(boards).hasSize(2)
        assertThat(boards.map { it.getGameId() }).containsExactlyInAnyOrder("g1", "g2")
        assertThat(boards.first().getRoundNumber()).isEqualTo(1)
        assertThat(boards.map { it.getWinnerSide() }).allMatch { it == "BLACK" }

        // Symmetric: the argument order must not matter.
        assertThat(pairs.findPairBoards(bob.id!!, alice.id!!, terminal, since)).hasSize(2)
    }

    @Test
    fun `a pair board carries the seats of its own round`() {
        board("g1", alice, bob, rounds = 2)
        reseat("g1", 2, white = bob, black = alice)
        flush()

        val round2 = pairs.findPairBoards(alice.id!!, bob.id!!, terminal, since).single { it.getRoundNumber() == 2 }

        assertThat(round2.getWhitePlayerId()).isEqualTo(bob.id)
        assertThat(round2.getBlackPlayerId()).isEqualTo(alice.id)
    }

    @Test
    fun `net flow sums the settled game rows for an id list`() {
        board("g1", alice, bob)
        flush()

        entityManager.persist(transaction(alice, BalanceTxType.GAME_LOSS, BigDecimal("-10"), "g1"))
        entityManager.persist(transaction(bob, BalanceTxType.GAME_WIN, BigDecimal("9"), "g1"))
        // Must not be counted: the stake reservation is not a settlement.
        entityManager.persist(transaction(alice, BalanceTxType.GAME_RESERVE, BigDecimal("-10"), "g1"))
        flush()

        val net = pairs.findNetFlow(listOf("g1")).associate { it.getUserId() to it.getNet() }

        assertThat(net[alice.id]).isEqualByComparingTo(BigDecimal("-10"))
        assertThat(net[bob.id]).isEqualByComparingTo(BigDecimal("9"))
    }

    @Test
    fun `net flow is empty rather than failing when no game rows exist`() {
        // The shipped state: `money.enforce=false` means the ledger holds no game
        // rows at all, so this returns nothing and the money signal stays null.
        board("g1", alice, bob)
        flush()

        assertThat(pairs.findNetFlow(listOf("g1"))).isEmpty()
    }

    private fun transaction(
        user: User,
        type: BalanceTxType,
        amount: BigDecimal,
        gameId: String,
    ) = BalanceTransaction(
        user = user,
        type = type,
        amount = amount,
        balanceAfter = BigDecimal.ZERO,
        referenceType = "LobbyGame",
        referenceId = gameId,
    )

    // ------------------------------------------------ AccountLinkSourceRepository

    @Test
    fun `withdrawal destinations are read with their network`() {
        entityManager.persist(
            CryptoWithdrawal(
                user = alice,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xAbC",
                amount = BigDecimal.ONE,
                amountUsd = BigDecimal.ONE,
                feeUsd = BigDecimal.ZERO,
                totalChargeUsd = BigDecimal.ONE,
                netAmount = BigDecimal.ONE,
            ),
        )
        flush()

        val row = sources.findWithdrawalDestinations().single()

        assertThat(row.getUserId()).isEqualTo(alice.id)
        assertThat(row.getNetwork()).isEqualTo("ETH")
        assertThat(row.getRawValue()).isEqualTo("0xAbC")
    }

    @Test
    fun `session addresses map an untyped NULL onto the network column`() {
        // THE query worth running here. A bare `NULL AS network` is `unknown` to
        // Postgres, and how that resolves through an interface projection is not
        // something a mock or an in-memory database can tell us.
        entityManager.persist(session(alice, ip = "203.0.113.7", userAgent = "Firefox"))
        flush()

        val row = sources.findSessionAddresses().single()

        assertThat(row.getUserId()).isEqualTo(alice.id)
        assertThat(row.getNetwork()).isNull()
        assertThat(row.getRawValue()).isEqualTo("203.0.113.7")
    }

    @Test
    fun `session fingerprints concatenate address and browser`() {
        entityManager.persist(session(alice, ip = "203.0.113.7", userAgent = "Firefox"))
        // No user agent — excluded from fingerprints, present in addresses.
        entityManager.persist(session(bob, ip = "203.0.113.8", userAgent = null))
        flush()

        val fingerprints = sources.findSessionFingerprints()

        assertThat(fingerprints).hasSize(1)
        assertThat(fingerprints.single().getRawValue()).isEqualTo("203.0.113.7|Firefox")
        assertThat(sources.findSessionAddresses()).hasSize(2)
    }

    @Test
    fun `a session with no address is skipped entirely`() {
        entityManager.persist(session(alice, ip = null, userAgent = "Firefox"))
        flush()

        assertThat(sources.findSessionAddresses()).isEmpty()
        assertThat(sources.findSessionFingerprints()).isEmpty()
    }

    @Test
    fun `deposit funding sources are read with their network`() {
        entityManager.persist(
            CryptoDeposit(
                user = alice,
                address = depositAddress(),
                network = CryptoNetwork.TRX,
                token = CryptoToken.USDT,
                txHash = "0xdeadbeef",
                logIndex = 0,
                fromAddress = "41c0ffee",
                amount = BigDecimal.ONE,
                amountUsd = BigDecimal.ONE,
            ),
        )
        flush()

        val row = sources.findDepositFundingSources().single()

        assertThat(row.getNetwork()).isEqualTo("TRX")
        assertThat(row.getRawValue()).isEqualTo("41c0ffee")
    }

    @Test
    fun `referral edges come back as two ids`() {
        entityManager.persist(Referral(referrer = alice, invitee = bob, code = "ABC123"))
        flush()

        val edge = sources.findReferralEdges().single()

        assertThat(edge.getReferrerId()).isEqualTo(alice.id)
        assertThat(edge.getInviteeId()).isEqualTo(bob.id)
    }

    private fun depositAddress(): CryptoAddress {
        val address =
            CryptoAddress(
                user = alice,
                network = CryptoNetwork.TRX,
                address = "TAlice",
                derivationIndex = 0,
                derivationPath = "m/44'/195'/0'/0/0",
            )

        entityManager.persist(address)

        return address
    }

    private fun session(
        user: User,
        ip: String?,
        userAgent: String?,
    ) = AuthSession(
        id = UUID.randomUUID(),
        userId = user.id!!,
        userAgent = userAgent,
        ipAddress = ip,
    )

    // ---------------------------------------------------- LobbyRepository

    @Test
    fun `the per-pair challenge count is symmetric`() {
        board("g1", alice, bob, type = GameType.CHALLENGE)
        board("g2", bob, alice, type = GameType.CHALLENGE)
        board("g3", alice, bob, bet = BigDecimal.ZERO, type = GameType.CHALLENGE)
        flush()

        val from = Date.from(since)

        // Counts lobby rows and ignores the casual one; symmetric in its arguments.
        assertThat(lobbies.countStakedPairGamesSince(alice.id!!, bob.id!!, from)).isEqualTo(2)
        assertThat(lobbies.countStakedPairGamesSince(bob.id!!, alice.id!!, from)).isEqualTo(2)
    }

    // ---------------------------------------------- FairPlayReportRepository

    @Test
    fun `the scoring sweep query runs and finds nothing without analyses`() {
        board("g1", alice, bob)
        flush()

        val found =
            reports.findRoundsNeedingScoring(
                variants = listOf("CLASSIC"),
                since = Date.from(since),
                minBet = BigDecimal.ZERO,
                modelVersion = 1,
                limit = 50,
            )

        assertThat(found).isEmpty()
    }
}
