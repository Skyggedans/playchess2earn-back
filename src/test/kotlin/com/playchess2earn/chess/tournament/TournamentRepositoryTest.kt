package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.acceptedLength
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.time.Duration
import java.time.Instant

/**
 * The lobby's schedule query, run against the engine that serves it.
 *
 * Every other tournament test mocks this repository, so none of them execute a
 * single line of SQL. That is how the schedule shipped with a query that failed
 * on every request.
 */
class TournamentRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var organizer: User
    private lateinit var entrant: User

    /** Noon on a Wednesday; every fixture is placed relative to it. */
    private val noon: Instant = Instant.parse("2026-08-05T12:00:00Z")

    private val dayStart: Instant = Instant.parse("2026-08-05T00:00:00Z")
    private val dayEnd: Instant = Instant.parse("2026-08-06T00:00:00Z")

    @BeforeEach
    fun setUp() {
        organizer = users.save(user("organizer"))
        entrant = users.save(user("entrant"))
    }

    @Test
    fun `the schedule runs when no search term is given`() {
        // The regression. `:query` is the only optional parameter that feeds a
        // string function rather than a typed comparison, so an untyped null
        // there resolves to bytea and `lower(bytea)` does not exist — failing
        // every ordinary lobby load, not just a search.
        save(tournament(name = "Friday Night Blitz"))

        val page = schedule()

        assertThat(page.content).extracting<String> { it.name }.containsExactly("Friday Night Blitz")
    }

    @Test
    fun `a search term matches on any part of the name, case-insensitively`() {
        save(tournament(name = "Friday Night Blitz"))

        assertThat(schedule(query = "night").content).hasSize(1)
        assertThat(schedule(query = "BLITZ").content).hasSize(1)
        assertThat(schedule(query = "marathon").content).isEmpty()
    }

    @Test
    fun `a tournament that started yesterday and is still running is in today's window`() {
        // The window predicate is an overlap, not containment. A list that only
        // showed events starting today would hide the one people are playing in
        // right now, which is the one they most want.
        save(
            tournament(
                name = "Overnight Marathon",
                startsAt = dayStart.minus(Duration.ofHours(6)),
                durationMins = 12 * 60,
            ),
        )

        assertThat(schedule().content).hasSize(1)
    }

    @Test
    fun `a tournament that starts tonight and runs past midnight is in both days`() {
        save(
            tournament(
                name = "Late Night Blitz",
                startsAt = dayEnd.minus(Duration.ofHours(1)),
                durationMins = 180,
            ),
        )

        val today = schedule()
        val tomorrow = schedule(from = dayEnd, to = dayEnd.plus(Duration.ofDays(1)))

        assertThat(today.content).hasSize(1)
        assertThat(tomorrow.content).hasSize(1)
    }

    @Test
    fun `a tournament wholly outside the window is not in it`() {
        save(tournament(startsAt = dayEnd.plus(Duration.ofDays(2))))

        assertThat(schedule().content).isEmpty()
    }

    /**
     * EG-737. The platform makes an arena every hour, and one nobody joined
     * is cancelled at its start. Listed, a quiet day would be a column of
     * "Canceled" — the schedule's own events burying the ones still to come.
     * A player's cancelled event stays: its entrants need to see what became
     * of it.
     */
    @Test
    fun `a house arena cancelled for want of players leaves the schedule, a player's cancelled event stays`() {
        save(tournament(name = "Hourly Blitz Arena", slug = "house", source = TournamentSource.PLATFORM, status = TournamentStatus.CANCELED))
        save(tournament(name = "Club Night", slug = "club", status = TournamentStatus.CANCELED))
        save(tournament(name = "Hourly Rapid Arena", slug = "next", source = TournamentSource.PLATFORM))

        assertThat(schedule().content.map { it.name }).containsExactlyInAnyOrder("Club Night", "Hourly Rapid Arena")
        assertThat(tournaments.existsBySourceAndNameAndStartsAt(TournamentSource.PLATFORM, "Hourly Blitz Arena", noon)).isTrue()
        assertThat(tournaments.existsBySourceAndNameAndStartsAt(TournamentSource.PLATFORM, "Club Night", noon)).isFalse()
    }

    @Test
    fun `a private tournament never appears in the lobby`() {
        // Its whole security is that it is unlisted; the invite link is the only
        // way in.
        save(tournament(name = "Secret", visibility = TournamentVisibility.PRIVATE))

        assertThat(schedule().content).isEmpty()
        assertThat(tournaments.findBySlug("secret-slug")).isNotNull()
    }

    @Test
    fun `each filter narrows the result rather than being ignored`() {
        save(tournament(name = "Blitz", variant = GameVariant.CLASSIC, speed = Speed.BLITZ, durationMins = 45))

        assertThat(schedule(speed = Speed.BLITZ).content).hasSize(1)
        assertThat(schedule(speed = Speed.RAPID).content).isEmpty()
        assertThat(schedule(variant = GameVariant.CLASSIC).content).hasSize(1)
        assertThat(schedule(variant = GameVariant.ATOMIC).content).isEmpty()
        assertThat(schedule(source = TournamentSource.COMMUNITY).content).hasSize(1)
        assertThat(schedule(source = TournamentSource.PLATFORM).content).isEmpty()
        assertThat(schedule(prizeModel = TournamentPrizeModel.FREE).content).hasSize(1)
        assertThat(schedule(prizeModel = TournamentPrizeModel.PAID_ENTRY).content).isEmpty()
    }

    @Test
    fun `the duration band is inclusive at both ends`() {
        save(tournament(durationMins = 60))

        assertThat(schedule(minDuration = 30, maxDuration = 60).content).hasSize(1)
        assertThat(schedule(minDuration = 60, maxDuration = 180).content).hasSize(1)
        assertThat(schedule(minDuration = 61).content).isEmpty()
        assertThat(schedule(maxDuration = 59).content).isEmpty()
    }

    @Test
    fun `joined-only shows what the viewer registered for and nothing else`() {
        val mine = save(tournament(name = "Mine", slug = "mine"))

        save(tournament(name = "Theirs", slug = "theirs"))
        players.save(TournamentPlayer(tournament = mine, user = entrant))
        entityManager.flush()

        val joined = schedule(joinedOnly = true, viewerId = entrant.id)

        assertThat(joined.content).extracting<String> { it.name }.containsExactly("Mine")
        assertThat(schedule(viewerId = entrant.id).content).hasSize(2)
    }

    @Test
    fun `joined-only with no viewer is not treated as everyone`() {
        // A guest has joined nothing. Ignoring the filter would show them the
        // whole schedule under a label that says otherwise.
        save(tournament())

        assertThat(schedule(joinedOnly = true, viewerId = null).content).isEmpty()
    }

    @Test
    fun `the schedule is ordered by start time`() {
        save(tournament(name = "Later", slug = "later", startsAt = noon.plus(Duration.ofHours(3))))
        save(tournament(name = "Earlier", slug = "earlier", startsAt = noon.plus(Duration.ofHours(1))))

        assertThat(schedule().content)
            .extracting<String> { it.name }
            .containsExactly("Earlier", "Later")
    }

    @Test
    fun `the calendar counts by the day an event starts on`() {
        save(tournament(slug = "a", startsAt = noon))
        save(tournament(slug = "b", startsAt = noon.plus(Duration.ofHours(2))))
        save(tournament(slug = "c", startsAt = noon.plus(Duration.ofDays(1))))

        val buckets = tournaments.findCalendarBuckets(dayStart, dayEnd.plus(Duration.ofDays(2)))
        val byDay = buckets.groupBy { it.getDay() }.mapValues { (_, rows) -> rows.sumOf { it.getTotal() } }

        assertThat(byDay.values).containsExactlyInAnyOrder(2L, 1L)
    }

    @Test
    fun `the calendar reports whether a day has a sponsored event`() {
        save(tournament(slug = "plain"))
        save(tournament(slug = "brand", sponsorName = "NORDWING"))

        val buckets = tournaments.findCalendarBuckets(dayStart, dayEnd)

        assertThat(buckets.any { it.getSponsored() }).isTrue()
    }

    @Test
    fun `a conditional transition moves the row and reports one`() {
        val saved = save(tournament())

        val moved = tournaments.transition(saved.id, TournamentStatus.SCHEDULED, TournamentStatus.RUNNING)

        assertThat(moved).isEqualTo(1)
    }

    @Test
    fun `a transition from the wrong state changes nothing and reports zero`() {
        // Zero is how a node learns another one got there first — the signal to
        // stop rather than to retry. If this ever returned one, two nodes would
        // both start the same tournament.
        val saved = save(tournament())

        val moved = tournaments.transition(saved.id, TournamentStatus.RUNNING, TournamentStatus.COMPLETED)

        entityManager.clear()

        assertThat(moved).isZero()
        assertThat(tournaments.findById(saved.id).get().status).isEqualTo(TournamentStatus.SCHEDULED)
    }

    @Test
    fun `the live tail excludes anything terminal`() {
        save(tournament(slug = "scheduled"))
        save(tournament(slug = "done", status = TournamentStatus.COMPLETED))

        val live =
            tournaments.findAllByStatusIn(
                listOf(TournamentStatus.SCHEDULED, TournamentStatus.RUNNING, TournamentStatus.FINISHING),
            )

        assertThat(live).extracting<String> { it.slug }.containsExactly("scheduled")
    }

    @Test
    fun `a credited sponsor's logo URL is stored as long as the create form accepts it`() {
        // The brand path copies sponsors.logo_url, which is 512 wide; the
        // credit-only path stores what the organizer sent. At the default 255
        // either one could fail the whole create with a 409 (EG-500).
        val logo = "https://cdn.example.com/brands/".padEnd(acceptedLength(TournamentCreateDto::class, "sponsorLogoUrl"), 'x')

        val id = save(tournament(sponsorName = "Nordwing", sponsorLogoUrl = logo)).id

        assertThat(tournaments.findById(id).get().sponsorLogoUrl).isEqualTo(logo).hasSizeGreaterThan(255)
    }

    @Test
    fun `a brand page's winners carry the nickname and avatar of whoever placed first, and nobody else`() {
        // Native SQL into an interface projection: the column aliases are the
        // getter names, so a misspelt alias is a silent null at runtime, not a
        // compile error — only Postgres can say the avatar really comes back.
        val won = save(tournament(slug = "won", status = TournamentStatus.COMPLETED))
        val bare = save(tournament(slug = "bare", status = TournamentStatus.COMPLETED))
        val open = save(tournament(slug = "open"))
        val champion = users.save(user("champion", avatarUrl = "https://cdn.example.com/a/champion.png"))
        val runnerUp = users.save(user("runnerup", avatarUrl = "https://cdn.example.com/a/runnerup.png"))
        val faceless = users.save(user("faceless"))
        players.saveAndFlush(TournamentPlayer(tournament = won, user = champion, place = 1))
        players.saveAndFlush(TournamentPlayer(tournament = won, user = runnerUp, place = 2))
        players.saveAndFlush(TournamentPlayer(tournament = bare, user = faceless, place = 1))
        players.saveAndFlush(TournamentPlayer(tournament = open, user = runnerUp))
        entityManager.clear()

        val winners = tournaments.findWinners(listOf(won.id, bare.id, open.id)).associateBy { it.getTournamentId() }

        assertThat(winners.keys).containsExactlyInAnyOrder(won.id, bare.id)
        assertThat(winners.getValue(won.id).getNickname()).isEqualTo("champion")
        assertThat(winners.getValue(won.id).getAvatarUrl()).isEqualTo("https://cdn.example.com/a/champion.png")
        assertThat(winners.getValue(bare.id).getNickname()).isEqualTo("faceless")
        assertThat(winners.getValue(bare.id).getAvatarUrl()).isNull()
    }

    @Test
    fun `whether any of a set of events is for juniors is one question the database answers`() {
        val juniors = save(tournament(slug = "juniors", youth = true))
        val open = save(tournament(slug = "open"))

        assertThat(tournaments.existsByIdInAndYouthTrue(listOf(open.id))).isFalse()
        assertThat(tournaments.existsByIdInAndYouthTrue(listOf(open.id, juniors.id))).isTrue()
        assertThat(tournaments.existsByIdInAndYouthTrue(listOf("nosuchevent1"))).isFalse()
    }

    private fun save(tournament: Tournament): Tournament = tournaments.saveAndFlush(tournament).also { entityManager.clear() }

    private fun schedule(
        from: Instant = dayStart,
        to: Instant = dayEnd,
        variant: GameVariant? = null,
        speed: Speed? = null,
        source: TournamentSource? = null,
        prizeModel: TournamentPrizeModel? = null,
        minDuration: Int? = null,
        maxDuration: Int? = null,
        query: String? = null,
        joinedOnly: Boolean = false,
        viewerId: Long? = null,
    ) = tournaments.findSchedule(
        from = from,
        to = to,
        variant = variant,
        speed = speed,
        source = source,
        prizeModel = prizeModel,
        minDuration = minDuration,
        maxDuration = maxDuration,
        query = query,
        joinedOnly = joinedOnly,
        viewerId = viewerId,
        pageable = PageRequest.of(0, 50),
    )

    private fun tournament(
        name: String = "Friday Night Blitz",
        slug: String = "secret-slug",
        visibility: TournamentVisibility = TournamentVisibility.PUBLIC,
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        source: TournamentSource = TournamentSource.COMMUNITY,
        variant: GameVariant = GameVariant.CLASSIC,
        speed: Speed = Speed.BLITZ,
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        startsAt: Instant = noon,
        durationMins: Int = 60,
        sponsorName: String? = null,
        sponsorLogoUrl: String? = null,
        youth: Boolean = false,
    ) = Tournament(
        name = name,
        slug = slug,
        visibility = visibility,
        status = status,
        source = source,
        organizer = organizer,
        variant = variant,
        speed = speed,
        startsAt = startsAt,
        endsAt = startsAt.plus(Duration.ofMinutes(durationMins.toLong())),
        durationMins = durationMins,
        prizeModel = prizeModel,
        sponsorName = sponsorName,
        sponsorLogoUrl = sponsorLogoUrl,
        youth = youth,
    )

    private fun user(
        nickname: String,
        avatarUrl: String? = null,
    ) = User(
        email = "$nickname@example.com",
        nickname = nickname,
        roles = listOf(UserRole.USER),
        avatarUrl = avatarUrl,
    )
}
