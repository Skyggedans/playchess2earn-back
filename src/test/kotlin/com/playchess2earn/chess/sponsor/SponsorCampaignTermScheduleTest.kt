package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * The hourly sweep that ends campaigns whose term is over (EG-606).
 *
 * A campaign is closed by its last receipt, and a Series Partner campaign with
 * no events never gets one: without the sweep it would hold the brand's fee
 * and mission money for ever. The sweep hands every live campaign past its
 * term to `completeIfSettled`, which still waits for any event that is running.
 */
class SponsorCampaignTermScheduleTest {
    @Test
    fun `the sweep runs hourly, on one replica at a time, on the lock-window convention`() {
        val sweep = SponsorCampaignTermSchedule::class.java.getMethod("sweep")
        val scheduled = AnnotatedElementUtils.findMergedAnnotation(sweep, Scheduled::class.java)
        val lock = AnnotatedElementUtils.findMergedAnnotation(sweep, SchedulerLock::class.java)

        assertThat(SponsorCampaignTermSchedule::class.java.isAnnotationPresent(Component::class.java)).isTrue()
        assertThat(scheduled).isNotNull
        assertThat(scheduled!!.fixedDelayString).isEqualTo("\${sponsor.term-sweep-rate:PT1H}")
        assertThat(lock).isNotNull
        assertThat(lock!!.name).isEqualTo("sponsorCampaignTermSweep")
        // EG-530: the window is worked out from the job's own period.
        assertThat(lock.lockAtLeastFor).isEqualTo("#{@lockWindows.atLeast('\${sponsor.term-sweep-rate:PT1H}')}")
        assertThat(lock.lockAtMostFor).startsWith("#{@lockWindows.atMost('\${sponsor.term-sweep-rate:PT1H}', ")
    }

    @Test
    fun `a pass ends every live campaign past its term with nothing running, and leaves the rest`() {
        val clock = MutableClock(Instant.parse("2026-10-16T12:00:00Z"))
        val world = World(clock)

        val unusedPastTerm = world.launched("series")
        val runningPastTerm = world.launched("series", events = listOf("t1"))
        val noTerm = world.launched("event")

        clock.advance(Duration.ofDays(10))

        val insideTerm = world.launched("series")

        clock.advance(Duration.ofDays(20))

        SponsorCampaignTermSchedule(world.service).sweep()

        assertThat(world.statusOf(unusedPastTerm)).isEqualTo(SponsorCampaignStatus.COMPLETED)
        assertThat(world.statusOf(runningPastTerm)).isEqualTo(SponsorCampaignStatus.LIVE)
        assertThat(world.statusOf(noTerm)).isEqualTo(SponsorCampaignStatus.LIVE)
        assertThat(world.statusOf(insideTerm)).isEqualTo(SponsorCampaignStatus.LIVE)

        // The running event settles; the next pass ends that campaign too.
        world.settle("t1")
        SponsorCampaignTermSchedule(world.service).sweep()

        assertThat(world.statusOf(runningPastTerm)).isEqualTo(SponsorCampaignStatus.COMPLETED)
        assertThat(world.statusOf(insideTerm)).isEqualTo(SponsorCampaignStatus.LIVE)
    }

    @Test
    fun `a pass also ends a live campaign without a term once every event it holds ended with no sponsor money`() {
        // No receipt comes for an event with no sponsor money on it, and with
        // brand money off that is every brand event: nothing else would ever
        // close such a campaign, or hand back what it holds (EG-605).
        val world = World(MutableClock(Instant.parse("2026-10-16T12:00:00Z")))

        val ended = world.launched("event", noBoost = listOf("done", "off"))
        val upcoming = world.launched("event", noBoost = listOf("soon"))
        val empty = world.launched("event")

        world.tournaments(
            "done" to TournamentStatus.COMPLETED,
            "off" to TournamentStatus.CANCELED,
            "soon" to TournamentStatus.SCHEDULED,
        )

        SponsorCampaignTermSchedule(world.service).sweep()

        assertThat(world.statusOf(ended)).isEqualTo(SponsorCampaignStatus.COMPLETED)
        assertThat(world.statusOf(upcoming)).isEqualTo(SponsorCampaignStatus.LIVE)
        assertThat(world.statusOf(empty)).isEqualTo(SponsorCampaignStatus.LIVE)
    }

