package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.tournament.SponsorFundingRefusal
import com.playchess2earn.chess.tournament.SponsorFundingResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal

/**
 * The one question `tournament` asks about a brand, and the three answers a
 * refusal can carry.
 *
 * Five things can go wrong on the way to a funding and they collapse to three
 * reasons on purpose: anything about the brand's own state, or the caller's
 * standing with it, is `NOT_ALLOWED` — telling a stranger that a brand exists
 * but is unverified, or that they are a member but the wrong kind, is an
 * oracle. Nobody to bill and a campaign that is not running are different
 * screens with different remedies, so those two keep their own reason.
 */
class SponsorTournamentAdapterTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: SponsorCampaignService

    private val owner = testUser(1, "m.lindqvist")
    private val finance = testUser(2, "k.moller")
    private val analyst = testUser(3, "j.berg")

    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = mock(SponsorCampaignService::class.java)

        brand = sponsors.save(
            Sponsor(slug = "nordwing", name = "NORDWING", accent = "#c9d645", status = SponsorStatus.VERIFIED),
        )
        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER))
        members.save(SponsorMember(sponsor = brand, user = finance, role = SponsorRole.FINANCE, isBilling = true))
        members.save(SponsorMember(sponsor = brand, user = analyst, role = SponsorRole.ANALYST))
    }

    private fun adapter(
        sponsorEnforce: Boolean = true,
        moneyEnforce: Boolean = true,
    ) = SponsorTournamentAdapter(
        sponsors,
        members,
        SponsorProperties(
            enforce = sponsorEnforce,
            minEventBoost = BigDecimal("50"),
            maxEventBoost = BigDecimal("900"),
        ),
        MoneyProperties(enforce = moneyEnforce),
        campaigns,
    )

    @Test
    fun aSpenderOfAVerifiedBrandGetsTheKitAndTheBillingMember() {
        val result = adapter().resolveFunding(brand.id!!, campaignId = null, actorUserId = owner.id!!)

        assertThat(result).isInstanceOf(SponsorFundingResult.Funded::class.java)

        val funding = (result as SponsorFundingResult.Funded).funding

        assertThat(funding.sponsorId).isEqualTo(brand.id)
        assertThat(funding.slug).isEqualTo("nordwing")
        assertThat(funding.name).isEqualTo("NORDWING")
        assertThat(funding.accent).isEqualTo("#c9d645")
        // The finance member is billed, not the owner who is creating the event.
        assertThat(funding.funder.id).isEqualTo(finance.id)
        assertThat(funding.minBoostUsd).isEqualByComparingTo("50")
        assertThat(funding.maxBoostUsd).isEqualByComparingTo("900")
        assertThat(funding.campaignId).isNull()
        assertThat(funding.remainingCampaignBudget).isNull()
        assertThat(funding.moneyAllowed).isTrue()
    }

    @Test
    fun moneyIsAllowedOnlyWhenBothSwitchesAreOn() {
        fun moneyAllowed(sponsorEnforce: Boolean, moneyEnforce: Boolean): Boolean {
            val result = adapter(sponsorEnforce, moneyEnforce).resolveFunding(brand.id!!, null, owner.id!!)

            return (result as SponsorFundingResult.Funded).funding.moneyAllowed
        }

        assertThat(moneyAllowed(sponsorEnforce = true, moneyEnforce = false)).isFalse()
        assertThat(moneyAllowed(sponsorEnforce = false, moneyEnforce = true)).isFalse()
        assertThat(moneyAllowed(sponsorEnforce = true, moneyEnforce = true)).isTrue()
    }

    @Test
    fun aBrandsWordsAreReadAsTheyStandToday() {
        sponsors.save(
            Sponsor(
                id = brand.id,
                slug = "nordwing",
                name = "NORDWING",
                about = "Nordic routes, chess on board.",
                accent = "#c9d645",
                status = SponsorStatus.VERIFIED,
            ),
        )

        assertThat(adapter().aboutOf(brand.id!!)).isEqualTo("Nordic routes, chess on board.")
    }

    @Test
    fun aBrandThatWroteNothingHasNoWordsToShow() {
        // The fixture brand never wrote an about; a blank one counts as none too.
        assertThat(adapter().aboutOf(brand.id!!)).isNull()

        sponsors.save(
            Sponsor(id = brand.id, slug = "nordwing", name = "NORDWING", about = "   ", status = SponsorStatus.VERIFIED),
        )

        assertThat(adapter().aboutOf(brand.id!!)).isNull()
        assertThat(adapter().aboutOf(999L)).isNull()
    }

    @Test
    fun anUnknownBrandIsNotAllowed() {
        assertThat(adapter().resolveFunding(sponsorId = 999L, campaignId = null, actorUserId = owner.id!!))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aBrandThatCannotSpendIsNotAllowedRatherThanDescribed() {
        // A draft brand and a missing brand answer the same way: the reason
        // must not tell a caller which of the two they hit.
        val draft = sponsors.save(Sponsor(slug = "draftco", name = "DRAFTCO", status = SponsorStatus.DRAFT))
        members.save(SponsorMember(sponsor = draft, user = owner, role = SponsorRole.OWNER, isBilling = true))

        assertThat(adapter().resolveFunding(draft.id!!, null, owner.id!!))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aStrangerIsNotAllowed() {
        assertThat(adapter().resolveFunding(brand.id!!, null, actorUserId = 404L))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aMemberWhoCannotSpendIsNotAllowed() {
        assertThat(adapter().resolveFunding(brand.id!!, null, analyst.id!!))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NOT_ALLOWED))
    }

    @Test
    fun aBrandWithNobodyToBillIsRefusedForThat() {
        val unbilled = sponsors.save(Sponsor(slug = "acme", name = "ACME", status = SponsorStatus.VERIFIED))
        members.save(SponsorMember(sponsor = unbilled, user = owner, role = SponsorRole.OWNER))

        assertThat(adapter().resolveFunding(unbilled.id!!, null, owner.id!!))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.NO_BILLING_MEMBER))
    }

    @Test
    fun aCampaignTheServiceDoesNotVouchForIsRefusedAsNotLive() {
        // `remainingBudget` answers null for a campaign that is another brand's
        // as well as for one that is not running; both are "no campaign to
        // fund from", and the request is refused rather than funded outside it.
        given(campaigns.remainingBudget(brand.id!!, 7L)).willReturn(null)

        assertThat(adapter().resolveFunding(brand.id!!, campaignId = 7L, actorUserId = owner.id!!))
            .isEqualTo(SponsorFundingResult.Refused(SponsorFundingRefusal.CAMPAIGN_NOT_LIVE))
    }

    @Test
    fun aLiveCampaignRidesOnTheFundingWithWhatItHasLeft() {
        given(campaigns.remainingBudget(brand.id!!, 7L)).willReturn(BigDecimal("1200"))

        val result = adapter().resolveFunding(brand.id!!, campaignId = 7L, actorUserId = owner.id!!)
        val funding = (result as SponsorFundingResult.Funded).funding

        assertThat(funding.campaignId).isEqualTo(7L)
        assertThat(funding.remainingCampaignBudget).isEqualByComparingTo("1200")
    }
}
