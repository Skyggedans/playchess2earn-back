package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.util.Date

/**
 * The "live now" strip, one card per table the viewer can actually join.
 *
 * The old strip was one aggregate per mode × stake with `seatsTaken = 1`
 * hard-coded, and it showed every queued table — including ones outside the
 * viewer's rating band, whose Join would have quietly opened a *new* table with
 * the viewer's own escrow, and the viewer's own table, whose Join is a 409.
 * Every card here is a table `startMatched` would seat the viewer at.
 */
class PuzzleQueryServiceOpenSeatsTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val leaderboardRepository = mock(PuzzleLeaderboardRepository::class.java)
    private val leaderboardCache = mock(PuzzleLeaderboardCache::class.java)
    private val popularityCache = mock(PuzzlePopularityCache::class.java)
    private val puzzleRepository = mock(PuzzleRepository::class.java)
    private val queueService = mock(PuzzleQueueService::class.java)
    private val broadcaster = mock(PuzzleBroadcaster::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val statsService = mock(PuzzleStatsService::class.java)

    private val properties = PuzzleProperties(paidModesEnabled = true)

    /** Puzzle ratings by user id, as the ladder would answer them. Declared before [viewer], which fills it. */
    private val puzzleRatings = mutableMapOf<Long, Int>()

    private val viewer = user(1, "viewer")
    private val viewerRating = 1500
    private val serverNow = 1_760_000_000_000L

    private val service = service(properties, MoneyProperties(enforce = true))

    @BeforeEach
    fun setUp() {
        // The repositories answer for every table registered through [table],
        // whatever ids they are asked for — and tolerate the null Mockito hands
        // an answer while a later stubbing is being recorded.
        given(sessionRepository.findAllById(nn(any()))).willAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val ids = invocation.arguments[0] as Iterable<String>?

            (ids ?: emptyList()).mapNotNull { tables[it]?.session }
        }
        given(playerRepository.findBySessionIdIn(nn(any()))).willAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val ids = invocation.arguments[0] as Collection<String>?

            (ids ?: emptyList()).flatMap { tables[it]?.players.orEmpty() }
        }
        // The ladder answers for every user built through [user], with the
        // puzzle rating that user was given.
        given(ratingService.ratingsOf(nn(any()))).willAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val ids = invocation.arguments[0] as Collection<Long>?

            (ids ?: emptyList()).associateWith { puzzleRatings.getValue(it) }
        }
    }

    // ------------------------------------------------------------- filtering

    @Test
    fun `a table outside the viewer's band is not shown`() {
        val near = table("near", PuzzleMode.DUEL, "5", user(2, "near_one"), rating = 1600)
        val far = table("far", PuzzleMode.DUEL, "5", user(3, "far_one"), rating = 1500 + properties.ratingBand + 1)

        queue(PuzzleMode.DUEL, "5", near, far)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow))
            .extracting<String> { it.tableId }
            .containsExactly("near")
    }

    @Test
    fun `the edge of the band is still inside it`() {
        val edge = table("edge", PuzzleMode.DUEL, "5", user(2, "edge_one"), rating = 1500 + properties.ratingBand)

        queue(PuzzleMode.DUEL, "5", edge)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow)).hasSize(1)
    }

    @Test
    fun `the viewer's own table is not shown`() {
        val own = table("own", PuzzleMode.DUEL, "5", viewer, rating = 1500)
        val other = table("other", PuzzleMode.DUEL, "5", user(2, "other_one"), rating = 1520)

        queue(PuzzleMode.DUEL, "5", own, other)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow))
            .extracting<String> { it.tableId }
            .containsExactly("other")
    }

    @Test
    fun `a race table the viewer already sits at is not shown either`() {
        // Seated second, not the opener: the exclusion is about any seat.
        val race = table("race", PuzzleMode.RACE, "5", user(2, "opener"), viewer, rating = 1500)

        queue(PuzzleMode.RACE, "5", race)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow)).isEmpty()
    }

    @Test
    fun `a stale queue id whose session has moved on is filtered`() {
        val live = table("live", PuzzleMode.DUEL, "5", user(2, "live_one"), rating = 1500)
        val gone = table("gone", PuzzleMode.DUEL, "5", user(3, "gone_one"), rating = 1500, status = PuzzleSessionStatus.COUNTDOWN)

        queue(PuzzleMode.DUEL, "5", live, gone)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow))
            .extracting<String> { it.tableId }
            .containsExactly("live")
    }

    @Test
    fun `a queue id with no session row at all is filtered`() {
        given(queueService.openSeats(nn(eq(PuzzleMode.DUEL)), nn(eq(BigDecimal("5"))), anyInt()))
            .willReturn(listOf(PuzzleOpenSeat("ghost", 1500)))

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow)).isEmpty()
    }

    // ----------------------------------------------------------- the card

    @Test
    fun `seatsTaken is the number of seated players`() {
        val race = table("race", PuzzleMode.RACE, "5", user(2, "a"), user(3, "b"), user(4, "c"), rating = 1500)

        queue(PuzzleMode.RACE, "5", race)

        val card = service.getOpenSeats(viewer.id!!, viewerRating, serverNow).single()

        assertThat(card.seatsTaken).isEqualTo(3)
        assertThat(card.seats).isEqualTo(6)
        assertThat(card.pot).isEqualByComparingTo("30")
        assertThat(card.stake).isEqualByComparingTo("5")
        assertThat(card.mode).isEqualTo(PuzzleMode.RACE)
    }

    @Test
    fun `the face of the card is the opener, whatever order the rows came back in`() {
        val race = table("race", PuzzleMode.RACE, "5", user(2, "opener"), user(3, "joiner"), rating = 1500)

        queue(PuzzleMode.RACE, "5", race)
        // Reverse the seat order the repository would normally give.
        given(playerRepository.findBySessionIdIn(nn(any()))).willReturn(playersOf(race).reversed())

        val card = service.getOpenSeats(viewer.id!!, viewerRating, serverNow).single()

        assertThat(card.player.nickname).isEqualTo("opener")
    }

    @Test
    fun `the title is the verified one only, never the tier the chess rating would earn`() {
        // 2400 would earn a GM tier on a chess board; the number beside it here
        // is the puzzle rating, so an inferred tier would be a lie.
        val strong = user(2, "strong", title = null, chessRating = 2400, puzzleRating = 1510)
        val titled = user(3, "titled", title = "WIM", chessRating = 1200, puzzleRating = 1520)

        queue(
            PuzzleMode.DUEL,
            "5",
            table("t1", PuzzleMode.DUEL, "5", strong, rating = 1510),
            table("t2", PuzzleMode.DUEL, "5", titled, rating = 1520),
        )

        val cards = service.getOpenSeats(viewer.id!!, viewerRating, serverNow).associateBy { it.tableId }

        assertThat(cards["t1"]!!.player.title).isNull()
        assertThat(cards["t1"]!!.player.rating).isEqualTo(1510)
        assertThat(cards["t2"]!!.player.title).isEqualTo("WIM")
        assertThat(cards["t2"]!!.player.rating).isEqualTo(1520)
        assertThat(cards["t2"]!!.player.avatarUrl).isEqualTo("https://cdn/titled.png")
    }

    @Test
    fun `the rating on the card is the opener's own, not the score the last joiner left in the queue`() {
        // A partial join re-scores the table with the joiner's rating, so on a
        // half-full race the queue's score belongs to whoever sat down last.
        // The card names the opener, and must carry the opener's number.
        val opener = user(2, "opener", puzzleRating = 1500)
        val joiner = user(3, "joiner", puzzleRating = 1690)

        queue(PuzzleMode.RACE, "5", table("race", PuzzleMode.RACE, "5", opener, joiner, rating = 1690))

        val card = service.getOpenSeats(viewer.id!!, viewerRating, serverNow).single()

        assertThat(card.player.nickname).isEqualTo("opener")
        assertThat(card.player.rating).isEqualTo(1500)
    }

    @Test
    fun `the band and the order still follow the queue's score, because that is what startMatched matches on`() {
        // Displayed nearest would be `far` (opener 1500 vs viewer 1500); the
        // pairing looks at the score, so the strip must agree with the pairing.
        val far = table("far", PuzzleMode.RACE, "5", user(2, "far_opener", puzzleRating = 1500), user(3, "j", puzzleRating = 1690), rating = 1690)
        val near = table("near", PuzzleMode.DUEL, "5", user(4, "near_opener", puzzleRating = 1900), rating = 1510)
        // Out of the band by score, though the opener's own rating is inside it.
        val out =
            table(
                "out",
                PuzzleMode.RACE,
                "5",
                user(5, "out_opener", puzzleRating = 1500),
                user(6, "k", puzzleRating = 1500 + properties.ratingBand + 1),
                rating = 1500 + properties.ratingBand + 1,
            )

        queue(PuzzleMode.RACE, "5", far, out)
        queue(PuzzleMode.DUEL, "5", near)

        val cards = service.getOpenSeats(viewer.id!!, viewerRating, serverNow)

        assertThat(cards.map { it.tableId }).containsExactly("near", "far")
        assertThat(cards.map { it.player.rating }).containsExactly(1900, 1500)
    }

    @Test
    fun `opener ratings come from one batch lookup, never one query per card`() {
        val a = table("a", PuzzleMode.DUEL, "5", user(2, "a"), rating = 1500)
        val b = table("b", PuzzleMode.RACE, "10", user(3, "b"), rating = 1510)

        queue(PuzzleMode.DUEL, "5", a)
        queue(PuzzleMode.RACE, "10", b)

        service.getOpenSeats(viewer.id!!, viewerRating, serverNow)

        @Suppress("UNCHECKED_CAST")
        val asked = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<Long>>

        verify(ratingService).ratingsOf(nn(asked.capture()))
        assertThat(asked.value).containsExactlyInAnyOrder(2L, 3L)
        verify(ratingService, never()).ratingOf(anyLong())
    }

    @Test
    fun `only the cards that make the strip are looked up, not every table in the band`() {
        val duels = (0 until 10).map { table("d$it", PuzzleMode.DUEL, "5", user(10L + it, "d$it"), rating = 1500 + it * 10) }

        queue(PuzzleMode.DUEL, "5", *duels.toTypedArray())

        service.getOpenSeats(viewer.id!!, viewerRating, serverNow)

        @Suppress("UNCHECKED_CAST")
        val asked = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<Long>>

        verify(ratingService).ratingsOf(nn(asked.capture()))
        assertThat(asked.value).hasSize(8)
    }

    @Test
    fun `openedAt is the session's creation stamp in epoch millis`() {
        val opened = Date(serverNow - 45_500)
        val duel = table("t", PuzzleMode.DUEL, "5", user(2, "opener"), rating = 1500, createdAt = opened)

        queue(PuzzleMode.DUEL, "5", duel)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow).single().openedAt)
            .isEqualTo(serverNow - 45_500)
    }

    @Test
    fun `openedAt falls back to the server clock when the row carries no stamp`() {
        val duel = table("t", PuzzleMode.DUEL, "5", user(2, "opener"), rating = 1500, createdAt = null)

        queue(PuzzleMode.DUEL, "5", duel)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow).single().openedAt).isEqualTo(serverNow)
    }

    @Test
    fun `openTables is how many tables are queued at that mode and stake`() {
        val a = table("a", PuzzleMode.DUEL, "5", user(2, "a"), rating = 1500)
        val b = table("b", PuzzleMode.DUEL, "5", user(3, "b"), rating = 1510)

        queue(PuzzleMode.DUEL, "5", a, b)

        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow))
            .extracting<Long> { it.openTables }
            .containsExactly(2L, 2L)
    }

    // ------------------------------------------------------- order and cap

    @Test
    fun `cards are nearest-rated first across modes and stakes, and stop at eight`() {
        val duels = (0 until 6).map { table("d$it", PuzzleMode.DUEL, "5", user(10L + it, "d$it"), rating = 1500 + it * 10) }
        val races = (0 until 4).map { table("r$it", PuzzleMode.RACE, "10", user(20L + it, "r$it"), rating = 1505 + it * 10) }

        queue(PuzzleMode.DUEL, "5", *duels.toTypedArray())
        queue(PuzzleMode.RACE, "10", *races.toTypedArray())

        val cards = service.getOpenSeats(viewer.id!!, viewerRating, serverNow)

        assertThat(cards).hasSize(8)
        assertThat(cards.map { it.tableId }).containsExactly("d0", "r0", "d1", "r1", "d2", "r2", "d3", "r3")
    }

    // ------------------------------------------------------------ switches

    @Test
    fun `nothing is shown while paid modes are off`() {
        val off = service(PuzzleProperties(paidModesEnabled = false), MoneyProperties(enforce = true))

        queue(PuzzleMode.DUEL, "5", table("t", PuzzleMode.DUEL, "5", user(2, "opener"), rating = 1500))

        assertThat(off.getOpenSeats(viewer.id!!, viewerRating, serverNow)).isEmpty()
        verify(queueService, never()).openSeats(nn(any()), nn(any()), anyInt())
    }

    @Test
    fun `nothing is shown while money is not enforced`() {
        val off = service(PuzzleProperties(paidModesEnabled = true), MoneyProperties(enforce = false))

        assertThat(off.getOpenSeats(viewer.id!!, viewerRating, serverNow)).isEmpty()
    }

    @Test
    fun `an empty queue never touches the database`() {
        assertThat(service.getOpenSeats(viewer.id!!, viewerRating, serverNow)).isEmpty()

        verify(sessionRepository, never()).findAllById(nn(any()))
        verify(playerRepository, never()).findBySessionIdIn(nn(any()))
    }

    @Test
    fun `every queued table is loaded in one batch, not one query per table`() {
        val a = table("a", PuzzleMode.DUEL, "5", user(2, "a"), rating = 1500)
        val b = table("b", PuzzleMode.RACE, "10", user(3, "b"), rating = 1510)

        queue(PuzzleMode.DUEL, "5", a)
        queue(PuzzleMode.RACE, "10", b)

        service.getOpenSeats(viewer.id!!, viewerRating, serverNow)

        verify(sessionRepository).findAllById(nn(any()))
        verify(playerRepository).findBySessionIdIn(nn(any()))
        verify(playerRepository, never()).findBySessionId(nn(any()))
    }

    // ------------------------------------------------------------ the hub

    @Test
    fun `a table still matching is resumable, so the opener has a way back`() {
        // Opening a table claims the single-active-session lock; without this
        // the opener got a 409 on every Play and no link to the table they left.
        val matching =
            PuzzleSession(
                id = "m1",
                mode = PuzzleMode.DUEL,
                status = PuzzleSessionStatus.MATCHING,
                stake = BigDecimal("5"),
                pot = BigDecimal("10"),
                seats = 2,
            )

        stubHubCollaborators()
        given(sessionRepository.findByParticipant(eq(viewer.id!!), nn(any()))).willReturn(listOf(matching))

        val hub = service.getHub(viewer)

        assertThat(hub.resumableSessionId).isEqualTo("m1")

        @Suppress("UNCHECKED_CAST")
        val statuses = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<PuzzleSessionStatus>>

        verify(sessionRepository).findByParticipant(anyLong(), nn(statuses.capture()))
        assertThat(statuses.value).containsExactlyInAnyOrder(
            PuzzleSessionStatus.MATCHING,
            PuzzleSessionStatus.COUNTDOWN,
            PuzzleSessionStatus.RUNNING,
        )
    }

    @Test
    fun `a viewer with a session to go back to is shown no cards, because every Join would be a 409`() {
        // Opening or joining a table claims the single-active-session lock, so
        // while the Resume strip is up no other table can be joined. Showing
        // them is the trap the own-table exclusion was added to remove.
        val running =
            PuzzleSession(
                id = "r1",
                mode = PuzzleMode.DUEL,
                status = PuzzleSessionStatus.RUNNING,
                stake = BigDecimal("5"),
                pot = BigDecimal("10"),
                seats = 2,
            )

        stubHubCollaborators()
        given(sessionRepository.findByParticipant(eq(viewer.id!!), nn(any()))).willReturn(listOf(running))
        queue(PuzzleMode.DUEL, "5", table("t", PuzzleMode.DUEL, "5", user(2, "opener"), rating = 1500))

        val hub = service.getHub(viewer)

        assertThat(hub.resumableSessionId).isEqualTo("r1")
        assertThat(hub.openSeats).isEmpty()
        verify(queueService, never()).openSeats(nn(any()), nn(any()), anyInt())
    }

    @Test
    fun `the hub carries the server clock and hands it to the seats`() {
        stubHubCollaborators()
        given(ratingService.ratingOf(viewer.id!!)).willReturn(1650)
        queue(PuzzleMode.DUEL, "5", table("t", PuzzleMode.DUEL, "5", user(2, "opener"), rating = 1660, createdAt = null))

        val before = System.currentTimeMillis()
        val hub = service.getHub(viewer)
        val after = System.currentTimeMillis()

        assertThat(hub.serverNow).isBetween(before, after)
        // No stamp on the row, so the fallback is the very same clock reading.
        assertThat(hub.openSeats.single().openedAt).isEqualTo(hub.serverNow)
        // And the band is measured from the viewer's own puzzle rating.
        verify(queueService).openSeats(nn(eq(PuzzleMode.DUEL)), nn(eq(BigDecimal("5"))), eq(1650))
    }

    // ---------------------------------------------------------------- fixtures

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun service(
        properties: PuzzleProperties,
        moneyProperties: MoneyProperties,
    ) = PuzzleQueryService(
        sessionRepository = sessionRepository,
        playerRepository = playerRepository,
        attemptRepository = attemptRepository,
        leaderboardRepository = leaderboardRepository,
        leaderboardCache = leaderboardCache,
        popularityCache = popularityCache,
        puzzleRepository = puzzleRepository,
        queueService = queueService,
        broadcaster = broadcaster,
        ratingService = ratingService,
        statsService = statsService,
        mapper = PuzzleMapper(properties, mock(PuzzleRatingService::class.java)),
        properties = properties,
        moneyProperties = moneyProperties,
    )

    private fun stubHubCollaborators() {
        given(leaderboardRepository.sumEarned(anyInt(), anyLong())).willReturn(BigDecimal.ZERO)
        given(leaderboardCache.getTopEarners()).willReturn(emptyList())
        given(popularityCache.popularModes()).willReturn(emptySet())
    }

    /** A queued table: the session, its seated players and its queue score. */
    private class Table(
        val session: PuzzleSession,
        val players: List<PuzzleSessionPlayer>,
        val rating: Int,
    )

    private val tables = mutableMapOf<String, Table>()

    private fun table(
        id: String,
        mode: PuzzleMode,
        stake: String,
        vararg seated: User,
        rating: Int,
        status: PuzzleSessionStatus = PuzzleSessionStatus.MATCHING,
        createdAt: Date? = Date(serverNow - 30_000),
    ): Table {
        val terms = properties.modeOrNull(mode)!!
        val session =
            PuzzleSession(
                id = id,
                mode = mode,
                status = status,
                stake = BigDecimal(stake),
                pot = BigDecimal(stake).multiply(BigDecimal(terms.seats)),
                seats = terms.seats,
            ).apply { this.createdAt = createdAt }

        val players =
            seated.mapIndexed { seat, user ->
                PuzzleSessionPlayer(
                    id = seat.toLong() + 1,
                    session = session,
                    user = user,
                    seat = seat,
                )
            }

        return Table(session, players, rating).also { tables[id] = it }
    }

    private fun playersOf(vararg of: Table) = of.flatMap { it.players }

    /** Puts [queued] into the (mode, stake) queue with their scores. */
    private fun queue(
        mode: PuzzleMode,
        stake: String,
        vararg queued: Table,
    ) {
        given(queueService.openSeats(nn(eq(mode)), nn(eq(BigDecimal(stake))), anyInt()))
            .willReturn(queued.map { PuzzleOpenSeat(it.session.id, it.rating) })
    }

    private fun user(
        id: Long,
        nickname: String,
        title: String? = null,
        chessRating: Int = 1500,
        puzzleRating: Int = 1500,
    ): User {
        puzzleRatings[id] = puzzleRating

        return User(
            id = id,
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            title = title,
            rating = chessRating,
            avatarUrl = "https://cdn/$nickname.png",
        )
    }
}
