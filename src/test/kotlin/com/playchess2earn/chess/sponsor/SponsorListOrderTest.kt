package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import javax.sql.DataSource

/**
 * A brand's and a player's sponsor lists read newest first by when things
 * happened, not by id (EG-513).
 *
 * Ids come from a block of 50 per JVM, so with two replicas the later row can
 * carry the lower id. Each case here writes the newer row first, then dates
 * the rows.
 */
class SponsorListOrderTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var consents: SponsorConsentRepository

    @Autowired private lateinit var auditEvents: SponsorAuditEventRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var dataSource: DataSource

    private val guard = mock(SponsorGuard::class.java)

    private lateinit var jdbc: JdbcTemplate
    private lateinit var player: User
    private lateinit var brand: Sponsor
    private lateinit var other: Sponsor
    private lateinit var third: Sponsor

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    @BeforeEach
    fun setUp() {
        jdbc = JdbcTemplate(dataSource)
        player = users.save(User(email = "sponsor-order@example.com", nickname = "sponsororder", roles = listOf(UserRole.USER)))
        brand = sponsors.save(Sponsor(slug = "order-brand", name = "Order Brand"))
        other = sponsors.save(Sponsor(slug = "order-other", name = "Order Other"))
        third = sponsors.save(Sponsor(slug = "order-third", name = "Order Third"))
        given(guard.require(brand.slug, player.id!!, SponsorCapability.VIEW))
            .willReturn(SponsorAccess(brand, mock(SponsorMember::class.java)))
    }

    @Test
    fun `a brand's campaigns list the one created last first, though it holds the lower id`() {
        val spring = campaign("Spring cup", createdAt = now)
        val winter = campaign("Winter cup", createdAt = now.minus(90, ChronoUnit.DAYS))
        settle()

        val listed = campaignService().list(brand.slug, player.id!!)

        assertThat(listed.map { it.id }).containsExactly(spring.id, winter.id)
    }

    @Test
    fun `a player's consents list the one agreed to last first`() {
        // Granted a minute ago, on the replica with the lower block.
        val recent = consent(other, grantedAt = now.minus(1, ChronoUnit.MINUTES))
        val older = consent(brand, grantedAt = now.minus(30, ChronoUnit.DAYS))
        // Agreed to first of all, withdrawn, and agreed to again just now: a
        // re-grant writes the same row, so it was created long ago.
        val renewed = consent(third, grantedAt = now, createdAt = now.minus(60, ChronoUnit.DAYS))
        settle()

        val listed = consentService().mine(player.id!!)

        assertThat(listed.map { it.id }).containsExactly(renewed.id, recent.id, older.id)
    }

    @Test
    fun `a brand's audit trail lists the event written last first, though it holds the lower id`() {
        // Nothing lists the trail yet; the query is there for whoever does.
        val launched = auditEvents.save(SponsorAuditEvent(sponsorId = brand.id!!, action = "CAMPAIGN_LAUNCHED"))
        val registered = auditEvents.save(SponsorAuditEvent(sponsorId = brand.id!!, action = SponsorAuditEvent.REGISTERED))
        settle()
        val dated = "update sponsor_audit_events set created_at = ? where id = ?"
        jdbc.update(dated, Timestamp.from(now), launched.id)
        jdbc.update(dated, Timestamp.from(now.minus(7, ChronoUnit.DAYS)), registered.id)

        assertThat(auditEvents.findTop100BySponsorIdOrderByCreatedAtDescIdDesc(brand.id!!).map { it.id })
            .containsExactly(launched.id, registered.id)
    }

    private fun campaign(
        name: String,
        createdAt: Instant,
    ): SponsorCampaign {
        val saved = campaigns.save(SponsorCampaign(sponsor = brand, name = name))
        settle()
        jdbc.update("update sponsor_campaigns set created_at = ? where id = ?", Timestamp.from(createdAt), saved.id)

        return saved
    }

    private fun consent(
        sponsor: Sponsor,
        grantedAt: Instant,
        createdAt: Instant = grantedAt,
    ): SponsorConsent {
        val saved =
            consents.save(
                SponsorConsent(
                    userId = player.id!!,
                    sponsorId = sponsor.id!!,
                    purpose = SponsorConsentPurpose.NEWSLETTER,
                    shares = SponsorConsentPurpose.NEWSLETTER.shares,
                    text = "${sponsor.name} may e-mail you",
                    textVersion = "v1",
                    grantedAt = Date.from(grantedAt),
                ),
            )
        settle()
        jdbc.update("update sponsor_consents set created_at = ? where id = ?", Timestamp.from(createdAt), saved.id)

        return saved
    }

    private fun campaignService() =
        SponsorCampaignService(
            sponsorRepository = sponsors,
            campaignRepository = campaigns,
            campaignEventRepository = mock(SponsorCampaignEventRepository::class.java),
            missionRepository = mock(SponsorMissionRepository::class.java),
            missionService = mock(MissionService::class.java),
            quizService = mock(SponsorQuizService::class.java),
            memberRepository = mock(SponsorMemberRepository::class.java),
            settlementRepository = mock(SponsorSettlementRepository::class.java),
            auditRepository = mock(SponsorAuditEventRepository::class.java),
            moneyService = mock(MoneyService::class.java),
            guard = guard,
            gates = mock(SponsorGates::class.java),
            mapper = mock(SponsorMapper::class.java),
            tournamentQueryService = mock(TournamentQueryService::class.java),
            properties = SponsorProperties(),
            moneyProperties = MoneyProperties(),
        )

    private fun consentService() =
        SponsorConsentService(
            consentRepository = consents,
            missionRepository = mock(SponsorMissionRepository::class.java),
            sponsorRepository = sponsors,
            missionService = mock(MissionService::class.java),
            resolver = mock(MissionCandidateResolver::class.java),
            guard = guard,
            properties = SponsorProperties(),
            campaignEventRepository = mock(SponsorCampaignEventRepository::class.java),
            tournamentQueryService = mock(TournamentQueryService::class.java),
            userRepository = users,
        )

    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }
}
