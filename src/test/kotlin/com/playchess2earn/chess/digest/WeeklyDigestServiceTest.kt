package com.playchess2earn.chess.digest

import com.playchess2earn.chess.game.GamePerformanceService
import com.playchess2earn.chess.game.GamePeriodSummary
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.tournament.UpcomingTournament
import com.playchess2earn.chess.tournament.UpcomingTournamentService
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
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
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Date
import java.util.Optional

/**
 * Who gets the weekly digest and what it says (EG-765).
 *
 * The digest goes only to a player who asked for it, whose account is open and
 * whose address is proven and real; it says nothing when the player has
 * nothing to hear about; and a week is sent once, however many times the job
 * runs.
 */
class WeeklyDigestServiceTest {
    private val settings = mock(UserSettingsRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val games = mock(GamePerformanceService::class.java)
    private val tournaments = mock(UpcomingTournamentService::class.java)
    private val deliveries = mock(WeeklyDigestDeliveryRepository::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)

    private val service =
        WeeklyDigestService(
            userSettingsRepository = settings,
            userRepository = users,
            gamePerformanceService = games,
            upcomingTournamentService = tournaments,
            deliveryRepository = deliveries,
            properties = WeeklyDigestProperties(),
            eventPublisher = events,
            webClientBaseUrl = "https://playinchess.com",
        )

    // The job runs on Monday the 16th and reports the week of the 9th.
    private val now: Instant = Instant.parse("2026-11-16T08:00:00Z")
    private val week: LocalDate = LocalDate.parse("2026-11-09")

    @BeforeEach
    fun setUp() {
        given(settings.findByUserId(anyLong())).willAnswer { UserSettings(userId = it.getArgument(0), weeklyDigest = true) }
        given(games.summaryBetween(anyLong(), nn(any(Instant::class.java)), nn(any(Instant::class.java))))
            .willReturn(GamePeriodSummary.EMPTY)
        given(tournaments.upcomingFor(anyLong(), nn(any(Instant::class.java)), nn(any(Instant::class.java)), anyInt()))
            .willReturn(emptyList())
        given(deliveries.claim(anyLong(), nn(any(LocalDate::class.java)), nn(any(Date::class.java)))).willReturn(1)
    }

    @Test
    fun `the recipients are the players who turned the digest on`() {
        given(settings.findWeeklyDigestUserIds()).willReturn(listOf(3L, 5L))

        assertThat(service.recipientIds()).containsExactly(3L, 5L)
    }

    @Test
    fun `a player who played this week gets their games, record, rating and winnings`() {
        player(zoe())
        given(games.summaryBetween(ZOE, Instant.parse("2026-11-09T00:00:00Z"), Instant.parse("2026-11-16T00:00:00Z")))
            .willReturn(GamePeriodSummary(played = 5, wins = 3, losses = 1, draws = 1, ratingDelta = 14, net = BigDecimal("12.50")))

        val outcome = service.sendTo(ZOE, week, now)

        assertThat(outcome).isEqualTo(WeeklyDigestOutcome.SENT)

        val email = sentEmail()

        assertThat(email.recipient).isEqualTo("zoe@example.com")
        assertThat(email.templateName).isEqualTo("weekly-digest")
        assertThat(email.subject).isEqualTo("Your week on PlayInChess: 5 games, +14 rating")
        assertThat(email.variables)
            .containsEntry("nickname", "zugzwang_zoe")
            .containsEntry("weekLabel", "Nov 9 – Nov 15, 2026")
            .containsEntry("played", 5)
            .containsEntry("wins", 3)
            .containsEntry("losses", 1)
            .containsEntry("draws", 1)
            .containsEntry("rating", 1514)
            .containsEntry("ratingChange", "+14")
            .containsEntry("net", "+\$12.50")
            .containsEntry("ctaUrl", "https://playinchess.com/")
            .containsEntry("settingsUrl", "https://playinchess.com/settings")
        verify(deliveries).claim(eq(ZOE), nn(eq(week)), nn(eq(Date.from(now))))
    }

    @Test
    fun `a losing week reads as a loss, not as winnings`() {
        player(zoe())
        given(games.summaryBetween(anyLong(), nn(any(Instant::class.java)), nn(any(Instant::class.java))))
            .willReturn(GamePeriodSummary(played = 2, wins = 0, losses = 2, draws = 0, ratingDelta = -9, net = BigDecimal("-4")))

        service.sendTo(ZOE, week, now)

        assertThat(sentEmail().variables)
            .containsEntry("ratingChange", "-9")
            .containsEntry("net", "-\$4")
    }

    @Test
    fun `a player with no games but an event coming up is told about the event`() {
        player(zoe())
        given(tournaments.upcomingFor(eq(ZOE), nn(eq(now)), nn(eq(Instant.parse("2026-11-23T08:00:00Z"))), eq(5)))
            .willReturn(
                listOf(
                    UpcomingTournament(
                        id = "t1",
                        name = "Friday Blitz Arena",
                        startsAt = Instant.parse("2026-11-20T18:00:00Z"),
                        prizeFund = BigDecimal("250"),
                    ),
                ),
            )

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.SENT)

        val email = sentEmail()

        assertThat(email.subject).isEqualTo("Your week on PlayInChess")
        assertThat(email.variables).containsEntry("played", 0)

        @Suppress("UNCHECKED_CAST")
        val lines = email.variables["tournaments"] as List<WeeklyDigestTournamentLine>

        assertThat(lines.single().name).isEqualTo("Friday Blitz Arena")
        assertThat(lines.single().startsAt).isEqualTo("Fri, Nov 20 · 18:00 UTC")
        assertThat(lines.single().prizeFund).isEqualTo("\$250 prize fund")
        assertThat(lines.single().url).isEqualTo("https://playinchess.com/tournament/t1")
    }

