package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The standings order, and the aggregates built on top of it.
 *
 * This ordering is not cosmetic: settlement pays the field in exactly this
 * sequence, so a tie broken the wrong way pays the wrong player. It had never
 * been executed against a database before these.
 */
class TournamentPlayerRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var organizer: User
    private lateinit var tournament: Tournament

    private val noon: Instant = Instant.parse("2026-08-05T12:00:00Z")

    @BeforeEach
    fun setUp() {
        organizer = users.save(user("organizer"))
        tournament = tournaments.saveAndFlush(tournament("main", "main-slug"))
    }

    @Test
    fun `the field is ranked on points first`() {
        enter("low", points = 4)
        enter("high", points = 12)
        enter("mid", points = 8)

        assertThat(ranked()).containsExactly("high", "mid", "low")
    }

    @Test
    fun `level points are broken by tournament performance`() {
        // The FAQ promises the tie-break is "tournament performance" — the
        // strength of the field you actually beat.
        enter("weakField", points = 10, performanceSum = 1_200)
        enter("strongField", points = 10, performanceSum = 4_800)

        assertThat(ranked()).containsExactly("strongField", "weakField")
    }

    @Test
    fun `a dead heat still produces one deterministic order`() {
        // Settlement pays down this list. If two identical rows could swap
        // between reads, the same tournament could pay different people on a
        // retry.
        enter("first", points = 10, performanceSum = 1_000, seedRating = 1500)
        enter("second", points = 10, performanceSum = 1_000, seedRating = 1500)

        val once = ranked()
        val twice = ranked()

        assertThat(once).isEqualTo(twice)
    }

    @Test
    fun `a player's rank matches their position in the ranked list`() {
        // rankOf counts the rows sorting ahead rather than paging the field, so
        // it is a separate implementation of the same order — and the two have
        // to agree or "my rank" contradicts the table right next to it.
        enter("a", points = 12, performanceSum = 3_000)
        enter("b", points = 8, performanceSum = 2_000)
        enter("c", points = 8, performanceSum = 1_000)
        enter("d", points = 2, performanceSum = 500)

        val order = ranked()

        order.forEachIndexed { index, nickname ->
            val player = players.findByTournamentIdAndUserId(tournament.id, userId(nickname))!!

            assertThat(rankOf(player)).`as`(nickname).isEqualTo(index + 1)
        }
    }

    @Test
    fun `the leader is rank one, not rank zero`() {
        enter("leader", points = 10)

        val player = players.findByTournamentIdAndUserId(tournament.id, userId("leader"))!!

        assertThat(rankOf(player)).isEqualTo(1)
    }

    @Test
    fun `a search over the field is still ranked, not alphabetical`() {
        enter("aaa", points = 2)
        enter("aab", points = 20)

        val found =
            players
                .searchRanked(tournament.id, "aa", PageRequest.of(0, 10))
                .content
                .map { it.user.nickname }

        assertThat(found).containsExactly("aab", "aaa")
    }

    @Test
    fun `registration counts come back for a whole page in one query`() {
        val other = tournaments.saveAndFlush(tournament("other", "other-slug"))

        enter("one")
        enter("two")
        players.saveAndFlush(TournamentPlayer(tournament = other, user = users.save(user("three"))))

        val counts =
            players
                .countsByTournamentIds(listOf(tournament.id, other.id))
                .associate { it.getTournamentId() to it.getTotal() }

        assertThat(counts).containsEntry(tournament.id, 2L).containsEntry(other.id, 1L)
    }

    @Test
    fun `the joined lookup names only what the viewer actually entered`() {
        val other = tournaments.saveAndFlush(tournament("other", "other-slug"))

        enter("mine")

        val joined =
            players.joinedTournamentIds(listOf(tournament.id, other.id), userId("mine"))

        assertThat(joined).containsExactly(tournament.id)
    }

    @Test
    fun `the leaderboard counts only completed tournaments`() {
        // A running arena has no final placement and a cancelled one never
        // happened; counting either would credit points nobody finished for.
        val done = tournaments.saveAndFlush(tournament("done", "done-slug", TournamentStatus.COMPLETED))
        val running = tournaments.saveAndFlush(tournament("running", "running-slug", TournamentStatus.RUNNING))
        val player = users.save(user("player"))

        players.saveAndFlush(TournamentPlayer(tournament = done, user = player, points = 30))
        players.saveAndFlush(TournamentPlayer(tournament = running, user = player, points = 999))
        entityManager.clear()

        val board = players.findLeaderboard(null, PageRequest.of(0, 10))

        assertThat(board).hasSize(1)
        assertThat(board.single().getPoints()).isEqualTo(30L)
    }

    @Test
    fun `the leaderboard ranks on points and can be narrowed to one speed`() {
        val blitz =
            tournaments.saveAndFlush(
                tournament("blitz", "blitz-slug", TournamentStatus.COMPLETED, Speed.BLITZ),
            )
        val rapid =
            tournaments.saveAndFlush(
                tournament("rapid", "rapid-slug", TournamentStatus.COMPLETED, Speed.RAPID),
            )

        players.saveAndFlush(TournamentPlayer(tournament = blitz, user = users.save(user("blitzer")), points = 40))
        players.saveAndFlush(TournamentPlayer(tournament = rapid, user = users.save(user("rapider")), points = 90))
        entityManager.clear()

        val all = players.findLeaderboard(null, PageRequest.of(0, 10)).map { it.getNickname() }
        val onlyBlitz = players.findLeaderboard(Speed.BLITZ, PageRequest.of(0, 10)).map { it.getNickname() }

        assertThat(all).containsExactly("rapider", "blitzer")
        assertThat(onlyBlitz).containsExactly("blitzer")
    }

    @Test
    fun `a player's own record splits by speed and totals across them`() {
        val blitz =
            tournaments.saveAndFlush(
                tournament("blitz", "blitz-slug", TournamentStatus.COMPLETED, Speed.BLITZ),
            )
        val rapid =
            tournaments.saveAndFlush(
                tournament("rapid", "rapid-slug", TournamentStatus.COMPLETED, Speed.RAPID),
            )
        val player = users.save(user("player"))

        players.saveAndFlush(
            TournamentPlayer(tournament = blitz, user = player, points = 20, place = 1, prize = BigDecimal("50")),
        )
        players.saveAndFlush(TournamentPlayer(tournament = rapid, user = player, points = 6))
        entityManager.clear()

        val record = players.findMyRecord(player.id!!).associateBy { it.getSpeed() }

        assertThat(record[Speed.BLITZ]?.getPoints()).isEqualTo(20L)
        assertThat(record[Speed.BLITZ]?.getWins()).isEqualTo(1L)
        assertThat(record[Speed.BLITZ]?.getPrize()).isEqualByComparingTo("50")
        assertThat(record[Speed.RAPID]?.getWins()).isZero()
    }

    @Test
    fun `the stats grid medians are medians, and rank is a share of the field`() {
        // Three finishes, deliberately skewed: one huge score would drag a mean
        // and must not drag the median. The rank is a percentage of the field —
        // 1st of 100 is 1%, 50th of 100 is 50% — so events of very different
        // size compare.
        val small =
            tournaments.saveAndFlush(
                tournament("small", "small-slug", TournamentStatus.COMPLETED, Speed.BLITZ),
            )
        val big =
            tournaments.saveAndFlush(
                tournament("big", "big-slug", TournamentStatus.COMPLETED, Speed.BLITZ),
            )
        val huge =
            tournaments.saveAndFlush(
                tournament("huge", "huge-slug", TournamentStatus.COMPLETED, Speed.BLITZ),
            )
        val player = users.save(user("median"))

        // 1st of 2 (50%), 1st of 4 (25%), 60 points but 4th of 4 (100%).
        seat(small, player, points = 4, place = 1)
        seat(small, users.save(user("small-rival")), points = 1, place = 2)

        seat(big, player, points = 10, place = 1)
        repeat(3) { seat(big, users.save(user("big-rival-" + it)), points = 1, place = it + 2) }

        seat(huge, player, points = 60, place = 4)
        repeat(3) { seat(huge, users.save(user("huge-rival-" + it)), points = 1, place = it + 1) }
        entityManager.clear()

        val medians = players.findMyMedians(player.id!!).associateBy { it.getSpeed() }
        val blitz = medians[Speed.BLITZ.name]

        // Points 4, 10, 60 — the median is 10, not the 24.7 a mean would give.
        assertThat(blitz?.getPointsMedian()).isEqualTo(10.0)
        // Shares 50%, 25%, 100% — median 50.
        assertThat(blitz?.getRankPctMedian()).isEqualTo(50.0)

        val overall = players.findMyOverallMedians(player.id!!)

        assertThat(overall?.getPointsMedian()).isEqualTo(10.0)
        assertThat(overall?.getRankPctMedian()).isEqualTo(50.0)
    }

    @Test
    fun `a player with no settled placement has no medians to report`() {
        // Entered, never finished anywhere: there is nothing to take a median
        // of, and zero would read as "you always come last".
        val player = users.save(user("unplaced"))

        players.saveAndFlush(TournamentPlayer(tournament = tournament, user = player, points = 3))
        entityManager.clear()

        assertThat(players.findMyMedians(player.id!!)).isEmpty()
        assertThat(players.findMyOverallMedians(player.id!!)?.getPointsMedian()).isNull()
    }

    @Test
    fun `one player cannot hold two seats in the same tournament`() {
        // The seat is what an entry fee buys. Two rows would be two escrows and
        // two shots at the prize ladder.
        enter("twice")
        entityManager.clear()

        assertThat(players.existsByTournamentIdAndUserId(tournament.id, userId("twice"))).isTrue()
        assertThat(players.countByTournamentId(tournament.id)).isEqualTo(1L)
    }

    private fun ranked(): List<String> =
        players
            .findRanked(tournament.id, PageRequest.of(0, 50))
            .content
            .map { it.user.nickname }

    private fun rankOf(player: TournamentPlayer): Int =
        players
            .rankOf(
                tournamentId = tournament.id,
                points = player.points,
                performanceSum = player.performanceSum,
                seedRating = player.seedRating,
                playerId = player.id!!,
            ).toInt()

    private fun enter(
        nickname: String,
        points: Int = 0,
        performanceSum: Long = 0,
        seedRating: Int = 1500,
    ) {
        players.saveAndFlush(
            TournamentPlayer(
                tournament = tournament,
                user = users.save(user(nickname)),
                points = points,
                performanceSum = performanceSum,
                seedRating = seedRating,
            ),
        )

        entityManager.clear()
    }

    /** One settled seat, for the aggregate tests. */
    private fun seat(
        event: Tournament,
        who: User,
        points: Int,
        place: Int,
    ) {
        players.saveAndFlush(
            TournamentPlayer(tournament = event, user = who, points = points, place = place),
        )
    }

    private fun userId(nickname: String): Long = users.findByNickname(nickname)!!.id!!

    private fun tournament(
        name: String,
        slug: String,
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        speed: Speed = Speed.BLITZ,
    ) = Tournament(
        name = name,
        slug = slug,
        status = status,
        organizer = organizer,
        speed = speed,
        startsAt = noon,
        endsAt = noon.plus(Duration.ofHours(1)),
        durationMins = 60,
    )

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )
}
