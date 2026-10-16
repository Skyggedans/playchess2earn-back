package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.util.Date

/**
 * Recording what a settled tournament did with a brand's contribution.
 *
 * The listener is bookkeeping downstream of money that has already moved, so
 * the properties worth pinning are all about not corrupting the record: not
 * writing twice, not inventing a "sponsor since" date, and surviving a brand
 * that has since been deleted, and booking a campaign's money only where the
 * campaign put some in.
 */
class SponsorSettlementListenerTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var settlements: FakeSponsorSettlementRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var campaignService: SponsorCampaignService
    private lateinit var listener: SponsorSettlementListener

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        settlements = FakeSponsorSettlementRepository()
        campaigns = FakeSponsorCampaignRepository()
        campaignEvents = FakeSponsorCampaignEventRepository()
        campaignService = mock(SponsorCampaignService::class.java)

        listener = SponsorSettlementListener(
            sponsorRepository = sponsors,
            settlementRepository = settlements,
            campaignRepository = campaigns,
            campaignEventRepository = campaignEvents,
            campaignService = campaignService,
        )
    }

    private fun brand(sponsorSince: Date? = null): Sponsor =
        sponsors.save(
            Sponsor(
                slug = "nordwing",
                name = "NORDWING",
                status = SponsorStatus.VERIFIED,
                sponsorSince = sponsorSince,
            ),
        )

    private fun event(
        sponsorId: Long,
        tournamentId: String = "t1",
        promised: String = "500.00",
        paid: String = "400.00",
        refunded: String = "100.00",
    ) = TournamentSponsorSettledEvent(
        tournamentId = tournamentId,
        sponsorId = sponsorId,
        sponsorSlug = "nordwing",
        sponsorName = "NORDWING",
        funderUserId = 77L,
        boostPromised = BigDecimal(promised),
        boostPaid = BigDecimal(paid),
        boostRefunded = BigDecimal(refunded),
    )

    @Test
    fun `the receipt keeps promised, paid and refunded apart`() {
        val sponsor = brand()

        listener.onTournamentSponsorSettled(event(sponsor.id!!))

        val receipt = settlements.all().single()

        assertThat(receipt.boostPromised).isEqualByComparingTo("500.00")
        assertThat(receipt.boostPaid).isEqualByComparingTo("400.00")
        assertThat(receipt.boostRefunded).isEqualByComparingTo("100.00")
        assertThat(receipt.funderUserId).isEqualTo(77L)
    }

    @Test
    fun `a replayed event does not write a second receipt`() {
        // Events re-publish. A second receipt would double every figure the
        // brand's dashboard shows.
        val sponsorId = brand().id!!

        listener.onTournamentSponsorSettled(event(sponsorId))
        listener.onTournamentSponsorSettled(event(sponsorId))

        assertThat(settlements.all()).hasSize(1)
    }

    @Test
    fun `a second event for a different tournament is recorded`() {
        val sponsorId = brand().id!!

        listener.onTournamentSponsorSettled(event(sponsorId, tournamentId = "t1"))
        listener.onTournamentSponsorSettled(event(sponsorId, tournamentId = "t2"))

        assertThat(settlements.all().map { it.tournamentId }).containsExactly("t1", "t2")
    }

    @Test
    fun `the brand has been a sponsor since the first event it actually funded`() {
        // Not since the day it filled in a form.
        val sponsor = brand()

        listener.onTournamentSponsorSettled(event(sponsor.id!!))

        assertThat(sponsors.findBySlug("nordwing")?.sponsorSince).isNotNull()
    }

    @Test
    fun `an event that paid the brand's money back does not make it a sponsor`() {
        val sponsor = brand()

        listener.onTournamentSponsorSettled(event(sponsor.id!!, paid = "0.00", refunded = "500.00"))

        assertThat(sponsors.findBySlug("nordwing")?.sponsorSince).isNull()
        // The receipt is still written: the brand needs to see the money came back.
        assertThat(settlements.all()).hasSize(1)
    }

    @Test
    fun `a brand that has already been sponsoring keeps its original date`() {
        val original = Date(1_700_000_000_000)
        val sponsor = brand(sponsorSince = original)

        listener.onTournamentSponsorSettled(event(sponsor.id!!))

        assertThat(sponsors.findBySlug("nordwing")?.sponsorSince).isEqualTo(original)
    }

    @Test
    fun `an event naming a brand that is gone is logged rather than thrown`() {
        // Bookkeeping must not be able to break anything: the money has already
        // moved by the time this runs.
        listener.onTournamentSponsorSettled(event(sponsorId = 999L))

        assertThat(settlements.all()).isEmpty()
    }

    @Test
    fun `an event a campaign boosted books what it paid and what came back on the event and the campaign`() {
        val sponsor = brand()
        val campaign = liveCampaign(sponsor)

        campaignEvents.save(SponsorCampaignEvent(campaign = campaign, tournamentId = "t1", boost = BigDecimal("500.00")))

        listener.onTournamentSponsorSettled(event(sponsor.id!!))

        val attached = campaignEvents.findByTournamentId("t1")!!
        val after = campaigns.findById(campaign.id!!).get()

        assertThat(settlements.all().single().campaignId).isEqualTo(campaign.id)
        assertThat(attached.paidAmount).isEqualByComparingTo("400.00")
        assertThat(attached.refundedAmount).isEqualByComparingTo("100.00")
        assertThat(after.spentBoost).isEqualByComparingTo("400.00")
        assertThat(after.refundedBoost).isEqualByComparingTo("100.00")
        verify(campaignService).completeIfSettled(campaign.id!!)
    }

    @Test
    fun `an event attached at no boost gets its receipt and books nothing, and the campaign is still asked whether it is over`() {
        // Attached from the campaign builder (EG-605): in the campaign at no
        // boost, while its own money settles as it always did. Booked onto the
        // row, paid plus refunded would pass the zero the campaign promised,
        // ck_sponsor_campaign_events_settled would refuse it, the receipt would
        // roll back with it, and the event would dead-letter.
        val sponsor = brand()
        val campaign = liveCampaign(sponsor)

        campaignEvents.save(SponsorCampaignEvent(campaign = campaign, tournamentId = "t1"))

        listener.onTournamentSponsorSettled(event(sponsor.id!!))

        val receipt = settlements.all().single()
        val attached = campaignEvents.findByTournamentId("t1")!!
        val after = campaigns.findById(campaign.id!!).get()

        assertThat(receipt.campaignId).isEqualTo(campaign.id)
        assertThat(receipt.boostPaid).isEqualByComparingTo("400.00")
        assertThat(receipt.boostRefunded).isEqualByComparingTo("100.00")
        assertThat(attached.paidAmount).isEqualByComparingTo("0")
        assertThat(attached.refundedAmount).isEqualByComparingTo("0")
        assertThat(after.spentBoost).isEqualByComparingTo("0")
        assertThat(after.refundedBoost).isEqualByComparingTo("0")
        verify(campaignService).completeIfSettled(campaign.id!!)
    }

    @Test
    fun `the brand's row is locked for the receipt, as for every write to its campaigns`() {
        // Two of a campaign's events settling at once each added their money
        // to the total they had read, and one was lost; what the lock keeps
        // apart is proved against Postgres in SponsorCampaignEventsTest (EG-605).
        val sponsor = brand()

        listener.onTournamentSponsorSettled(event(sponsor.id!!))

        assertThat(sponsors.locked).containsExactly(sponsor.id)
    }

    private fun liveCampaign(sponsor: Sponsor): SponsorCampaign =
        campaigns.save(
            SponsorCampaign(
                sponsor = sponsor,
                name = "Spring arenas",
                status = SponsorCampaignStatus.LIVE,
                prizeBoostBudget = BigDecimal("1000.00"),
                fundedByUserId = 77L,
                fundedAt = Date(),
            ),
        )
}