    @Test
    fun `a campaign that fails to close does not hold up the others`() {
        val service = mock(SponsorCampaignService::class.java)

        given(service.liveIdsToSweep()).willReturn(listOf(1L, 2L))
        willThrow(IllegalStateException("boom")).given(service).completeIfSettled(1L)

        SponsorCampaignTermSchedule(service).sweep()

        verify(service).completeIfSettled(2L)
    }

    /** One brand, its owner billing, and the campaign service over in-memory rows. */
    private class World(
        clock: MutableClock,
    ) {
        private val sponsors = FakeSponsorRepository()
        private val members = FakeSponsorMemberRepository(sponsors)
        private val campaignEvents = FakeSponsorCampaignEventRepository()
        private val campaigns = FakeSponsorCampaignRepository(campaignEvents)
        private val tournamentQueries = mock(TournamentQueryService::class.java)
        private val settlements = FakeSponsorSettlementRepository()
        private val owner = testUser(1, "m.lindqvist")
        private val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        val service =
            SponsorCampaignService(
                sponsorRepository = sponsors,
                campaignRepository = campaigns,
                campaignEventRepository = campaignEvents,
                missionRepository = FakeSponsorMissionRepository(),
                missionService = mock(MissionService::class.java),
                quizService = mock(SponsorQuizService::class.java),
                memberRepository = members,
                settlementRepository = settlements,
                auditRepository = FakeSponsorAuditEventRepository(),
                moneyService =
                    mock(MoneyService::class.java) {
                        if (it.method.returnType ==
                            Boolean::class.javaPrimitiveType
                        ) {
                            true
                        } else {
                            null
                        }
                    },
                guard = SponsorGuard(sponsors, members),
                gates = mock(SponsorGates::class.java),
                mapper = SponsorMapper(),
                tournamentQueryService = tournamentQueries,
                properties = SponsorProperties(enforce = true),
                moneyProperties = MoneyProperties(enforce = true),
                clock = clock,
            )

        init {
            members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true))
        }

        /** A campaign on [packageId] launched now, with [events] attached and [noBoost] added from the builder. */
        fun launched(
            packageId: String,
            events: List<String> = emptyList(),
            noBoost: List<String> = emptyList(),
        ): Long {
            val draft =
                service.create(
                    "nordwing",
                    owner.id!!,
                    SponsorCampaignCreateDto(name = "Campaign", prizeBoostBudget = BigDecimal("3000"), packageId = packageId),
                )
            val id = service.launch("nordwing", owner.id!!, draft.id).id

            events.forEach { assertThat(service.attachEvent(id, it, BigDecimal("100"))).isTrue() }
            noBoost.forEach { campaignEvents.save(SponsorCampaignEvent(campaign = campaigns.findById(id).get(), tournamentId = it)) }

            return id
        }

        fun statusOf(id: Long): SponsorCampaignStatus = campaigns.findById(id).get().status

        /** The tournament module's answer for these events: each in its status, none with sponsor money. */
        fun tournaments(vararg statuses: Pair<String, TournamentStatus>) {
            val byId = statuses.toMap()

            given(tournamentQueries.rowsByIds(nn(anyCollection()))).willAnswer { asked ->
                (asked.arguments[0] as Collection<*>).mapNotNull { id -> byId[id]?.let { row(id as String, it) } }
            }
        }

        private fun row(
            id: String,
            status: TournamentStatus,
        ) = SponsorTournamentRow(
            id = id,
            name = id,
            slug = id,
            speed = Speed.BLITZ,
            timeBaseMs = 180_000,
            timeIncrementMs = 0,
            startsAt = Instant.parse("2026-10-16T18:00:00Z"),
            endsAt = Instant.parse("2026-10-16T19:00:00Z"),
            status = status,
            youth = false,
            eventClass = EventClass.RATED,
            entrants = 0,
            pool = BigDecimal.ZERO,
            sponsorBoost = BigDecimal.ZERO,
            winnerNickname = null,
            winnerAvatarUrl = null,
        )

        /** Mockito's `any()` hands back null, which a non-null Kotlin parameter rejects. */
        @Suppress("UNCHECKED_CAST")
        private fun <T> nn(value: T?): T = value as T

        /** The receipt is what "settled" means — see `SponsorCampaignService`. */
        fun settle(tournamentId: String) {
            settlements.save(
                SponsorSettlement(
                    sponsorId = brand.id!!,
                    tournamentId = tournamentId,
                    funderUserId = owner.id!!,
                    boostPromised = BigDecimal.ZERO,
                    boostPaid = BigDecimal.ZERO,
                    boostRefunded = BigDecimal.ZERO,
                    paidAt = Date(),
                ),
            )
        }
    }
}
