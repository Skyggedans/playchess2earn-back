package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentPlayerPrize
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The winner badges a player's public profile shows (EG-763).
 *
 * A badge is a paid place on an event one of a brand's campaigns holds, shown
 * only once the player has agreed to that brand's WINNER_BADGE consent and
 * only while it stands — the consent is what lets the brand put the player's
 * nickname, avatar and placing on a badge at all. The brand's page must be
 * public too: the badge names the brand and links to it.
 */
class UserWinnerBadgeAdapterTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var consents: FakeSponsorConsentRepository
    private lateinit var adapter: UserWinnerBadgeAdapter

    private val prizePlaces = mutableMapOf<Pair<String, Long>, TournamentPlayerPrize>()
    private val endings = mutableMapOf<String, Instant>()

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        campaigns = FakeSponsorCampaignRepository()
        campaignEvents = FakeSponsorCampaignEventRepository()
        consents = FakeSponsorConsentRepository()

        val tournaments = mock(TournamentQueryService::class.java)

        doAnswer { invocation -> prizePlaces[invocation.arguments[0] as String to invocation.arguments[1] as Long] }
            .`when`(tournaments)
            .prizePlaceOf(anyString(), anyLong())

        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            (invocation.arguments[0] as Collection<String>).mapNotNull { id -> endings[id]?.let { row(id, it) } }
        }.`when`(tournaments)
            .rowsByIds(anyCollection())

        adapter = UserWinnerBadgeAdapter(consents, sponsors, campaignEvents, tournaments)
    }

    private fun brand(
        slug: String,
        status: SponsorStatus = SponsorStatus.VERIFIED,
    ): Sponsor = sponsors.save(
        Sponsor(
            slug = slug,
            name = slug.uppercase(),
            status = status,
            logoUrl = "https://cdn.example.com/$slug.png",
            accent = "#c9d645",
        ),
    )

    private fun event(
        sponsor: Sponsor,
        tournamentId: String,
        endsAt: Instant = Instant.parse("2026-10-01T12:00:00Z"),
    ) {
        val campaign = campaigns.save(
            SponsorCampaign(sponsor = sponsor, name = "Autumn", status = SponsorCampaignStatus.LIVE, fundedAt = Date()),
        )

        campaignEvents.save(SponsorCampaignEvent(campaign = campaign, tournamentId = tournamentId))
        endings[tournamentId] = endsAt
    }

    private fun won(
        tournamentId: String,
        userId: Long,
        place: Int,
    ) {
        prizePlaces[tournamentId to userId] = TournamentPlayerPrize(place = place, prize = BigDecimal("100"))
    }

    private fun agree(
        userId: Long,
        sponsor: Sponsor,
        purpose: SponsorConsentPurpose = SponsorConsentPurpose.WINNER_BADGE,
        withdrawnAt: Date? = null,
    ) {
        consents.save(
            SponsorConsent(
                userId = userId,
                sponsorId = sponsor.id!!,
                purpose = purpose,
                shares = purpose.shares,
                text = "You agree",
                textVersion = "2026-11-16",
                withdrawnAt = withdrawnAt,
            ),
        )
    }

    private fun row(
        id: String,
        endsAt: Instant,
    ) = SponsorTournamentRow(
        id = id,
        name = "Arena $id",
        slug = id,
        speed = Speed.BLITZ,
        timeBaseMs = 180_000,
        timeIncrementMs = 2_000,
        startsAt = endsAt.minusSeconds(3_600),
        endsAt = endsAt,
        status = TournamentStatus.COMPLETED,
        youth = false,
        eventClass = EventClass.CASUAL,
        entrants = 8,
        pool = BigDecimal("500"),
        sponsorBoost = BigDecimal("500"),
        winnerNickname = null,
        winnerAvatarUrl = null,
    )

    @Test
    fun `a prize winner who agreed to the brand's winner badge must be shown it, with the brand, the place and when it was won`() {
        val nordwing = brand("nordwing")
        val endsAt = Instant.parse("2026-10-01T12:00:00Z")

        event(nordwing, "t1", endsAt)
        won("t1", 7L, place = 1)
        agree(7L, nordwing)

        val badges = adapter.winnerBadgesFor(7L)

        assertThat(badges).hasSize(1)

        val badge = badges.single()

        assertThat(badge.sponsorId).isEqualTo(nordwing.id)
        assertThat(badge.sponsorSlug).isEqualTo("nordwing")
        assertThat(badge.sponsorName).isEqualTo("NORDWING")
        assertThat(badge.logoUrl).isEqualTo("https://cdn.example.com/nordwing.png")
        assertThat(badge.accent).isEqualTo("#c9d645")
        assertThat(badge.place).isEqualTo(1)
        assertThat(badge.wonAt).isEqualTo(endsAt.toEpochMilli())
    }

    @Test
    fun `every paid place in the brand's events must be a badge of its own, the latest first`() {
        val nordwing = brand("nordwing")

        event(nordwing, "spring", Instant.parse("2026-04-01T12:00:00Z"))
        event(nordwing, "autumn", Instant.parse("2026-10-01T12:00:00Z"))
        event(nordwing, "unplaced", Instant.parse("2026-11-01T12:00:00Z"))
        won("spring", 7L, place = 1)
        won("autumn", 7L, place = 3)
        agree(7L, nordwing)

        assertThat(adapter.winnerBadgesFor(7L).map { it.place }).containsExactly(3, 1)
    }

    @Test
    fun `a prize winner who never agreed, or took it back, must be shown no badge`() {
        val nordwing = brand("nordwing")
        val aurora = brand("aurora")

        event(nordwing, "t1")
        event(aurora, "t2")
        won("t1", 7L, place = 1)
        won("t2", 7L, place = 1)
        agree(7L, aurora, withdrawnAt = Date())

        assertThat(adapter.winnerBadgesFor(7L)).isEmpty()
    }

    @Test
    fun `agreeing to be named in media must not put the player on a badge`() {
        val nordwing = brand("nordwing")

        event(nordwing, "t1")
        won("t1", 7L, place = 1)
        agree(7L, nordwing, purpose = SponsorConsentPurpose.NAME_IN_MEDIA)

        assertThat(adapter.winnerBadgesFor(7L)).isEmpty()
    }

    @Test
    fun `a consent for one brand must never show a win in another brand's event`() {
        val nordwing = brand("nordwing")
        val aurora = brand("aurora")

        event(nordwing, "t1")
        event(aurora, "t2")
        won("t2", 7L, place = 1)
        agree(7L, nordwing)

        assertThat(adapter.winnerBadgesFor(7L)).isEmpty()
    }

    @Test
    fun `a brand the world cannot see must never be named on a badge`() {
        listOf(
            SponsorStatus.DRAFT,
            SponsorStatus.PENDING_REVIEW,
            SponsorStatus.REJECTED,
            SponsorStatus.CLOSED,
        ).forEach { status ->
            val hidden = brand(status.name.lowercase(), status)
            val id = "t-${status.name}"

            event(hidden, id)
            won(id, 7L, place = 1)
            agree(7L, hidden)
        }

        assertThat(adapter.winnerBadgesFor(7L)).isEmpty()
    }

    @Test
    fun `another player's win must never be shown on this player's badges`() {
        val nordwing = brand("nordwing")

        event(nordwing, "t1")
        won("t1", 8L, place = 1)
        agree(7L, nordwing)
        agree(8L, nordwing)

        assertThat(adapter.winnerBadgesFor(7L)).isEmpty()
        assertThat(adapter.winnerBadgesFor(8L)).hasSize(1)
    }
}
