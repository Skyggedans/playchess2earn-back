package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The fields the tournament page could not draw before, tested where they are
 * decided rather than where they are rendered.
 *
 * `config()` and `toMeDto()` are both pure given their inputs, so neither test
 * needs a database — which is the point: these are the numbers a client would
 * otherwise have to guess, and a guess that drifts should fail here.
 */
class TournamentAuditFieldsTest {
    // --------------------------------------------------------------- config

    @Test
    fun configPublishesTheRakeAndSplitTheServerWillActuallyApply() {
        val config = service(TournamentProperties(defaultRakeBps = 1200, defaultSplitBps = "5000,3000,2000")).config()

        assertThat(config.rakeBps).isEqualTo(1200)
        assertThat(config.splitBps).containsExactly(5000, 3000, 2000)
    }

    @Test
    fun configPublishesTheGatesTheFormDrawsItsSliderAndChipsFrom() {
        val config = service(
            TournamentProperties(ratingGateMin = 800, ratingGateMax = 2600, reputationLevels = listOf(0, 40, 90)),
        ).config()

        assertThat(config.ratingMin).isEqualTo(800)
        assertThat(config.ratingMax).isEqualTo(2600)
        assertThat(config.reputationLevels).containsExactly(0, 40, 90)
    }

    @Test
    fun moneyIsOffUnlessBothSwitchesAreOn() {
        // The same conjunction create() applies, which is the whole reason the
        // wizard is allowed to trust this flag.
        assertThat(service(TournamentProperties(paidEnabled = true), isMoneyEnforced = true).config().paidEnabled)
            .isTrue()
        assertThat(service(TournamentProperties(paidEnabled = true), isMoneyEnforced = false).config().paidEnabled)
            .isFalse()
        assertThat(service(TournamentProperties(paidEnabled = false), isMoneyEnforced = true).config().paidEnabled)
            .isFalse()
    }

    // ------------------------------------------------------------ rank delta

    @Test
    fun climbingTheTableReadsAsAPositiveDelta() {
        // 8th before the game, 6th after it — two places gained, not two lost.
        val me = mapper().toMeDto(player(previousRank = 8, isStarted = true), rank = 6, pointsToPrizeZone = null, prizeChance = null, prizeChanceIfWin = null)

        assertThat(me.rankDelta).isEqualTo(2)
    }

    @Test
    fun slippingDownTheTableReadsAsANegativeDelta() {
        val me = mapper().toMeDto(player(previousRank = 3, isStarted = true), rank = 7, pointsToPrizeZone = null, prizeChance = null, prizeChanceIfWin = null)

        assertThat(me.rankDelta).isEqualTo(-4)
    }

    @Test
    fun thereIsNoDeltaBeforeTheFirstGameFinishes() {
        val me = mapper().toMeDto(player(previousRank = null, isStarted = true), rank = 6, pointsToPrizeZone = null, prizeChance = null, prizeChanceIfWin = null)

        assertThat(me.rankDelta).isNull()
    }

    @Test
    fun thereIsNoDeltaBeforeTheTournamentStarts() {
        // Ahead of the start the number on screen is a seed, not a rank, so
        // nothing has moved and a delta would be meaningless.
        val me = mapper().toMeDto(player(previousRank = 8, isStarted = false), rank = 6, pointsToPrizeZone = null, prizeChance = null, prizeChanceIfWin = null)

        assertThat(me.rankDelta).isNull()
        assertThat(me.seed).isEqualTo(6)
        assertThat(me.rank).isNull()
    }

    // ------------------------------------------------------------- following

    @Test
    fun theStandingsRowCarriesTheViewersFollowEdge() {
        val followed = mapper().toStandingDto(
            player = player(previousRank = null, isStarted = true),
            rank = 4,
            lastScores = emptyList(),
            prize = BigDecimal.ZERO,
            viewerId = 99L,
            isFollowing = true,
        )

        assertThat(followed.following).isTrue()
        assertThat(followed.me).isFalse()
    }

    // ------------------------------------------------------------- fixtures

    private fun mapper() = TournamentMapper()

    private fun service(
        properties: TournamentProperties,
        isMoneyEnforced: Boolean = false,
    ) = TournamentService(
        mock(TournamentRepository::class.java),
        mock(TournamentPlayerRepository::class.java),
        mock(TournamentReminderRepository::class.java),
        mock(TournamentEntrantResolver::class.java),
        mock(MoneyService::class.java),
        mock(ResponsibleGuard::class.java),
        MoneyProperties(enforce = isMoneyEnforced),
        properties,
        mock(TournamentGuard::class.java),
        mock(TournamentSettlementService::class.java),
        mock(SponsorPort::class.java),
    )

    private fun player(
        previousRank: Int?,
        isStarted: Boolean,
    ): TournamentPlayer {
        val now = Instant.parse("2026-08-03T18:00:00Z")

        val organizer = User(
            id = 1L,
            email = "organizer@example.com",
            nickname = "organizer",
            roles = listOf(UserRole.USER),
        )

        val tournament = Tournament(
            name = "Scandinavian Defence Rapid",
            slug = "sdr7k2p",
            organizer = organizer,
            startsAt = now,
            endsAt = now.plus(Duration.ofMinutes(45)),
            durationMins = 45,
            status = if (isStarted) TournamentStatus.RUNNING else TournamentStatus.SCHEDULED,
        )

        return TournamentPlayer(
            id = 7L,
            tournament = tournament,
            user = User(
                id = 42L,
                email = "player@example.com",
                nickname = "grasevandir",
                roles = listOf(UserRole.USER),
            ),
            previousRank = previousRank,
        )
    }
}
