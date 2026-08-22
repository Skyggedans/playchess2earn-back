package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import java.time.LocalDate

/**
 * The two things about a brand page that genuinely happened.
 *
 * What is asserted here is as much about what is *not* counted: there is no
 * impressions figure and no rate, because nothing counts a render.
 */
class SponsorAnalyticsServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var visits: FakeSponsorVisitRepository
    private lateinit var service: SponsorAnalyticsService
    private var sponsorId = 0L

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        visits = FakeSponsorVisitRepository()
        service = SponsorAnalyticsService(sponsors, visits, SponsorProperties())

        sponsorId = sponsors
            .save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))
            .id!!
    }

    private fun request(ip: String = "203.0.113.7", agent: String = "Firefox") =
        MockHttpServletRequest().apply {
            remoteAddr = ip
            addHeader("User-Agent", agent)
        }

    @Test
    fun `an open is counted once per device per day`() {
        service.record("nordwing", SponsorVisitKind.PAGE, request())
        service.record("nordwing", SponsorVisitKind.PAGE, request())

        assertThat(service.pageOpens(sponsorId)).isEqualTo(1)
    }

    @Test
    fun `a different device on the same day is a second open`() {
        service.record("nordwing", SponsorVisitKind.PAGE, request(agent = "Firefox"))
        service.record("nordwing", SponsorVisitKind.PAGE, request(agent = "Safari"))

        assertThat(service.pageOpens(sponsorId)).isEqualTo(2)
    }

    @Test
    fun `a copy of the code is counted apart from an open`() {
        service.record("nordwing", SponsorVisitKind.PAGE, request())
        service.record("nordwing", SponsorVisitKind.PERK_COPY, request())

        assertThat(service.pageOpens(sponsorId)).isEqualTo(1)
        assertThat(service.perkCopies(sponsorId)).isEqualTo(1)
    }

    @Test
    fun `nothing is stored for a brand that is not public`() {
        sponsors.save(Sponsor(slug = "hidden", name = "Hidden", status = SponsorStatus.DRAFT))

        service.record("hidden", SponsorVisitKind.PAGE, request())

        assertThat(visits.all()).isEmpty()
    }

    @Test
    fun `an unknown slug is silently ignored rather than refused`() {
        // The endpoint answers 204 either way, so the slug space cannot be
        // probed for which brands are negotiating with us.
        service.record("nope", SponsorVisitKind.PAGE, request())

        assertThat(visits.all()).isEmpty()
    }

    @Test
    fun `no raw address is kept, only a salted digest of one`() {
        service.record("nordwing", SponsorVisitKind.PAGE, request(ip = "203.0.113.7"))

        val stored = visits.all().single().visitorKey

        assertThat(stored).doesNotContain("203.0.113.7")
        assertThat(stored).hasSize(64)
    }

    @Test
    fun `the salt actually changes the key`() {
        val other = SponsorAnalyticsService(
            sponsors,
            FakeSponsorVisitRepository(),
            SponsorProperties(visitorKeySalt = "something-else"),
        )

        service.record("nordwing", SponsorVisitKind.PAGE, request())
        other.record("nordwing", SponsorVisitKind.PAGE, request())

        assertThat(visits.all()).hasSize(1)
    }

    @Test
    fun `the chart fills a quiet day with zero rather than skipping it`() {
        // A chart that omits an empty day draws a lie about which day was which.
        service.record("nordwing", SponsorVisitKind.PAGE, request())

        val week = service.dailyOpens(sponsorId)

        assertThat(week).hasSize(7)
        assertThat(week.dropLast(1)).allSatisfy({ assertThat(it).isZero() })
        assertThat(week.last()).isEqualTo(1)
    }

    @Test
    fun `yesterday's visitor counts again today`() {
        // Dedup is per day, not for ever: a lifetime key would flatten every
        // bar after the first to zero.
        visits.save(
            SponsorVisit(
                sponsorId = sponsorId,
                kind = SponsorVisitKind.PAGE,
                visitorKey = "whatever",
                day = LocalDate.now().minusDays(1),
            ),
        )

        service.record("nordwing", SponsorVisitKind.PAGE, request())

        assertThat(service.pageOpens(sponsorId)).isEqualTo(2)
    }
}
