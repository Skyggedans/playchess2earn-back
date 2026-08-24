package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import java.time.Instant
import java.util.Date

/**
 * The only mission that trades in personal data.
 *
 * What has to be true, and is asserted here rather than described in a policy
 * document: the wording is snapshotted so a brand cannot rewrite what people
 * agreed to; withdrawal keeps the row, because deleting it destroys the
 * evidence; the reward stays paid, because a withdrawal that cost money would
 * make the consent something other than freely given; and none of it is
 * reachable at all while the switch is off.
 */
class SponsorConsentServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var consents: FakeSponsorConsentRepository
    private lateinit var missionService: MissionService
    private lateinit var resolver: MissionCandidateResolver

    private val owner = testUser(1, "m.lindqvist")
    private val player = testUser(2, "a.holm")

    private var missionId: Long = 0

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        campaigns = FakeSponsorCampaignRepository()
        missions = FakeSponsorMissionRepository()
        consents = FakeSponsorConsentRepository()
        missionService = mock(MissionService::class.java)
        resolver = mock(MissionCandidateResolver::class.java)

        org.mockito.Mockito.doAnswer { invocation ->
            MissionCandidate(
                userId = invocation.arguments[0] as Long,
                reputation = 80,
                registeredAt = Instant.parse("2020-01-01T00:00:00Z"),
                isLocked = false,
                hasJoinedEvent = true,
            )
        }.`when`(resolver).resolve(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any())

        val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        members.save(SponsorMember(sponsor = brand, user = owner, role = SponsorRole.OWNER, isBilling = true))

        val campaign = campaigns.save(
            SponsorCampaign(sponsor = brand, name = "Autumn", status = SponsorCampaignStatus.LIVE, fundedAt = Date()),
        )

        missionId = missions.save(
            SponsorMission(
                campaign = campaign,
                template = MissionTemplate.NEWSLETTER_OPT_IN,
                status = SponsorMissionStatus.ACTIVE,
            ),
        ).id!!
    }

    @Test
    fun `with the switch off there is no such mission to agree to`() {
        // Not a 403 and not a disabled button: the feature is not on, and a
        // player should not learn it exists from an error message.
        val service = service(isEnabled = false)

        assertThatThrownBy { service.offer(player.id!!, missionId) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No such mission")

        assertThatThrownBy { service.grant(player.id!!, missionId, null) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No such mission")
    }

    @Test
    fun `the offer names the brand and the exact fields that leave`() {
        val offer = service().offer(player.id!!, missionId)

        assertThat(offer.sponsorName).isEqualTo("NORDWING")
        // "marketing" is not a purpose anybody can consent to.
        assertThat(offer.shares).isEqualTo("email,nickname")
        assertThat(offer.text).contains("NORDWING")
        assertThat(offer.text).contains("email and nickname")
        assertThat(offer.granted).isFalse()
    }

    @Test
    fun `the copy says the reward is kept and withdrawal is free`() {
        // The mitigation for paying for consent at all. If it stopped being
        // true, this sentence would be a lie in front of a legal record.
        val offer = service().offer(player.id!!, missionId)

        assertThat(offer.text).contains("yours to keep")
        assertThat(offer.text).contains("withdraw at any time")
    }

    @Test
    fun `granting stores the wording verbatim and tells the mission`() {
        val consent = service().grant(player.id!!, missionId, "web:test-agent")

        assertThat(consent.text).contains("NORDWING")
        assertThat(consent.textVersion).isEqualTo("2026-08-24")
        assertThat(consent.withdrawnAt).isNull()

        assertThat(signals().single().kind).isEqualTo(MissionSignalKind.CONSENT_GRANTED)
        assertThat(consents.all().single().evidence).isEqualTo("web:test-agent")
    }

    @Test
    fun `a brand editing its blurb cannot change what was already agreed to`() {
        // The record is a snapshot, not a reference. This is the whole reason
        // `text` is a column and not a join.
        val granted = service().grant(player.id!!, missionId, null)
        val storedText = consents.all().single().text

        // Whatever the brand renames itself to afterwards, the row is unchanged.
        sponsors.save(sponsors.all().single().copy(name = "Something Else"))

        assertThat(consents.all().single().text).isEqualTo(storedText)
        assertThat(granted.text).isEqualTo(storedText)
    }

    @Test
    fun `withdrawing keeps the row and records when`() {
        val service = service()
        val granted = service.grant(player.id!!, missionId, null)

        val withdrawn = service.withdraw(player.id!!, granted.id)

        assertThat(withdrawn.withdrawnAt).isNotNull()
        // Deleting it would destroy the evidence that consent was ever given.
        assertThat(consents.all()).hasSize(1)
    }

    @Test
    fun `a withdrawn consent drops off the brand's list entirely`() {
        // Not marked — absent. A brand exporting this must not be able to read
        // a withdrawal as a soft no.
        val service = service()
        val granted = service.grant(player.id!!, missionId, null)

        assertThat(service.forBrand("nordwing", owner.id!!)).hasSize(1)

        service.withdraw(player.id!!, granted.id)

        assertThat(service.forBrand("nordwing", owner.id!!)).isEmpty()
    }

    @Test
    fun `re-granting reuses the row rather than writing a history of toggles`() {
        val service = service()
        val granted = service.grant(player.id!!, missionId, null)

        service.withdraw(player.id!!, granted.id)
        service.grant(player.id!!, missionId, null)

        assertThat(consents.all()).hasSize(1)
        assertThat(consents.all().single().withdrawnAt).isNull()
    }

    @Test
    fun `somebody else's consent is invisible rather than forbidden`() {
        val service = service()
        val granted = service.grant(player.id!!, missionId, null)

        assertThatThrownBy { service.withdraw(owner.id!!, granted.id) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("No such consent")
    }

    @Test
    fun `a player's own list keeps what they withdrew`() {
        val service = service()
        val granted = service.grant(player.id!!, missionId, null)

        service.withdraw(player.id!!, granted.id)

        val mine = service.mine(player.id!!)

        assertThat(mine).hasSize(1)
        assertThat(mine.single().withdrawnAt).isNotNull()
    }

    private fun service(isEnabled: Boolean = true) = SponsorConsentService(
        consentRepository = consents,
        missionRepository = missions,
        sponsorRepository = sponsors,
        missionService = missionService,
        resolver = resolver,
        guard = SponsorGuard(sponsors, members),
        properties = SponsorProperties(
            consentMissionsEnabled = isEnabled,
            consentTextVersion = "2026-08-24",
        ),
    )

    private fun signals(): List<MissionSignal> = mockingDetails(missionService)
        .invocations
        .filter { it.method.name == "record" }
        .map { it.arguments[0] as MissionSignal }
}
