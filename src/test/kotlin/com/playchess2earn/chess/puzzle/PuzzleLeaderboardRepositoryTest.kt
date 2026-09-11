package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The puzzle top-earners board, run against the engine that serves it.
 *
 * Two near-identical native queries build the board and the viewer's own row,
 * and until now nothing executed either: every other puzzle test mocks the
 * repository. Widening a `GROUP BY` in one of the two and not the other is
 * exactly the mistake only Postgres would report — H2 groups more leniently —
 * so the projection is pinned here, column by column, on both.
 */
class PuzzleLeaderboardRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var leaderboard: PuzzleLeaderboardRepository

    @Autowired private lateinit var sessions: PuzzleSessionRepository

    @Autowired private lateinit var players: PuzzleSessionPlayerRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var wim: User
    private lateinit var strong: User
    private lateinit var club: User

    @BeforeEach
    fun setUp() {
        // A verified title, an untitled player inside the FM band, and a club
        // player: the three cases the badge resolver distinguishes.
        wim = users.save(user("queens_gambit_irl", rating = 2176, title = "WIM"))
        strong = users.save(user("untitled_but_strong", rating = 2150))
        club = users.save(user("club_player", rating = 1500))
    }

    // ------------------------------------------------------------ the board

    @Test
    fun `a row carries the stored title and the headline rating`() {
        settled(wim, stake = "10", payout = "18", solved = 7)

        val row = leaderboard.findTopEarners(7, 5).single()

        assertThat(row.nickname).isEqualTo("queens_gambit_irl")
        assertThat(row.title).isEqualTo("WIM")
        assertThat(row.rating).isEqualTo(2176)
    }

    @Test
    fun `an untitled player's row has a null title and still carries the rating`() {
        settled(strong, stake = "10", payout = "18", solved = 7)

        val row = leaderboard.findTopEarners(7, 5).single()

        assertThat(row.title).isNull()
        assertThat(row.rating).isEqualTo(2150)
    }

    @Test
    fun `earnings and solves still aggregate across a player's sessions`() {
        settled(club, stake = "10", payout = "18", solved = 7)
        settled(club, stake = "5", payout = "0", solved = 2)

        val row = leaderboard.findTopEarners(7, 5).single()

        assertThat(row.userId).isEqualTo(club.id)
        assertThat(row.solved).isEqualTo(9)
        assertThat(row.earned).isEqualByComparingTo("3")
    }

    @Test
    fun `the board ranks by earnings, biggest first, and stops at the limit`() {
        settled(wim, stake = "10", payout = "18", solved = 7)
        settled(strong, stake = "10", payout = "40", solved = 9)
        settled(club, stake = "10", payout = "12", solved = 3)

        val rows = leaderboard.findTopEarners(7, 2)

        assertThat(rows)
            .extracting<String> { it.nickname }
            .containsExactly("untitled_but_strong", "queens_gambit_irl")
    }

    @Test
    fun `a session settled before the window has dropped off`() {
        settled(wim, stake = "10", payout = "18", solved = 7, settledAt = Instant.now().minusSeconds(8 * 24 * 3600))

        assertThat(leaderboard.findTopEarners(7, 5)).isEmpty()
    }

    @Test
    fun `a free session is not money and does not count`() {
        settled(wim, stake = "0", payout = "0", solved = 7)

        assertThat(leaderboard.findTopEarners(7, 5)).isEmpty()
    }

    // ---------------------------------------------------------- the own row

    @Test
    fun `the viewer's own row carries the same title and rating as the board`() {
        settled(wim, stake = "10", payout = "18", solved = 7)
        settled(strong, stake = "10", payout = "40", solved = 9)

        val own = leaderboard.findEarnerRow(7, wim.id!!)!!

        assertThat(own.nickname).isEqualTo("queens_gambit_irl")
        assertThat(own.title).isEqualTo("WIM")
        assertThat(own.rating).isEqualTo(2176)
        assertThat(own.earned).isEqualByComparingTo("8")
        assertThat(own.solved).isEqualTo(7)
    }

    @Test
    fun `a viewer with nothing settled this week has no row`() {
        assertThat(leaderboard.findEarnerRow(7, club.id!!)).isNull()
    }

    @Test
    fun `countAhead is the number of players who out-earned the viewer`() {
        settled(wim, stake = "10", payout = "18", solved = 7)
        settled(strong, stake = "10", payout = "40", solved = 9)
        settled(club, stake = "10", payout = "12", solved = 3)

        assertThat(leaderboard.countAhead(7, BigDecimal("8"))).isEqualTo(1)
    }

    // ------------------------------------------------------- refunds are neutral

    @Test
    fun `a refunded seat is not a loss and adds nothing to the viewer's week`() {
        settled(wim, stake = "10", payout = "18", solved = 7)
        settled(wim, stake = "5", payout = "0", solved = 0, outcome = PuzzlePlayerOutcome.REFUNDED)

        assertThat(leaderboard.sumEarned(7, wim.id!!)).isEqualByComparingTo("8")
        assertThat(leaderboard.findEarnerRow(7, wim.id!!)!!.earned).isEqualByComparingTo("8")
    }

    @Test
    fun `a player whose only settled seats are refunds is not an earner`() {
        settled(club, stake = "5", payout = "0", solved = 0, outcome = PuzzlePlayerOutcome.REFUNDED)
        settled(club, stake = "5", payout = "0", solved = 0, outcome = PuzzlePlayerOutcome.REFUNDED)

        assertThat(leaderboard.findTopEarners(7, 5)).isEmpty()
        assertThat(leaderboard.findEarnerRow(7, club.id!!)).isNull()
        assertThat(leaderboard.sumEarned(7, club.id!!)).isEqualByComparingTo("0")
    }

    @Test
    fun `winning your stake back is a real result, but not an earning`() {
        // A rake-free split: the seat counts, the money is a wash. It is the one
        // shape that reaches HAVING with a zero — a refund never gets that far.
        settled(club, stake = "5", payout = "5", solved = 1)

        assertThat(leaderboard.findTopEarners(7, 5)).isEmpty()
        assertThat(leaderboard.findEarnerRow(7, club.id!!)!!.earned).isEqualByComparingTo("0")
        assertThat(leaderboard.sumEarned(7, club.id!!)).isEqualByComparingTo("0")
    }

    @Test
    fun `a duel nobody solved refunds the stake as payout, and that is neutral too`() {
        settled(club, stake = "5", payout = "5", solved = 0, outcome = PuzzlePlayerOutcome.REFUNDED)

        assertThat(leaderboard.findTopEarners(7, 5)).isEmpty()
        assertThat(leaderboard.sumEarned(7, club.id!!)).isEqualByComparingTo("0")
    }

    @Test
    fun `a player who is down this week is off the board but still sees their own row`() {
        settled(wim, stake = "10", payout = "18", solved = 7)
        settled(strong, stake = "10", payout = "40", solved = 9)
        settled(club, stake = "5", payout = "0", solved = 1, outcome = PuzzlePlayerOutcome.LOST)

        assertThat(leaderboard.findTopEarners(7, 5))
            .extracting<String> { it.nickname }
            .containsExactly("untitled_but_strong", "queens_gambit_irl")

        val own = leaderboard.findEarnerRow(7, club.id!!)!!

        assertThat(own.earned).isEqualByComparingTo("-5")
        assertThat(leaderboard.countAhead(7, own.earned)).isEqualTo(2)
    }

    @Test
    fun `countAhead does not rank a refund above a loss`() {
        settled(wim, stake = "10", payout = "18", solved = 7)
        settled(strong, stake = "5", payout = "0", solved = 0, outcome = PuzzlePlayerOutcome.REFUNDED)
        settled(club, stake = "10", payout = "0", solved = 1, outcome = PuzzlePlayerOutcome.LOST)

        // Only wim out-earned club. Counted as -5, strong's cancelled table
        // would sit above club's real -10; it is no result at all.
        assertThat(leaderboard.countAhead(7, BigDecimal("-10"))).isEqualTo(1)
    }

    // ------------------------------------------------------------ popularity

    @Test
    fun `seated players are counted per mode, and a solo mode counts one per session`() {
        // Two duels of two, and three rush runs: four duel players, three rush.
        table(PuzzleMode.DUEL, wim, strong)
        table(PuzzleMode.DUEL, club, strong)
        table(PuzzleMode.RUSH, wim)
        table(PuzzleMode.RUSH, wim)
        table(PuzzleMode.RUSH, club)

        val rows = leaderboard.countSeatedByMode(7).associate { it.mode to it.players }

        assertThat(rows).containsExactlyInAnyOrderEntriesOf(mapOf("DUEL" to 4L, "RUSH" to 3L))
    }

    @Test
    fun `a table still waiting for its field is not activity yet`() {
        table(PuzzleMode.DUEL, wim, started = false)

        assertThat(leaderboard.countSeatedByMode(7)).isEmpty()
    }

    @Test
    fun `a free session is not staked activity`() {
        table(PuzzleMode.FREE, wim, stake = "0")

        assertThat(leaderboard.countSeatedByMode(7)).isEmpty()
    }

    @Test
    fun `a session opened before the window has dropped off`() {
        val old = table(PuzzleMode.DUEL, wim, strong)

        // @CreationTimestamp stamps the insert, so the age is set underneath it.
        entityManager
            .createNativeQuery("update puzzle_sessions set created_at = :at where id = :id")
            .setParameter("at", Date.from(Instant.now().minusSeconds(8 * 24 * 3600)))
            .setParameter("id", old.id)
            .executeUpdate()

        assertThat(leaderboard.countSeatedByMode(7)).isEmpty()
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(
        nickname: String,
        rating: Int,
        title: String? = null,
    ) = User(
        email = "$nickname@example.com",
        nickname = nickname,
        roles = listOf(UserRole.USER),
        rating = rating,
        title = title,
        enabled = true,
    )

    private fun settled(
        player: User,
        stake: String,
        payout: String,
        solved: Int,
        settledAt: Instant = Instant.now().minusSeconds(3600),
        outcome: PuzzlePlayerOutcome = PuzzlePlayerOutcome.WON,
    ): PuzzleSession {
        val session =
            sessions.save(
                PuzzleSession(
                    mode = PuzzleMode.RUSH,
                    status = PuzzleSessionStatus.SETTLED,
                    stake = BigDecimal(stake),
                    pot = BigDecimal(stake),
                    seats = 1,
                    startedAt = settledAt.minusSeconds(180),
                    finishedAt = settledAt,
                    settledAt = settledAt,
                ),
            )

        players.save(
            PuzzleSessionPlayer(
                session = session,
                user = player,
                seat = 0,
                solved = solved,
                payout = BigDecimal(payout),
                outcome = outcome,
            ),
        )

        return session
    }

    /** A staked table with [seated] at it, started unless told otherwise. */
    private fun table(
        mode: PuzzleMode,
        vararg seated: User,
        stake: String = "10",
        started: Boolean = true,
    ): PuzzleSession {
        val session =
            sessions.save(
                PuzzleSession(
                    mode = mode,
                    status = if (started) PuzzleSessionStatus.RUNNING else PuzzleSessionStatus.MATCHING,
                    stake = BigDecimal(stake),
                    pot = BigDecimal(stake).multiply(BigDecimal(seated.size)),
                    seats = seated.size,
                    startedAt = if (started) Instant.now().minusSeconds(60) else null,
                ),
            )

        seated.forEachIndexed { seat, player ->
            players.save(PuzzleSessionPlayer(session = session, user = player, seat = seat))
        }

        return session
    }
}
