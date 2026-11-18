package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal

/**
 * The impressions, clicks and click-through rate on a brand's dashboard
 * (EG-785), as the beacon's totals put them there.
 */
class SponsorDashboardBeaconTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private val beacons = mock(SponsorBeaconService::class.java)
    private lateinit var service: SponsorQueryService
    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))
        members.save(SponsorMember(sponsor = brand, user = testUser(7), role = SponsorRole.OWNER, isBilling = true))

        service =
            SponsorQueryService(
                guard = SponsorGuard(sponsors, members),
                mapper = SponsorMapper(),
                memberRepository = members,
                settlementRepository = FakeSponsorSettlementRepository(),
                tournamentQueryService = mock(TournamentQueryService::class.java),
                properties = SponsorProperties(),
                moneyProperties = MoneyProperties(),
                analyticsService = mock(SponsorAnalyticsService::class.java),
                userSettingsRepository = FakeUserSettingsRepository(),
                beaconService = beacons,
            )
    }

    @Test
    fun `the dashboard carries the impressions, the clicks and the rate between them`() {
        given(beacons.totals(brand.id!!)).willReturn(SponsorBeaconTotals(impressions = 1000, clicks = 31))

        val dashboard = service.dashboard("nordwing", 7)

        assertThat(dashboard.impressions).isEqualTo(1000)
        assertThat(dashboard.clicks).isEqualTo(31)
        assertThat(dashboard.clickThroughRate).isEqualByComparingTo(BigDecimal("0.031"))
        assertThat(dashboard.reasonNoRate).isNull()
    }

    @Test
    fun `before the first impression there is no rate, and the reason says why`() {
        given(beacons.totals(brand.id!!)).willReturn(SponsorBeaconTotals(impressions = 0, clicks = 0))

        val dashboard = service.dashboard("nordwing", 7)

        assertThat(dashboard.impressions).isZero()
        assertThat(dashboard.clickThroughRate).isNull()
        assertThat(dashboard.reasonNoRate).isNotBlank()
    }
}