    @Test
    fun `a player with no games and nothing coming up is sent nothing and the week stays unclaimed`() {
        player(zoe())

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOTHING_TO_SAY)
        verify(events, never()).publishEvent(nn(any()))
        verify(deliveries, never()).claim(anyLong(), nn(any(LocalDate::class.java)), nn(any(Date::class.java)))
    }

    @Test
    fun `a week already sent to the player is not sent again`() {
        player(zoe())
        playedThisWeek()
        given(deliveries.claim(anyLong(), nn(any(LocalDate::class.java)), nn(any(Date::class.java)))).willReturn(0)

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.ALREADY_SENT)
        verify(events, never()).publishEvent(nn(any()))
    }

    @Test
    fun `a closed account is not mailed`() {
        player(zoe().copyOf(enabled = false))
        playedThisWeek()

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
        verify(events, never()).publishEvent(nn(any()))
    }

    @Test
    fun `an address never confirmed is not mailed`() {
        player(zoe().copyOf(emailConfirmedAt = null))
        playedThisWeek()

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
    }

    @Test
    fun `a wallet account's made-up address is not mailed`() {
        player(zoe().copyOf(provider = AuthProvider.WALLET, email = "0xabc@wallet.playchess2earn.invalid"))
        playedThisWeek()

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
    }

    @Test
    fun `a Telegram account's made-up address is not mailed`() {
        player(zoe().copyOf(provider = AuthProvider.TELEGRAM, email = "424242@telegram.playinchess.invalid"))
        playedThisWeek()

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
    }

    @Test
    fun `an account the platform runs for itself is not mailed`() {
        player(zoe().copyOf(roles = listOf(UserRole.USER, UserRole.SERVICE)))
        playedThisWeek()

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
    }

    @Test
    fun `a player who turned the digest off since the list was read is not mailed`() {
        player(zoe())
        playedThisWeek()
        given(settings.findByUserId(ZOE)).willReturn(UserSettings(userId = ZOE, weeklyDigest = false))

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
    }

    @Test
    fun `an account that no longer exists is not mailed`() {
        given(users.findById(ZOE)).willReturn(Optional.empty())

        assertThat(service.sendTo(ZOE, week, now)).isEqualTo(WeeklyDigestOutcome.NOT_ELIGIBLE)
    }

    // ---------------------------------------------------------------- fixtures

    private fun playedThisWeek() {
        given(games.summaryBetween(anyLong(), nn(any(Instant::class.java)), nn(any(Instant::class.java))))
            .willReturn(GamePeriodSummary(played = 1, wins = 1, losses = 0, draws = 0, ratingDelta = 0, net = BigDecimal.ZERO))
    }

    private fun player(user: User) {
        given(users.findById(user.id!!)).willReturn(Optional.of(user))
    }

    private fun sentEmail(): com.playchess2earn.chess.email.EmailDto {
        val captor = ArgumentCaptor.forClass(SendEmailEvent::class.java)

        verify(events).publishEvent(nn(captor.capture()))

        return captor.value.email
    }

    private fun zoe() =
        User(
            id = ZOE,
            email = "zoe@example.com",
            nickname = "zugzwang_zoe",
            roles = listOf(UserRole.USER),
            enabled = true,
            emailConfirmedAt = Date.from(Instant.parse("2026-10-01T00:00:00Z")),
            rating = 1514,
            provider = AuthProvider.LOCAL,
        )

    @Suppress("LongParameterList")
    private fun User.copyOf(
        enabled: Boolean = this.enabled,
        emailConfirmedAt: Date? = this.emailConfirmedAt,
        provider: AuthProvider? = this.provider,
        email: String = this.email,
        roles: List<UserRole> = this.roles,
    ) = User(
        id = id,
        email = email,
        nickname = nickname,
        roles = roles,
        enabled = enabled,
        emailConfirmedAt = emailConfirmedAt,
        rating = rating,
        provider = provider,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val ZOE = 11L
    }
}
