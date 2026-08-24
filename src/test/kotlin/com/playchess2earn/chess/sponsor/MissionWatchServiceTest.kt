package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.spectator.SpectatorPresenceService
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * Sampling watchers, and the two things sampling has to get right.
 *
 * A person watching three boards of one arena is one minute, not three. And a
 * signal has to carry the running total rather than the slice, because the
 * mission writes progress as a maximum and a delta would go backwards the first
 * time a tick was missed.
 */
class MissionWatchServiceTest {
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var missionService: MissionService
    private lateinit var presence: SpectatorPresenceService
    private lateinit var tournaments: TournamentQueryService
    private lateinit var redis: RedisTemplate<String, Any>
    private lateinit var values: ValueOperations<String, Any>
    private lateinit var service: MissionWatchService

    /** key -> counter, so a second tick sees what the first one wrote. */
    private val counters = mutableMapOf<String, Long>()

    private val clock: Clock = Clock.fixed(Instant.parse("2026-08-24T12:00:00Z"), ZoneOffset.UTC)

    @BeforeEach
    @Suppress("UNCHECKED_CAST")
    fun setUp() {
        missions = FakeSponsorMissionRepository()
        campaigns = FakeSponsorCampaignRepository()
        sponsors = FakeSponsorRepository()
        missionService = mock(MissionService::class.java)
        presence = mock(SpectatorPresenceService::class.java)
        tournaments = mock(TournamentQueryService::class.java)
        redis = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
        values = mock(ValueOperations::class.java) as ValueOperations<String, Any>

        given(redis.opsForValue()).willReturn(values)

        given(values.get(anyString())).willAnswer { counters[it.arguments[0] as String] }

        given(values.increment(anyString(), anyLong())).willAnswer {
            val key = it.arguments[0] as String
            val by = it.arguments[1] as Long

            counters.merge(key, by, Long::plus)
        }

        val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING"))

        val campaign = campaigns.save(
            SponsorCampaign(sponsor = brand, name = "Autumn", status = SponsorCampaignStatus.LIVE, fundedAt = Date()),
        )

        missions.save(
            SponsorMission(
                campaign = campaign,
                tournamentId = TOURNAMENT,
                template = MissionTemplate.WATCH_MINUTES,
                status = SponsorMissionStatus.ACTIVE,
                rewardAmount = BigDecimal("2"),
                threshold = 10,
                totalBudget = BigDecimal("400"),
            ),
        )

        service = MissionWatchService(
            missionRepository = missions,
            missionService = missionService,
            spectatorPresenceService = presence,
            tournamentQueryService = tournaments,
            redisTemplate = redis,
            properties = SponsorProperties(watchTickMinutes = 1, watchDailyCapMinutes = 3),
            clock = clock,
        )
    }

    @Test
    fun `a tick credits everyone watching the event's boards`() {
        givenWatching(7L, 9L)

        service.sample()

        assertThat(signals().map { it.userId }).containsExactlyInAnyOrder(7L, 9L)
        assertThat(signals()).allSatisfy({
            assertThat(it.kind).isEqualTo(MissionSignalKind.SPECTATE_MINUTES)
            assertThat(it.tournamentId).isEqualTo(TOURNAMENT)
            assertThat(it.value).isEqualTo(1)
        })
    }

    @Test
    fun `the signal carries the running total, not the slice`() {
        // Progress is written as a maximum, so a delta would stall at one and a
        // missed tick would look like going backwards.
        givenWatching(7L)

        service.sample()
        service.sample()
        service.sample()

        assertThat(signals().map { it.value }).containsExactly(1, 2, 3)
    }

    @Test
    fun `somebody on three boards of one arena is one minute, not three`() {
        // watchersOf already collapses a person's tabs; this pins that the
        // service asks it once for the whole event rather than per board.
        given(tournaments.liveGameIds(TOURNAMENT)).willReturn(listOf("g1", "g2", "g3"))
        given(presence.watchersOf(nn(anyCollection()))).willReturn(setOf(7L))

        service.sample()

        assertThat(signals()).hasSize(1)
        assertThat(signals().single().value).isEqualTo(1)
    }

    @Test
    fun `the daily cap stops a tab left open from earning forever`() {
        // The cap is the whole defence: nothing here can tell watching from
        // leaving a window up.
        givenWatching(7L)

        repeat(6) { service.sample() }

        assertThat(signals().map { it.value }).containsExactly(1, 2, 3)
    }

    @Test
    fun `an arena with no live boards credits nobody`() {
        given(tournaments.liveGameIds(TOURNAMENT)).willReturn(emptyList())

        service.sample()

        assertThat(signals()).isEmpty()
    }

    @Test
    fun `two brands paying for the same arena do not credit the minute twice`() {
        val brand = sponsors.all().first()

        val second = campaigns.save(
            SponsorCampaign(sponsor = brand, name = "Winter", status = SponsorCampaignStatus.LIVE, fundedAt = Date()),
        )

        missions.save(
            SponsorMission(
                campaign = second,
                tournamentId = TOURNAMENT,
                template = MissionTemplate.WATCH_MINUTES,
                status = SponsorMissionStatus.ACTIVE,
                threshold = 10,
            ),
        )

        givenWatching(7L)

        service.sample()

        // One signal for the event, which both missions then read.
        assertThat(signals()).hasSize(1)
    }

    @Test
    fun `a draft mission's event is not sampled at all`() {
        missions.all().forEach { missions.save(it.copy(status = SponsorMissionStatus.DRAFT)) }
        givenWatching(7L)

        service.sample()

        assertThat(signals()).isEmpty()
    }

    private fun givenWatching(vararg userIds: Long) {
        given(tournaments.liveGameIds(TOURNAMENT)).willReturn(listOf("g1"))
        given(presence.watchersOf(nn(anyCollection()))).willReturn(userIds.toSet())
    }

    private fun signals(): List<MissionSignal> = mockingDetails(missionService)
        .invocations
        .filter { it.method.name == "record" }
        .map { it.arguments[0] as MissionSignal }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val TOURNAMENT = "tourney000001"
    }
}
