package com.playchess2earn.chess.player

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The read-model recompute, run against the engine that has to execute it.
 *
 * Native SQL with a `UNION ALL`, aggregate `FILTER`s, an ordered `array_agg`, a
 * `string_agg` and an upsert — nothing an in-memory database would agree with
 * Postgres about, and the numbers on a public money column.
 *
 * The property everything else rests on is idempotence: `GameConcludedEvent` is
 * re-published on every terminal save, so a refresh that ran twice has to give
 * the same answer as one that ran once.
 */
class PlayerStatsWriteRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var writeRepository: PlayerStatsWriteRepository

    @Autowired private lateinit var readRepository: PlayerStatsReadRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val finished = GameStatus.FINISHED.map { it.name }
    private val noon: Instant = Instant.parse("2026-08-23T12:00:00Z")

    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(catalogUser("zugzwang_zoe"))
        rook = users.save(catalogUser("rook_lift"))
    }

    @Test
    fun `the winner banks the stake less the rake and the loser is down theirs`() {
        money("g1", winner = GameSide.WHITE, stake = "100", rake = "5")

        writeRepository.refreshForGame("g1", finished)

        assertThat(statsOf(zoe).totalWon).isEqualByComparingTo("95")
        assertThat(statsOf(rook).totalWon).isEqualByComparingTo("-100")
    }

    @Test
    fun `a reckoned game counts even though the ledger has not moved`() {
        // The fixture leaves settled = false, which is what every deployment
        // looks like while money.enforce is off. Gating on it would zero the
        // whole column.
        money("g1", winner = GameSide.WHITE, stake = "100", rake = "5", settled = false)

        writeRepository.refreshForGame("g1", finished)

        assertThat(statsOf(zoe).totalWon).isEqualByComparingTo("95")
    }

    @Test
    fun `a draw moves no money but is still a game played by both`() {
        money("g1", winner = null, stake = "40", rake = "0")

        writeRepository.refreshForGame("g1", finished)

        assertThat(statsOf(zoe)).satisfies({
            assertThat(it.totalWon).isEqualByComparingTo("0")
            assertThat(it.games).isEqualTo(1)
            assertThat(it.draws).isEqualTo(1)
            assertThat(it.wins).isZero()
            assertThat(it.losses).isZero()
        })
    }

    @Test
    fun `win rate rounds the way the row used to compute it`() {
        // 2 of 3 → (2*100 + 3/2)/3 = 67, matching the integer arithmetic the DTO
        // did in Kotlin before the source moved.
        money("g1", winner = GameSide.WHITE, stake = "10", rake = "0")
        money("g2", winner = GameSide.WHITE, stake = "10", rake = "0")
        money("g3", winner = GameSide.BLACK, stake = "10", rake = "0")

        writeRepository.refreshAll(finished)

        assertThat(statsOf(zoe).winPct).isEqualTo(67)
        assertThat(statsOf(rook).winPct).isEqualTo(33)
    }

    @Test
    fun `average stake ignores casual games and is null when nothing was ever staked`() {
        money("g1", winner = GameSide.WHITE, stake = "100", rake = "0", bet = "100")
        money("g2", winner = GameSide.WHITE, stake = "50", rake = "0", bet = "50")
        // Casual: no bet, no stake. It is a game played, not a stake.
        entityManager.board("g3", white = zoe, black = rook, winner = GameSide.WHITE, settledAt = Date.from(noon))

        writeRepository.refreshAll(finished)

        assertThat(statsOf(zoe)).satisfies({
            assertThat(it.avgStake).isEqualByComparingTo("75")
            assertThat(it.games).isEqualTo(3)
        })

        val never = users.save(catalogUser("never_staked"))

        entityManager.board("g4", white = never, black = rook, winner = GameSide.WHITE, settledAt = Date.from(noon))
        writeRepository.refreshAll(finished)

        assertThat(statsOf(never).avgStake).isNull()
    }

    @Test
    fun `form is the last five results oldest-first and the trend is the newest rated one`() {
        listOf(
            "g1" to GameSide.WHITE,
            "g2" to GameSide.BLACK,
            "g3" to null,
            "g4" to GameSide.WHITE,
            "g5" to GameSide.WHITE,
            "g6" to GameSide.BLACK,
        ).forEachIndexed { index, (id, winner) ->
            entityManager.board(
                id,
                white = zoe,
                black = rook,
                winner = winner,
                settledAt = Date.from(noon.plusSeconds(60L * index)),
                whiteRatingDelta = if (index == 5) 12 else index,
            )
        }

        writeRepository.refreshAll(finished)

        // Six games played, five kept, oldest→newest: L D W W L.
        assertThat(statsOf(zoe).lastForm).isEqualTo("LDWWL")
        assertThat(statsOf(zoe).lastTrend).isEqualTo(12)
    }

    @Test
    fun `an unrated history leaves the trend at zero rather than absent`() {
        entityManager.board("g1", white = zoe, black = rook, winner = GameSide.WHITE, settledAt = Date.from(noon))

        writeRepository.refreshAll(finished)

        assertThat(statsOf(zoe).lastTrend).isZero()
    }

    @Test
    fun `refreshing the same game twice changes nothing`() {
        money("g1", winner = GameSide.WHITE, stake = "100", rake = "5")

        writeRepository.refreshForGame("g1", finished)
        val once = statsOf(zoe)

        // A rematch round re-saves the concluded game, so the event arrives again.
        writeRepository.refreshForGame("g1", finished)
        val twice = statsOf(zoe)

        assertThat(twice.games).isEqualTo(once.games)
        assertThat(twice.totalWon).isEqualByComparingTo(once.totalWon)
        assertThat(twice.wins).isEqualTo(once.wins)
    }

    @Test
    fun `a per-game refresh agrees with a full rebuild`() {
        money("g1", winner = GameSide.WHITE, stake = "100", rake = "5")
        money("g2", winner = GameSide.BLACK, stake = "60", rake = "3")

        writeRepository.refreshForGame("g1", finished)
        writeRepository.refreshForGame("g2", finished)
        val incremental = statsOf(zoe)

        writeRepository.refreshAll(finished)
        val rebuilt = statsOf(zoe)

        assertThat(incremental.totalWon).isEqualByComparingTo(rebuilt.totalWon)
        assertThat(incremental.games).isEqualTo(rebuilt.games)
        assertThat(incremental.lastForm).isEqualTo(rebuilt.lastForm)
    }

    @Test
    fun `a player with no finished games has no row at all`() {
        val fresh = users.save(catalogUser("just_signed_up"))

        writeRepository.refreshAll(finished)

        assertThat(readRepository.findByUserIdIn(listOf(fresh.id!!))).isEmpty()
    }

    @Test
    fun `an in-progress game is not history yet`() {
        entityManager.board("g1", white = zoe, black = rook, status = GameStatus.PROGRESS, bet = BigDecimal("50"))

        writeRepository.refreshAll(finished)

        assertThat(readRepository.findByUserIdIn(listOf(zoe.id!!))).isEmpty()
    }

    // ---------------------------------------------------------------- fixtures

    @Suppress("LongParameterList")
    private fun money(
        gameId: String,
        winner: GameSide?,
        stake: String,
        rake: String,
        bet: String = stake,
        settled: Boolean = false,
    ) = entityManager.board(
        gameId,
        white = zoe,
        black = rook,
        bet = BigDecimal(bet),
        winner = winner,
        stake = BigDecimal(stake),
        rake = BigDecimal(rake),
        settled = settled,
        settledAt = Date.from(noon),
    )

    private fun statsOf(user: User): PlayerStats {
        entityManager.clear()

        return readRepository.findByUserIdIn(listOf(user.id!!)).single()
    }
}
