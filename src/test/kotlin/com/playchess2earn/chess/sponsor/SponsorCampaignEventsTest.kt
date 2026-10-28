package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.sponsor.dto.SponsorAvailableEventDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.tournament.SponsorBlurbPort
import com.playchess2earn.chess.tournament.Tournament
import com.playchess2earn.chess.tournament.TournamentBroadcaster
import com.playchess2earn.chess.tournament.TournamentEntrantResolver
import com.playchess2earn.chess.tournament.TournamentMapper
import com.playchess2earn.chess.tournament.TournamentPairingRepository
import com.playchess2earn.chess.tournament.TournamentPlayerRepository
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentReminderRepository
import com.playchess2earn.chess.tournament.TournamentRepository
import com.playchess2earn.chess.tournament.TournamentStatus
import com.playchess2earn.chess.tournament.TournamentVisibility
import com.playchess2earn.chess.tournament.TournamentVisitService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * A brand adding its own upcoming events to a campaign, and taking them out
 * again (EG-605).
 *
 * Until now an event joined a campaign only as it was created, against a live
 * campaign, with a boost escrowed for it. A draft could hold none, so an
 * event-scoped mission could not be bought for one (EG-603), and an event the
 * brand made first had no way into a campaign at all. The builder now offers
 * the brand's scheduled events that no campaign holds, and attaches the ones
 * picked at no boost: the money stays where it was, and nothing is escrowed.
 *
 * Against Postgres, with the services under their own `@Transactional`
 * through the proxy Spring would put around them, because the claims worth
 * pinning are about the database: which rows the list reads, that a refused
 * request leaves none behind, that two people attaching one event to two
 * campaigns at once do not both get it, and that a settlement of an event
 * attached at no boost passes `ck_sponsor_campaign_events_settled`.
 *
 * The race is pinned as the other race tests are: the first attach does its
 * work and holds its transaction until the other is parked behind a lock or
 * done. Without the brand's row lock the second one passes the availability
 * check too and dies on `uq_sponsor_campaign_events_tournament`, a 500
 * instead of the 409 that tells the client to reload.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SponsorCampaignEventsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var members: SponsorMemberRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var campaignEvents: SponsorCampaignEventRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Autowired private lateinit var settlements: SponsorSettlementRepository

    @Autowired private lateinit var claims: SponsorMissionClaimRepository

    @Autowired private lateinit var codes: SponsorPromoCodeRepository

    @Autowired private lateinit var audit: SponsorAuditEventRepository

    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)
    private val brands = mutableListOf<Sponsor>()
    private val events = mutableListOf<Tournament>()

    private lateinit var campaignService: SponsorCampaignService
    private lateinit var service: SponsorCampaignEventService
    private lateinit var missionService: MissionService
    private lateinit var owner: User
    private lateinit var analyst: User
    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        owner = users.save(User(email = "eg605-owner@example.com", nickname = "eg605owner", roles = listOf(UserRole.USER)))
        analyst = users.save(User(email = "eg605-analyst@example.com", nickname = "eg605analyst", roles = listOf(UserRole.USER)))
        brand = brand("eg605-brand")
        members.save(SponsorMember(sponsor = brand, user = analyst, role = SponsorRole.ANALYST))

        val tournamentQueries =
            TournamentQueryService(
                tournaments,
                players,
                mock(TournamentReminderRepository::class.java),
                mock(TournamentPairingRepository::class.java),
                mock(TournamentEntrantResolver::class.java),
                users,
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
        val guard = SponsorGuard(sponsors, members)
        val gates = SponsorGates(missions, campaignEvents, tournamentQueries)

        campaignService =
            transactional(
                SponsorCampaignService(
                    sponsorRepository = sponsors,
                    campaignRepository = campaigns,
                    campaignEventRepository = campaignEvents,
                    missionRepository = missions,
                    missionService = mock(MissionService::class.java),
                    quizService = mock(SponsorQuizService::class.java),
                    memberRepository = members,
                    settlementRepository = settlements,
                    auditRepository = audit,
                    moneyService = mock(MoneyService::class.java),
                    guard = guard,
                    gates = gates,
                    mapper = SponsorMapper(),
                    tournamentQueryService = tournamentQueries,
                    properties = SponsorProperties(enforce = false),
                    moneyProperties = MoneyProperties(enforce = false),
                ),
                transactionManager,
            )

        service =
            transactional(
                SponsorCampaignEventService(
                    guard = guard,
                    sponsorRepository = sponsors,
                    campaignRepository = campaigns,
                    campaignEventRepository = campaignEvents,
                    missionRepository = missions,
                    auditRepository = audit,
                    gates = gates,
                    mapper = SponsorMapper(),
                    tournamentQueryService = tournamentQueries,
                    campaignService = campaignService,
                ),
                transactionManager,
            )

        missionService =
            transactional(
                MissionService(
                    sponsorRepository = sponsors,
                    missionRepository = missions,
                    claimRepository = claims,
                    promoCodeRepository = codes,
                    quizRepository = FakeSponsorQuizRepository(),
                    campaignRepository = campaigns,
                    campaignEventRepository = campaignEvents,
                    userRepository = users,
                    guard = guard,
                    gates = gates,
                    catalog = MissionCatalog(SponsorProperties(enforce = true)),
                    resolver = mock(MissionCandidateResolver::class.java),
                    moneyService = mock(MoneyService::class.java),
                    properties = SponsorProperties(enforce = false),
                    moneyProperties = MoneyProperties(enforce = false),
                    clock = Clock.systemUTC(),
                    eventPublisher = ApplicationEventPublisher {},
                    fundThrottle = openFundWindow(),
                ),
                transactionManager,
            )
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        jdbc.execute("alter table sponsor_campaign_events drop constraint if exists ck_sponsor_campaign_events_settled")

        brands.forEach { b ->
            jdbc.update("delete from sponsor_settlements where sponsor_id = ?", b.id)
            jdbc.update("delete from sponsor_missions where campaign_id in (select id from sponsor_campaigns where sponsor_id = ?)", b.id)
            jdbc.update(
                "delete from sponsor_campaign_events where campaign_id in (select id from sponsor_campaigns where sponsor_id = ?)",
                b.id,
            )
            jdbc.update("delete from sponsor_campaigns where sponsor_id = ?", b.id)
            jdbc.update("delete from sponsor_audit_events where sponsor_id = ?", b.id)
            jdbc.update("delete from sponsor_members where sponsor_id = ?", b.id)
            jdbc.update("delete from sponsors where id = ?", b.id)
        }
        events.forEach { jdbc.update("delete from tournaments where id = ?", it.id) }
        users.deleteAll(listOf(owner, analyst))
    }

    // ---- The list -------------------------------------------------------

    @Test
    fun `the events on offer are the brand's own scheduled ones that no campaign holds, the soonest first, whatever their visibility`() {
        val later = event("later", startsIn = Duration.ofDays(3))
        val soonest = event("soonest", startsIn = Duration.ofHours(2), visibility = TournamentVisibility.PRIVATE)
        val middle = event("middle", startsIn = Duration.ofDays(1))

        event("running", status = TournamentStatus.RUNNING)
        event("done", status = TournamentStatus.COMPLETED)
        event("called-off", status = TournamentStatus.CANCELED)
        event("theirs", of = brand("eg605-other"))
        event("unsponsored", of = null)

        val elsewhere = event("elsewhere")

        attachDirectly(campaign(), elsewhere)

        val offered = service.available(SLUG, owner.id!!, campaign())

        assertThat(offered.map { it.tournament.id }).containsExactly(soonest.id, middle.id, later.id)
        assertThat(offered.map { it.blockedReason }).containsOnlyNulls()
        assertThat(offered.first().tournament.name).isEqualTo("eg605 soonest")
        assertThat(offered.first().tournament.status).isEqualTo("SCHEDULED")
    }

    @Test
    fun `a member who may not spend may still see what is on offer`() {
        event("open")

        assertThat(service.available(SLUG, analyst.id!!, campaign())).hasSize(1)
    }

    @Test
    fun `another brand's campaign is not found, on the list as on every write`() {
        val theirs = campaign(of = brand("eg605-other"))
        val open = event("open")

        listOf<() -> Any?>(
            { service.available(SLUG, owner.id!!, theirs) },
            { service.attach(SLUG, owner.id!!, theirs, listOf(open.id)) },
            { service.detach(SLUG, owner.id!!, theirs, open.id) },
        ).forEach { call ->
            val refused = refusal(call)

            assertThat(refused.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
            assertThat(refused).isNotInstanceOf(CodedApiException::class.java)
        }

        assertThat(campaignEvents.findByTournamentId(open.id)).isNull()
    }

    @Test
    fun `a youth event is blocked on a campaign that pays a money mission, and only the youth event`() {
        val youth = event("youth", youth = true)
        val open = event("open", startsIn = Duration.ofDays(2))
        val paying = campaign()

        moneyMission(paying)

        assertThat(reasons(service.available(SLUG, owner.id!!, paying)))
            .containsExactly(youth.id to "YOUTH_MONEY_MISSION", open.id to null)
        // The same event on a campaign that pays no money is fine.
        assertThat(reasons(service.available(SLUG, owner.id!!, campaign())))
            .containsExactly(youth.id to null, open.id to null)
    }

    @Test
    fun `a brand not carried for all ages is told about its category before the money mission`() {
        val betting = brand("eg605-bet", SponsorCategory.BETTING)
        val youth = event("youth", of = betting, youth = true)
        val open = event("open", of = betting, startsIn = Duration.ofDays(2))
        val paying = campaign(of = betting)

        moneyMission(paying)

        assertThat(reasons(service.available("eg605-bet", owner.id!!, paying)))
            .containsExactly(youth.id to "YOUTH_CATEGORY", open.id to null)
    }

    @Test
    fun `a campaign that takes no more events marks every row closed, over any other reason`() {
        val betting = brand("eg605-bet", SponsorCategory.BETTING)
        val youth = event("youth", of = betting, youth = true)
        val open = event("open", of = betting, startsIn = Duration.ofDays(2))

        val closed =
            listOf(
                campaign(of = betting, status = SponsorCampaignStatus.COMPLETED),
                campaign(of = betting, status = SponsorCampaignStatus.CANCELLED),
                campaign(of = betting, status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().minus(Duration.ofHours(1))),
            )

        closed.forEach { id ->
            moneyMission(id)

            assertThat(reasons(service.available("eg605-bet", owner.id!!, id)))
                .containsExactly(youth.id to "CAMPAIGN_CLOSED", open.id to "CAMPAIGN_CLOSED")
        }

        // A draft, and a live campaign inside its term, take events.
        val taking =
            listOf(
                campaign(of = betting),
                campaign(of = betting, status = SponsorCampaignStatus.LIVE),
                campaign(of = betting, status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().plus(Duration.ofDays(3))),
            )

        taking.forEach { id ->
            assertThat(reasons(service.available("eg605-bet", owner.id!!, id)))
                .containsExactly(youth.id to "YOUTH_CATEGORY", open.id to null)
        }
    }

    // ---- Attaching ------------------------------------------------------

    @Test
    fun `the events picked join the draft at no boost, nothing is escrowed, and the campaign comes back with them`() {
        val first = event("first")
        val second = event("second", startsIn = Duration.ofDays(2))
        val draft = campaign()

        val campaign = service.attach(SLUG, owner.id!!, draft, listOf(first.id, second.id))

        assertThat(campaign.id).isEqualTo(draft)
        assertThat(campaign.status).isEqualTo("DRAFT")
        assertThat(campaign.events.map { it.tournamentId }).containsExactlyInAnyOrder(first.id, second.id)
        assertThat(campaign.events).allSatisfy({
            assertThat(it.boost).isEqualByComparingTo("0")
            assertThat(it.paidAmount).isEqualByComparingTo("0")
            assertThat(it.refundedAmount).isEqualByComparingTo("0")
            assertThat(it.settled).isFalse()
            assertThat(it.tournament?.status).isEqualTo("SCHEDULED")
        })
        assertThat(campaign.committedBoost).isEqualByComparingTo("0")

        assertThat(rows(draft)).containsExactlyInAnyOrder(
            listOf(first.id, BigDecimal("0.00"), null),
            listOf(second.id, BigDecimal("0.00"), null),
        )
        assertThat(committedBoost(draft)).isEqualByComparingTo("0")
        assertThat(service.available(SLUG, owner.id!!, campaign())).isEmpty()
    }

    @Test
    fun `a live campaign inside its term takes events too`() {
        val open = event("open")
        val live = campaign(status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().plus(Duration.ofDays(3)))

        val campaign = service.attach(SLUG, owner.id!!, live, listOf(open.id))

        assertThat(campaign.events.map { it.tournamentId }).containsExactly(open.id)
        assertThat(committedBoost(live)).isEqualByComparingTo("0")
    }

    @Test
    fun `a campaign that takes no more events refuses, and keeps none of them`() {
        val open = event("open")

        listOf(
            campaign(status = SponsorCampaignStatus.COMPLETED),
            campaign(status = SponsorCampaignStatus.CANCELLED),
            campaign(status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().minus(Duration.ofMinutes(1))),
        ).forEach { id ->
            val refused = refusal { service.attach(SLUG, owner.id!!, id, listOf(open.id)) }

            assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
            assertThat((refused as? CodedApiException)?.code).isEqualTo(ApiErrorCode.SPONSOR_CAMPAIGN_NOT_LIVE)
        }

        assertThat(campaignEvents.findByTournamentId(open.id)).isNull()
    }

    @Test
    fun `an event starting after the campaign's term is dimmed in the list and refused if it is picked`() {
        // The campaign waits for every event it holds before it closes, so an
        // event that starts after the term would keep the campaign, its
        // missions and the money they hold open until then — the thirty days
        // the brand bought, stretched to whenever that event runs (EG-627).
        val open = event("open", startsIn = Duration.ofDays(2))
        val late = event("late", startsIn = Duration.ofDays(40))
        val live = campaign(status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().plus(Duration.ofDays(30)))

        assertThat(reasons(service.available(SLUG, owner.id!!, live)))
            .containsExactly(open.id to null, late.id to "EVENT_AFTER_TERM")

        // Picked anyway — a stale list, or a client that ignored the reason —
        // and the whole request is refused, as every other refusal here is.
        val refused = refusal { service.attach(SLUG, owner.id!!, live, listOf(open.id, late.id)) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat((refused as? CodedApiException)?.code).isEqualTo(ApiErrorCode.SPONSOR_EVENT_AFTER_TERM)
        assertThat(rows(live)).isEmpty()

        // The one that starts inside the term joins on its own.
        assertThat(service.attach(SLUG, owner.id!!, live, listOf(open.id)).events.map { it.tournamentId })
            .containsExactly(open.id)
    }

    @Test
    fun `a campaign with no term takes an event whenever it starts`() {
        // Only a package with a period has a term. Without one the campaign
        // closes when its events do, so how far out they are is the brand's
        // business — and a draft has no term at all until it launches.
        val late = event("late", startsIn = Duration.ofDays(400))
        val draft = campaign()
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        assertThat(reasons(service.available(SLUG, owner.id!!, draft))).containsExactly(late.id to null)
        assertThat(reasons(service.available(SLUG, owner.id!!, live))).containsExactly(late.id to null)
        assertThat(service.attach(SLUG, owner.id!!, live, listOf(late.id)).events.map { it.tournamentId })
            .containsExactly(late.id)
    }

    @Test
    fun `one event that is not on offer refuses the whole request, and none of the others join`() {
        val open = event("open")
        val held = event("held")

        attachDirectly(campaign(), held)

        val notOnOffer =
            listOf(
                event("theirs", of = brand("eg605-other")).id,
                event("unsponsored", of = null).id,
                event("running", status = TournamentStatus.RUNNING).id,
                event("done", status = TournamentStatus.COMPLETED).id,
                held.id,
                "nosuchevent",
            )
        val draft = campaign()

        notOnOffer.forEach { id ->
            val refused = refusal { service.attach(SLUG, owner.id!!, draft, listOf(open.id, id)) }

            assertThat(refused.statusCode).`as`(id).isEqualTo(HttpStatus.CONFLICT)
            assertThat((refused as? CodedApiException)?.code).`as`(id).isEqualTo(ApiErrorCode.SPONSOR_EVENT_NOT_AVAILABLE)
        }

        assertThat(rows(draft)).isEmpty()
        assertThat(campaignEvents.findByTournamentId(held.id)!!.campaign.id).isNotEqualTo(draft)
    }

    @Test
    fun `a youth event is refused on a campaign that pays a money mission, with gate 2's code`() {
        val youth = event("youth", youth = true)
        val open = event("open")
        val paying = campaign()

        moneyMission(paying)

        val refused = refusal { service.attach(SLUG, owner.id!!, paying, listOf(open.id, youth.id)) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat((refused as? CodedApiException)?.code).isEqualTo(ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION)
        assertThat(rows(paying)).isEmpty()
    }

    @Test
    fun `a youth event is forbidden to a brand not carried for all ages`() {
        val betting = brand("eg605-bet", SponsorCategory.BETTING)
        val youth = event("youth", of = betting, youth = true)
        val draft = campaign(of = betting)

        val refused = refusal { service.attach("eg605-bet", owner.id!!, draft, listOf(youth.id)) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat((refused as? CodedApiException)?.code).isEqualTo(ApiErrorCode.SPONSOR_YOUTH_CATEGORY)
        assertThat(rows(draft)).isEmpty()
    }

    @Test
    fun `a member who may not spend may not attach`() {
        val open = event("open")
        val draft = campaign()

        val refused = refusal { service.attach(SLUG, analyst.id!!, draft, listOf(open.id)) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(rows(draft)).isEmpty()
    }

    @Test
    fun `the same event named twice joins once`() {
        val open = event("open")
        val draft = campaign()

        assertThat(service.attach(SLUG, owner.id!!, draft, listOf(open.id, open.id)).events).hasSize(1)
    }

    // ---- Detaching ------------------------------------------------------

    @Test
    fun `an event taken out of a draft is on offer again, for any campaign`() {
        val open = event("open")
        val draft = campaign()

        service.attach(SLUG, owner.id!!, draft, listOf(open.id))

        val campaign = service.detach(SLUG, owner.id!!, draft, open.id)

        assertThat(campaign.events).isEmpty()
        assertThat(rows(draft)).isEmpty()
        assertThat(service.available(SLUG, owner.id!!, campaign()).map { it.tournament.id }).containsExactly(open.id)
    }

    @Test
    fun `adding and taking out events answer with the detail read, the five checks included`() {
        val open = event("open")
        val draft = campaign()

        val attached = service.attach(SLUG, owner.id!!, draft, listOf(open.id))
        val detached = service.detach(SLUG, owner.id!!, draft, open.id)

        assertThat(attached.checks.map { it.gate }).containsExactly(1, 2, 3, 4, 5)
        assertThat(detached.checks.map { it.gate }).containsExactly(1, 2, 3, 4, 5)
    }

    @Test
    fun `a launched campaign keeps its events`() {
        val open = event("open")
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        service.attach(SLUG, owner.id!!, live, listOf(open.id))

        val refused = refusal { service.detach(SLUG, owner.id!!, live, open.id) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(refused).isNotInstanceOf(CodedApiException::class.java)
        assertThat(rows(live)).hasSize(1)
    }

    @Test
    fun `an event a mission of the campaign names stays until the mission is removed`() {
        val open = event("open")
        val draft = campaign()

        service.attach(SLUG, owner.id!!, draft, listOf(open.id))
        missions.save(
            SponsorMission(
                campaign = campaigns.findById(draft).get(),
                tournamentId = open.id,
                template = MissionTemplate.FINISH_EVENT,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("100"),
            ),
        )

        val refused = refusal { service.detach(SLUG, owner.id!!, draft, open.id) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat((refused as? CodedApiException)?.code).isEqualTo(ApiErrorCode.SPONSOR_EVENT_HAS_MISSIONS)
        assertThat(rows(draft)).hasSize(1)
    }

    @Test
    fun `an event the campaign does not hold is not found`() {
        val held = event("held")
        val loose = event("loose")
        val draft = campaign()

        attachDirectly(campaign(), held)

        listOf(held.id, loose.id, "nosuchevent").forEach { id ->
            assertThat(refusal { service.detach(SLUG, owner.id!!, draft, id) }.statusCode).`as`(id).isEqualTo(HttpStatus.NOT_FOUND)
        }

        assertThat(campaignEvents.findByTournamentId(held.id)).isNotNull()
    }

    @Test
    fun `a member who may not spend may not detach`() {
        val open = event("open")
        val draft = campaign()

        service.attach(SLUG, owner.id!!, draft, listOf(open.id))

        assertThat(refusal { service.detach(SLUG, analyst.id!!, draft, open.id) }.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(rows(draft)).hasSize(1)
    }

    // ---- At once --------------------------------------------------------

    @Test
    fun `one event attached to two campaigns at once joins one, and the other is told it is no longer on offer`() {
        val open = event("open")
        val first = campaign()
        val second = campaign()

        val race =
            race(
                first = { service.attach(SLUG, owner.id!!, first, listOf(open.id)) },
                rival = { service.attach(SLUG, owner.id!!, second, listOf(open.id)) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the first attach").isNull()

        val refused = race.rival.exceptionOrNull()

        assertThat(refused).describedAs("the rival's refusal").isInstanceOf(CodedApiException::class.java)
        assertThat((refused as CodedApiException).code).isEqualTo(ApiErrorCode.SPONSOR_EVENT_NOT_AVAILABLE)
        assertThat(refused.statusCode).isEqualTo(HttpStatus.CONFLICT)

        assertThat(rows(first).map { it[0] }).containsExactly(open.id)
        assertThat(rows(second)).isEmpty()
    }

    @Test
    fun `two different events attached at once both join`() {
        val one = event("one")
        val two = event("two")
        val first = campaign()
        val second = campaign()

        val race =
            race(
                first = { service.attach(SLUG, owner.id!!, first, listOf(one.id)) },
                rival = { service.attach(SLUG, owner.id!!, second, listOf(two.id)) },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertThat(rows(first).map { it[0] }).containsExactly(one.id)
        assertThat(rows(second).map { it[0] }).containsExactly(two.id)
    }

    @Test
    fun `a campaign being cancelled takes no event added at the same moment`() {
        val open = event("open")
        val draft = campaign()

        val race =
            race(
                first = { campaignService.cancel(SLUG, owner.id!!, draft) },
                rival = { service.attach(SLUG, owner.id!!, draft, listOf(open.id)) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the cancel").isNull()
        assertThat((race.rival.exceptionOrNull() as? CodedApiException)?.code)
            .describedAs("the add")
            .isEqualTo(ApiErrorCode.SPONSOR_CAMPAIGN_NOT_LIVE)
        assertThat(statusOf(draft)).isEqualTo("CANCELLED")
        assertThat(rows(draft)).isEmpty()
    }

    @Test
    fun `an event added while the campaign is being cancelled is taken out again by the cancel`() {
        val open = event("open")
        val draft = campaign()

        val race =
            race(
                first = { service.attach(SLUG, owner.id!!, draft, listOf(open.id)) },
                rival = { campaignService.cancel(SLUG, owner.id!!, draft) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the add").isNull()
        assertThat(race.rival.exceptionOrNull()).describedAs("the cancel").isNull()
        assertThat(statusOf(draft)).isEqualTo("CANCELLED")
        assertThat(rows(draft)).isEmpty()
        assertThat(service.available(SLUG, owner.id!!, campaign()).map { it.tournament.id }).containsExactly(open.id)
    }

    @Test
    fun `an event cannot leave the draft while a mission naming it is being bought`() {
        val open = event("open")
        val draft = campaign()

        service.attach(SLUG, owner.id!!, draft, listOf(open.id))

        val race =
            race(
                first = { missionService.create(SLUG, owner.id!!, draft, finishEvent(open.id)) },
                rival = { service.detach(SLUG, owner.id!!, draft, open.id) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the mission").isNull()
        assertThat((race.rival.exceptionOrNull() as? CodedApiException)?.code)
            .describedAs("the removal")
            .isEqualTo(ApiErrorCode.SPONSOR_EVENT_HAS_MISSIONS)
        assertThat(rows(draft).map { it[0] }).containsExactly(open.id)
    }

    @Test
    fun `a mission is not bought for an event that is leaving the draft at the same moment`() {
        val open = event("open")
        val draft = campaign()

        service.attach(SLUG, owner.id!!, draft, listOf(open.id))

        val race =
            race(
                first = { service.detach(SLUG, owner.id!!, draft, open.id) },
                rival = { missionService.create(SLUG, owner.id!!, draft, finishEvent(open.id)) },
            )

        val refused = race.rival.exceptionOrNull() as? ApiException

        assertThat(race.first.exceptionOrNull()).describedAs("the removal").isNull()
        assertThat(refused?.statusCode).describedAs("the mission").isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(refused?.reason).isEqualTo("That event is not in this campaign")
        assertThat(missions.findAllByCampaignIdOrderByIdAsc(draft)).isEmpty()
    }

    @Test
    fun `a money mission is not bought for a draft taking a youth event at the same moment`() {
        val youth = event("youth", youth = true)
        val draft = campaign()

        val race =
            race(
                first = { service.attach(SLUG, owner.id!!, draft, listOf(youth.id)) },
                rival = { missionService.create(SLUG, owner.id!!, draft, moneyMissionOf()) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the add").isNull()
        assertThat((race.rival.exceptionOrNull() as? CodedApiException)?.code)
            .describedAs("the mission")
            .isEqualTo(ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION)
        assertThat(missions.findAllByCampaignIdOrderByIdAsc(draft)).isEmpty()
    }

    @Test
    fun `two of a campaign's events settling at once both book their money, and the second closes the campaign`() {
        val one = event("one", sponsorAmount = BigDecimal("100.00"))
        val two = event("two", sponsorAmount = BigDecimal("100.00"))
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        attachDirectly(live, one, boost = BigDecimal("100.00"))
        attachDirectly(live, two, boost = BigDecimal("100.00"))

        val listener = listener()
        val race =
            race(
                first = { listener.onTournamentSponsorSettled(settled(one)) },
                rival = { listener.onTournamentSponsorSettled(settled(two)) },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        val after = campaigns.findById(live).get()

        assertThat(after.spentBoost).isEqualByComparingTo("160.00")
        assertThat(after.refundedBoost).isEqualByComparingTo("40.00")
        assertThat(after.status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    @Test
    fun `the same event delivered twice at once is skipped the second time, not refused by the receipt's key`() {
        // The idempotency check has to be read under the brand's lock (EG-624).
        // Read before it, the second delivery passed it on a snapshot older
        // than the first receipt, then waited on the lock and died on
        // uq_sponsor_settlements_tournament -- a dead letter instead of the
        // clean skip the check exists to give it.
        val one = event("one", sponsorAmount = BigDecimal("100.00"))
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        attachDirectly(live, one, boost = BigDecimal("100.00"))

        val listener = listener()
        val race =
            race(
                first = { listener.onTournamentSponsorSettled(settled(one)) },
                rival = { listener.onTournamentSponsorSettled(settled(one)) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the first delivery").isNull()
        assertThat(race.rival.exceptionOrNull()).describedAs("the redelivery").isNull()

        assertThat(settlements.findAllBySponsorIdOrderByPaidAtDesc(brand.id!!)).hasSize(1)

        val after = campaigns.findById(live).get()

        // Booked once: a second receipt would double every figure the brand's
        // dashboard shows.
        assertThat(after.spentBoost).isEqualByComparingTo("80.00")
        assertThat(after.refundedBoost).isEqualByComparingTo("20.00")
    }

    @Test
    fun `an event added while the sweep closes the campaign keeps it open`() {
        // Its only event ended with no sponsor money, so the sweep would close
        // it; an event joining at that moment must be seen by the close, not
        // left in a completed campaign (EG-605).
        val done = event("done", status = TournamentStatus.COMPLETED)
        val open = event("open")
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        attachDirectly(live, done)

        val race =
            race(
                first = { service.attach(SLUG, owner.id!!, live, listOf(open.id)) },
                rival = { campaignService.completeIfSettled(live) },
            )

        assertThat(race.first.exceptionOrNull()).describedAs("the add").isNull()
        assertThat(race.rival.exceptionOrNull()).describedAs("the close").isNull()
        assertThat(statusOf(live)).isEqualTo("LIVE")
        assertThat(rows(live).map { it[0] }).containsExactlyInAnyOrder(done.id, open.id)
    }

    @Test
    fun `an event created at no boost against a live campaign joins it with nothing escrowed`() {
        // The tournament create path books an event against the campaign it
        // names whatever its boost (EG-605): with brand money off every
        // brand event is one at no boost. The row says nothing was escrowed,
        // as the builder's own rows do, and the campaign commits nothing.
        val open = event("open")
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        assertThat(campaignService.attachEvent(live, open.id, BigDecimal.ZERO)).isTrue()

        val row = rows(live).single()

        assertThat(row[0]).isEqualTo(open.id)
        assertThat(row[1] as BigDecimal).isEqualByComparingTo("0")
        assertThat(row[2]).describedAs("escrowed at").isNull()
        assertThat(committedBoost(live)).isEqualByComparingTo("0")
    }

    // ---- Closing --------------------------------------------------------

    @Test
    fun `cancelling a draft takes out its upcoming events, which are on offer again`() {
        val open = event("open")
        val draft = campaign()

        service.attach(SLUG, owner.id!!, draft, listOf(open.id))

        val cancelled = campaignService.cancel(SLUG, owner.id!!, draft)

        assertThat(cancelled.status).isEqualTo("CANCELLED")
        assertThat(cancelled.events).isEmpty()
        assertThat(rows(draft)).isEmpty()
        assertThat(service.available(SLUG, owner.id!!, campaign()).map { it.tournament.id }).containsExactly(open.id)
    }

    @Test
    fun `the sweep is handed the live campaigns past their term and the live ones without a term that hold events`() {
        val pastTerm = campaign(status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().minus(Duration.ofHours(1)))
        val holding = campaign(status = SponsorCampaignStatus.LIVE)
        val drafted = campaign()

        attachDirectly(holding, event("held"))
        attachDirectly(drafted, event("drafted"))
        campaign(status = SponsorCampaignStatus.LIVE)
        campaign(status = SponsorCampaignStatus.LIVE, endsAt = Instant.now().plus(Duration.ofDays(3)))
        campaign(status = SponsorCampaignStatus.COMPLETED, endsAt = Instant.now().minus(Duration.ofHours(2)))

        val mine = campaignsOf(brand)

        assertThat(campaignService.liveIdsToSweep().filter { it in mine }).containsExactly(pastTerm, holding)
    }

    // ---- Settlement -----------------------------------------------------

    @Test
    fun `an event attached at no boost settles into a receipt the database accepts, books nothing on the campaign, and closes it`() {
        // The brand boosted the event itself before it joined: its own 500
        // settles, and none of it is the campaign's.
        val boosted = event("boosted", sponsorAmount = BigDecimal("500.00"))
        val live = campaign(status = SponsorCampaignStatus.LIVE)

        attachDirectly(live, boosted)
        enforceSettledCheck()

        val listener =
            SponsorSettlementListener(
                sponsorRepository = sponsors,
                settlementRepository = settlements,
                campaignRepository = campaigns,
                campaignEventRepository = campaignEvents,
                campaignService = campaignService,
            )

        val outcome =
            runCatching {
                inTransaction {
                    listener.onTournamentSponsorSettled(
                        TournamentSponsorSettledEvent(
                            tournamentId = boosted.id,
                            sponsorId = brand.id!!,
                            sponsorSlug = SLUG,
                            sponsorName = brand.name,
                            funderUserId = owner.id!!,
                            boostPromised = BigDecimal("500.00"),
                            boostPaid = BigDecimal("400.00"),
                            boostRefunded = BigDecimal("100.00"),
                        ),
                    )
                }
            }

        assertThat(outcome.exceptionOrNull()).describedAs("the settlement").isNull()

        val receipt = settlements.findAllBySponsorIdOrderByPaidAtDesc(brand.id!!).single()

        assertThat(receipt.campaignId).isEqualTo(live)
        assertThat(receipt.boostPaid).isEqualByComparingTo("400.00")
        assertThat(receipt.boostRefunded).isEqualByComparingTo("100.00")

        val row =
            JdbcTemplate(dataSource).queryForMap(
                "select paid_amount, refunded_amount from sponsor_campaign_events where tournament_id = ?",
                boosted.id,
            )

        assertThat(row["paid_amount"] as BigDecimal).isEqualByComparingTo("0")
        assertThat(row["refunded_amount"] as BigDecimal).isEqualByComparingTo("0")

        val after = campaigns.findById(live).get()

        assertThat(after.spentBoost).isEqualByComparingTo("0")
        assertThat(after.refundedBoost).isEqualByComparingTo("0")
        // Its only event has its receipt, so the campaign is over.
        assertThat(after.status).isEqualTo(SponsorCampaignStatus.COMPLETED)
    }

    // ---- Fixtures -------------------------------------------------------

    private fun brand(
        slug: String,
        category: SponsorCategory = SponsorCategory.TECH,
    ): Sponsor =
        sponsors
            .save(Sponsor(slug = slug, name = slug.uppercase(), status = SponsorStatus.VERIFIED, category = category))
            .also {
                brands += it
                members.save(SponsorMember(sponsor = it, user = owner, role = SponsorRole.OWNER, isBilling = true))
            }

    /** A campaign of [of]; a live one is funded by the owner, as the database requires. */
    private fun campaign(
        of: Sponsor = brand,
        status: SponsorCampaignStatus = SponsorCampaignStatus.DRAFT,
        endsAt: Instant? = null,
    ): Long {
        val funded = status != SponsorCampaignStatus.DRAFT

        return campaigns
            .save(
                SponsorCampaign(
                    sponsor = of,
                    name = "eg605",
                    status = status,
                    prizeBoostBudget = BigDecimal("1000.00"),
                    missionBudget = BigDecimal("100.00"),
                    fundedByUserId = owner.id.takeIf { funded },
                    fundedAt = Date().takeIf { funded },
                    endsAt = endsAt?.let(Date::from),
                ),
            ).id!!
    }

    /** One of [of]'s events, or an organiser's own when [of] is null. */
    private fun event(
        name: String,
        of: Sponsor? = brand,
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        startsIn: Duration = Duration.ofDays(1),
        visibility: TournamentVisibility = TournamentVisibility.PUBLIC,
        youth: Boolean = false,
        sponsorAmount: BigDecimal = BigDecimal.ZERO,
    ): Tournament {
        val startsAt = Instant.now().plus(startsIn)

        return tournaments
            .save(
                Tournament(
                    name = "eg605 $name",
                    slug = "eg605-$name-${events.size}",
                    visibility = visibility,
                    status = status,
                    organizer = owner,
                    startsAt = startsAt,
                    endsAt = startsAt.plus(Duration.ofHours(1)),
                    durationMins = 60,
                    youth = youth,
                    sponsorId = of?.id,
                    sponsorSlug = of?.slug,
                    sponsorName = of?.name,
                    sponsorAmount = sponsorAmount,
                ),
            ).also { events += it }
    }

    /** [event] in [campaign], the way the tournament create path or another request put it there. */
    private fun attachDirectly(
        campaign: Long,
        event: Tournament,
        boost: BigDecimal = BigDecimal.ZERO,
    ) {
        campaignEvents.save(SponsorCampaignEvent(campaign = campaigns.findById(campaign).get(), tournamentId = event.id, boost = boost))
    }

    /** An event-scoped money mission for [tournamentId], as the builder buys one. */
    private fun finishEvent(tournamentId: String) =
        SponsorMissionCreateDto(
            template = "FINISH_EVENT",
            tournamentId = tournamentId,
            rewardAmount = BigDecimal("2"),
            totalBudget = BigDecimal("20"),
        )

    /** A money mission not tied to an event. */
    private fun moneyMissionOf() =
        SponsorMissionCreateDto(template = "SOLVE_PUZZLE", rewardAmount = BigDecimal("2"), totalBudget = BigDecimal("20"))

    /** The listener over the real repositories and the campaign service. */
    private fun listener() =
        SponsorSettlementListener(
            sponsorRepository = sponsors,
            settlementRepository = settlements,
            campaignRepository = campaigns,
            campaignEventRepository = campaignEvents,
            campaignService = campaignService,
        )

    /** [event] settled: 80 of its 100 won, 20 back. */
    private fun settled(event: Tournament) =
        TournamentSponsorSettledEvent(
            tournamentId = event.id,
            sponsorId = brand.id!!,
            sponsorSlug = SLUG,
            sponsorName = brand.name,
            funderUserId = owner.id!!,
            boostPromised = BigDecimal("100.00"),
            boostPaid = BigDecimal("80.00"),
            boostRefunded = BigDecimal("20.00"),
        )

    private fun statusOf(campaign: Long): String =
        JdbcTemplate(dataSource).queryForObject("select status from sponsor_campaigns where id = ?", String::class.java, campaign)!!

    private fun campaignsOf(of: Sponsor): Set<Long> =
        JdbcTemplate(dataSource)
            .queryForList("select id from sponsor_campaigns where sponsor_id = ?", of.id)
            .map { (it["id"] as Number).toLong() }
            .toSet()

    /** A money mission bought for [campaign]. */
    private fun moneyMission(campaign: Long) {
        missions.save(
            SponsorMission(
                campaign = campaigns.findById(campaign).get(),
                template = MissionTemplate.SOLVE_PUZZLE,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("50"),
            ),
        )
    }

    /**
     * `ck_sponsor_campaign_events_settled` from V89. The schema here is built
     * from the entities, which do not declare it.
     */
    private fun enforceSettledCheck() {
        val jdbc = JdbcTemplate(dataSource)

        jdbc.execute("alter table sponsor_campaign_events drop constraint if exists ck_sponsor_campaign_events_settled")
        jdbc.execute(
            "alter table sponsor_campaign_events add constraint ck_sponsor_campaign_events_settled " +
                "check (paid_amount + refunded_amount <= boost)",
        )
    }

    private fun reasons(offered: List<SponsorAvailableEventDto>): List<Pair<String, String?>> =
        offered.map { it.tournament.id to it.blockedReason }

    /** [campaign]'s rows as the database holds them: tournament, boost, escrowed at. */
    private fun rows(campaign: Long): List<List<Any?>> =
        JdbcTemplate(dataSource)
            .queryForList("select tournament_id, boost, escrowed_at from sponsor_campaign_events where campaign_id = ?", campaign)
            .map { listOf(it["tournament_id"], it["boost"], it["escrowed_at"]) }

    private fun committedBoost(campaign: Long): BigDecimal =
        JdbcTemplate(dataSource).queryForObject(
            "select committed_boost from sponsor_campaigns where id = ?",
            BigDecimal::class.java,
            campaign,
        )!!

    private fun refusal(block: () -> Any?): ApiException {
        val thrown = runCatching { block() }.exceptionOrNull()

        assertThat(thrown).describedAs("a refusal").isInstanceOf(ApiException::class.java)

        return thrown as ApiException
    }

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * -- what it wrote flushed, its rows held -- but not committed, [rival] in
     * another. The first commits once the rival is done or parked on a lock:
     * bounded, so a rival that does neither cannot hang the suite.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Race {
        val firstWorked = CountDownLatch(1)
        val rivalDone = AtomicBoolean(false)

        val firstOutcome =
            executor.submit<Any?> {
                inTransaction {
                    first().also {
                        entityManager.flush()
                        firstWorked.countDown()
                        holdUntil { rivalDone.get() || someoneWaitsOnALock() }
                    }
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first side did its work").isTrue()

        val rivalOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { rival() }
                } finally {
                    rivalDone.set(true)
                }
            }

        return Race(
            first = outcome { firstOutcome.get(20, TimeUnit.SECONDS) },
            rival = outcome { rivalOutcome.get(20, TimeUnit.SECONDS) },
        )
    }

    private fun holdUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (condition()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    private companion object {
        const val SLUG = "eg605-brand"
    }
}
