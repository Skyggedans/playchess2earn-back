package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The brand's funded events, as its statement reads them (EG-610), against
 * Postgres.
 *
 * The flag worth a test is `mixed`. The ledger keeps one escrow per person per
 * event, so when the brand's billing member is also the organizer with a fund
 * of their own, or an entrant, their release at settlement carries both kinds
 * of money and their charge may book as a tournament loss. The statement
 * cannot split those rows; it has to know to say so.
 */
class TournamentSponsorLedgerLegsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var users: UserRepository

    private lateinit var service: TournamentQueryService
    private lateinit var funder: User
    private lateinit var organizer: User

    @BeforeEach
    fun setUp() {
        funder = users.save(user("eg610legfunder"))
        organizer = users.save(user("eg610legorg"))
        service =
            TournamentQueryService(
                tournaments,
                players,
                mock(TournamentReminderRepository::class.java),
                mock(TournamentPairingRepository::class.java),
                mock(TournamentEntrantResolver::class.java),
                mock(UserRepository::class.java),
                mock(TournamentMapper::class.java),
                mock(TournamentBroadcaster::class.java),
                mock(GameRepository::class.java),
                mock(FollowRepository::class.java),
                mock(GameViewerCountService::class.java),
                mock(TournamentVisitService::class.java),
                mock(UserRatingRepository::class.java),
                mock(RatingHistoryRepository::class.java),
                mock(SponsorBlurbPort::class.java),
            )
    }

    @Test
    fun `a boost funded on somebody else's event is a plain leg on its funder`() {
        val event = event("eg610-plain", name = "Spring Open")

        val leg = service.sponsorLedgerLegs(BRAND, null).single()

        assertThat(leg).isEqualTo(SponsorLedgerLeg(event.id, "Spring Open", funder.id!!, mixed = false))
    }

    @Test
    fun `a funder who organized the event with a fund of their own is mixed`() {
        val event = event("eg610-fund", organizedBy = funder, prizeFund = BigDecimal("20.00"))

        assertThat(service.sponsorLedgerLegs(BRAND, null).single { it.tournamentId == event.id }.mixed).isTrue()
    }

    @Test
    fun `a funder who organized the event without a fund of their own is not`() {
        val event = event("eg610-nofund", organizedBy = funder)

        assertThat(service.sponsorLedgerLegs(BRAND, null).single { it.tournamentId == event.id }.mixed).isFalse()
    }

    @Test
    fun `a funder who entered the event is mixed`() {
        val event = event("eg610-entered")

        players.saveAndFlush(TournamentPlayer(tournament = event, user = funder))

        assertThat(service.sponsorLedgerLegs(BRAND, null).single { it.tournamentId == event.id }.mixed).isTrue()
    }

    @Test
    fun `somebody else entering the event does not make it mixed`() {
        val event = event("eg610-others")

        players.saveAndFlush(TournamentPlayer(tournament = event, user = organizer))

        assertThat(service.sponsorLedgerLegs(BRAND, null).single { it.tournamentId == event.id }.mixed).isFalse()
    }

    @Test
    fun `an event with no funder, and another brand's event, are no legs of this brand`() {
        val funded = event("eg610-funded")

        event("eg610-unfunded", funded = false)
        event("eg610-other-brand", sponsorId = OTHER_BRAND)

        assertThat(service.sponsorLedgerLegs(BRAND, null).map { it.tournamentId }).containsExactly(funded.id)
    }

    @Test
    fun `asked for some events, it answers for those of them that are this brand's`() {
        val asked = event("eg610-asked")
        val other = event("eg610-not-asked")
        val foreign = event("eg610-foreign", sponsorId = OTHER_BRAND)

        val legs = service.sponsorLedgerLegs(BRAND, listOf(asked.id, foreign.id))

        assertThat(legs.map { it.tournamentId }).containsExactly(asked.id).doesNotContain(other.id)
    }

    @Test
    fun `asked for no events, it answers none rather than all of them`() {
        event("eg610-any")

        assertThat(service.sponsorLedgerLegs(BRAND, emptyList())).isEmpty()
    }

    private fun event(
        slug: String,
        name: String = slug,
        organizedBy: User = organizer,
        prizeFund: BigDecimal = BigDecimal.ZERO,
        sponsorId: Long = BRAND,
        funded: Boolean = true,
    ): Tournament {
        val startsAt = Instant.parse("2026-10-20T12:00:00Z")

        return tournaments.saveAndFlush(
            Tournament(
                name = name,
                slug = slug,
                organizer = organizedBy,
                startsAt = startsAt,
                endsAt = startsAt.plus(Duration.ofHours(1)),
                durationMins = 60,
                prizeModel = if (prizeFund > BigDecimal.ZERO) TournamentPrizeModel.FUNDED else TournamentPrizeModel.FREE,
                prizeFund = prizeFund,
                sponsorId = sponsorId,
                sponsorName = "Nordwing",
                sponsorFunderUserId = if (funded) funder.id else null,
                sponsorAmount = BigDecimal("100.00"),
            ),
        )
    }

    private fun user(nickname: String) = User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    private companion object {
        const val BRAND = 610L
        const val OTHER_BRAND = 611L
    }
}
