package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.redis.stubWindowCounter
import com.playchess2earn.chess.sponsor.dto.SponsorBeaconEventDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.math.BigDecimal
import java.time.Duration

/**
 * The sponsor beacon (EG-785), against a Redis that behaves like Redis.
 *
 * The repeat filter's `SET NX` is answered from a real set and the budget's
 * counter from a real map, so a key that leaves out the viewer, the brand, the
 * placement or the kind collides where it must not — a stubbed `true` would
 * pass whatever the key held.
 */
class SponsorBeaconServiceTest {
    private val redis = mock(StringRedisTemplate::class.java)

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, String>

    /** Keys currently held, i.e. an unexpired SET NX. */
    private val held = mutableSetOf<String>()

    /** The window each SET NX asked for. */
    private val windows = mutableListOf<Duration>()

    /** What each rate key currently counts. */
    private val counts = mutableMapOf<String, Long>()

    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var stats: FakeSponsorPlacementStatRepository
    private lateinit var service: SponsorBeaconService
    private var nordwing = 0L
    private var halvard = 0L

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(redis.opsForValue()).willReturn(values)
        given(
            values.setIfAbsent(nn(anyString()), nn(anyString()), nn(any(Duration::class.java))),
        ).willAnswer { invocation ->
            windows += invocation.getArgument<Duration>(2)

            held.add(invocation.getArgument(0))
        }
        stubWindowCounter(redis) { hit -> counts.merge(hit.key, hit.by, Long::plus) }

        sponsors = FakeSponsorRepository()
        stats = FakeSponsorPlacementStatRepository()
        service = service()

        nordwing = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED)).id!!
        halvard = sponsors.save(Sponsor(slug = "halvard", name = "Halvard", status = SponsorStatus.VERIFIED)).id!!
    }

    private fun service(properties: SponsorProperties = SponsorProperties()) =
        SponsorBeaconService(sponsors, stats, SponsorBeaconGate(redis, properties), properties)

    private fun event(
        brand: String = "nordwing",
        placement: String = "tournamentHero",
        kind: String = "impression",
    ) = SponsorBeaconEventDto(brand = brand, placement = placement, kind = kind)

    private fun send(
        vararg events: SponsorBeaconEventDto,
        ip: String = "203.0.113.7",
        agent: String = "Firefox",
    ) = service.record(events.toList(), ip, agent)

    @Test
    fun `an impression lands on the brand's placement for today`() {
        send(event())

        assertThat(stats.all()).singleElement().satisfies({
            assertThat(it.sponsorId).isEqualTo(nordwing)
            assertThat(it.placement).isEqualTo(SponsorBeaconPlacement.TOURNAMENT_HERO)
            assertThat(it.kind).isEqualTo(SponsorBeaconKind.IMPRESSION)
            assertThat(it.total).isEqualTo(1)
        })
    }

    @Test
    fun `the same viewer's repeat inside the window is not a second impression`() {
        send(event())
        send(event())

        assertThat(service.totals(nordwing).impressions).isEqualTo(1)
        assertThat(windows).containsOnly(Duration.ofMinutes(30))
    }

    @Test
    fun `one batch carrying the same impression twice counts it once`() {
        send(event(), event())

        assertThat(service.totals(nordwing).impressions).isEqualTo(1)
    }

    @Test
    fun `another viewer's impression is a second one`() {
        send(event(), agent = "Firefox")
        send(event(), agent = "Safari")
        send(event(), ip = "198.51.100.4")

        assertThat(service.totals(nordwing).impressions).isEqualTo(3)
    }

    @Test
    fun `placements, kinds and brands are counted apart`() {
        send(
            event(),
            event(placement = "lobbyRow"),
            event(kind = "click"),
            event(brand = "halvard"),
        )

        assertThat(service.totals(nordwing)).isEqualTo(SponsorBeaconTotals(impressions = 2, clicks = 1))
        assertThat(service.totals(halvard)).isEqualTo(SponsorBeaconTotals(impressions = 1, clicks = 0))
        assertThat(stats.all()).hasSize(4)
    }

    @Test
    fun `an unknown placement or kind is dropped, not stored`() {
        send(event(placement = "billboard"), event(kind = "hover"))

        assertThat(stats.all()).isEmpty()
    }

    @Test
    fun `an unknown or private brand counts nothing and says nothing`() {
        sponsors.save(Sponsor(slug = "draft-co", name = "Draft Co", status = SponsorStatus.DRAFT))

        send(event(brand = "no-such-brand"), event(brand = "draft-co"))

        assertThat(stats.all()).isEmpty()
    }

    @Test
    fun `a batch over the viewer's minute budget is dropped whole`() {
        val tight = SponsorProperties(beaconMaxPerMinute = 2)
        service = service(tight)

        send(event(), event(placement = "lobbyRow"))
        send(event(placement = "winnerBadge"))

        assertThat(service.totals(nordwing).impressions).isEqualTo(2)
    }

    @Test
    fun `nothing is counted when Redis cannot rule out a repeat`() {
        given(
            values.setIfAbsent(nn(anyString()), nn(anyString()), nn(any(Duration::class.java))),
        ).willThrow(RedisConnectionFailureException("down"))

        send(event())

        assertThat(stats.all()).isEmpty()
    }

    @Test
    fun `the rate is clicks over impressions, and absent before any impression`() {
        assertThat(SponsorBeaconTotals(impressions = 0, clicks = 0).clickThroughRate).isNull()
        assertThat(SponsorBeaconTotals(impressions = 1000, clicks = 31).clickThroughRate).isEqualByComparingTo(BigDecimal("0.031"))
    }
}
