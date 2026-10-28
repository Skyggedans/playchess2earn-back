package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.tournament.TournamentPlayerPrize
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.http.HttpStatus
import java.math.BigDecimal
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
 *
 * The media consents (EG-604) are the other kind: a prize winner of a settled
 * campaign event lets the brand put them on a winner badge or name them in
 * its own posts. Nothing is paid for them, so the switch does not hold them
 * back, and they are asked only of somebody whose place paid.
 */
class SponsorConsentServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var campaigns: FakeSponsorCampaignRepository
    private lateinit var missions: FakeSponsorMissionRepository
    private lateinit var consents: FakeSponsorConsentRepository
    private lateinit var campaignEvents: FakeSponsorCampaignEventRepository
    private lateinit var users: FakeUserRepository
    private lateinit var missionService: MissionService
    private lateinit var resolver: MissionCandidateResolver
    private lateinit var tournamentQueries: TournamentQueryService
    private lateinit var campaign: SponsorCampaign

    /** The paid places the tournament side answers for, by event and player. */
    private val prizePlaces = mutableMapOf<Pair<String, Long>, TournamentPlayerPrize>()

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
        campaignEvents = FakeSponsorCampaignEventRepository()
        users = FakeUserRepository().apply {
            add(owner)
            add(player)
        }
        missionService = mock(MissionService::class.java)
        resolver = mock(MissionCandidateResolver::class.java)
        tournamentQueries = mock(TournamentQueryService::class.java)

        // A settled event's paid place, as `prizePlaceOf` reads it; nothing
        // for an unsettled event or a place without a prize
        // (TournamentPlayerPrizeTest pins that side against Postgres).
        doAnswer { invocation -> prizePlaces[invocation.arguments[0] as String to invocation.arguments[1] as Long] }
            .`when`(tournamentQueries)
            .prizePlaceOf(anyString(), anyLong())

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

        campaign = campaigns.save(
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
        assertThat(consent.textVersion).isEqualTo(NEWSLETTER_TEXT_VERSION)
        assertThat(consent.withdrawnAt).isNull()

        assertThat(signals().single().kind).isEqualTo(MissionSignalKind.CONSENT_GRANTED)
        assertThat(consents.all().single().evidence).isEqualTo("web:test-agent")
    }

    @Test
    fun `the newsletter sentence says the reward is kept and that withdrawing takes you off the brand's list at once`() {
        // Nothing tells a brand of a withdrawal: its list simply stops naming
        // the person (EG-604). The sentence says what happens, not more.
        val offer = service().offer(player.id!!, missionId)

        assertThat(offer.text).isEqualTo(
            "You agree that PlayChess2Earn may give NORDWING your email and nickname so it can e-mail you about " +
                "its own products. This is a paid mission: the reward is yours to keep, and withdrawing later does " +
                "not take it back. You can withdraw at any time from your consents, and you drop off NORDWING's " +
                "list of who agreed at once.",
        )
        assertThat(offer.textVersion).isEqualTo(NEWSLETTER_TEXT_VERSION)
    }

    @Test
    fun `a consent given on the earlier wording keeps it after the rewording`() {
        // The snapshot is the point: what somebody agreed to stays what they
        // agreed to, whatever the sentence says today.
        consents.save(
            SponsorConsent(
                userId = player.id!!,
                sponsorId = sponsors.all().single().id!!,
                campaignId = campaign.id,
                missionId = missionId,
                purpose = SponsorConsentPurpose.NEWSLETTER,
                shares = SponsorConsentPurpose.NEWSLETTER.shares,
                text = EARLIER_NEWSLETTER_TEXT,
                textVersion = "2026-08-24",
                grantedAt = LONG_AGO,
            ),
        )

        val service = service()

        assertThat(service.mine(player.id!!).single().text).isEqualTo(EARLIER_NEWSLETTER_TEXT)
        assertThat(service.forBrand("nordwing", owner.id!!).single().textVersion).isEqualTo("2026-08-24")
        assertThat(service.offer(player.id!!, missionId).text).doesNotContain("is told when you do")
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

    // ---- Media consents (EG-604) ---------------------------------------

    @Test
    fun `a prize winner of a settled campaign event is offered a winner badge, then a name in media`() {
        event("t-autumn")
        placed("t-autumn", player, place = 2)

        val offers = service().mediaOffers(player.id!!, "t-autumn")

        assertThat(offers.map { it.purpose }).containsExactly("WINNER_BADGE", "NAME_IN_MEDIA")
        // The fields that leave, named, as for the newsletter.
        assertThat(offers.map { it.shares }).containsExactly("nickname,avatar,placing", "nickname,placing")
        assertThat(offers).allSatisfy { offer ->
            assertThat(offer.campaignId).isEqualTo(campaign.id)
            assertThat(offer.sponsorSlug).isEqualTo("nordwing")
            assertThat(offer.sponsorName).isEqualTo("NORDWING")
            assertThat(offer.tournamentId).isEqualTo("t-autumn")
            assertThat(offer.place).isEqualTo(2)
            assertThat(offer.textVersion).isEqualTo(MEDIA_TEXT_VERSION)
            assertThat(offer.granted).isFalse()
            assertThat(offer.consentId).isNull()
            assertThat(offer.grantedAt).isNull()
        }
    }

    @Test
    fun `the two sentences name the brand, say what it may do, and say nothing is paid`() {
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        val offers = service().mediaOffers(player.id!!, "t-autumn")

        assertThat(offers[0].text).isEqualTo(
            "You agree that NORDWING may show your nickname, avatar and placing on a winner badge for events it " +
                "sponsors on PlayChess2Earn. Nothing is paid for this. You can withdraw at any time from your " +
                "consents, and you drop off NORDWING's list of who agreed at once.",
        )
        assertThat(offers[1].text).isEqualTo(
            "You agree that NORDWING may name you, with your nickname and placing, in its own posts and press about " +
                "events it sponsors on PlayChess2Earn. Nothing is paid for this. You can withdraw at any time from " +
                "your consents, and you drop off NORDWING's list of who agreed at once.",
        )
    }

    @Test
    fun `an event attached to the campaign at no boost asks its winners like a boosted one`() {
        // EG-605 attaches a brand's own events with no money on them; they are
        // still the brand's sponsored events.
        event("t-attached", boost = BigDecimal.ZERO)
        placed("t-attached", player, place = 3)

        val offers = service().mediaOffers(player.id!!, "t-attached")

        assertThat(offers.map { it.place }).containsExactly(3, 3)
        assertThat(offers.map { it.campaignId }).containsOnly(campaign.id)
    }

    @Test
    fun `nobody is asked without a paid place on the settled event`() {
        // A place with no prize, an event not yet settled and a player who did
        // not place all read as no prize place on the tournament side.
        event("t-autumn")
        placed("t-autumn", owner, place = 1)

        assertThat(service().mediaOffers(player.id!!, "t-autumn")).isEmpty()
    }

    @Test
    fun `a brand that may no longer spend asks nobody`() {
        // Owner decision, 2026-10-28 (EG-629): a suspended or closed brand is
        // not offered. The grant would be refused at the gate anyway, and
        // putting a consent form in front of a winner for a brand that cannot
        // use it is a question asked for nothing.
        placed("t-autumn", player, place = 1)

        listOf(SponsorStatus.RESTRICTED, SponsorStatus.CLOSED).forEach { status ->
            campaignEvents.deleteAll()

            // Through the event's own campaign, as the service reads it.
            val brand = sponsors.save(campaign.sponsor.copy(status = status))

            event(
                "t-autumn",
                inCampaign = campaigns.save(
                    SponsorCampaign(
                        id = campaign.id,
                        sponsor = brand,
                        name = campaign.name,
                        status = campaign.status,
                        missionBudget = campaign.missionBudget,
                        fundedByUserId = campaign.fundedByUserId,
                        fundedAt = campaign.fundedAt,
                    ),
                ),
            )

            assertThat(service().mediaOffers(player.id!!, "t-autumn"))
                .`as`("%s", status)
                .isEmpty()
        }
    }

    @Test
    fun `a cancelled campaign asks nobody`() {
        placed("t-autumn", player, place = 1)
        event("t-autumn", inCampaign = campaigns.save(campaign.copy(status = SponsorCampaignStatus.CANCELLED)))

        assertThat(service().mediaOffers(player.id!!, "t-autumn")).isEmpty()
    }

    @Test
    fun `a completed campaign still asks its winners`() {
        // The events it funded are real and the brand is named on them —
        // that is the whole case the status table makes for keeping a
        // RESTRICTED brand's page up, and a settled campaign is the ordinary
        // state for an event whose prizes have just been paid.
        placed("t-autumn", player, place = 1)
        event("t-autumn", inCampaign = campaigns.save(campaign.copy(status = SponsorCampaignStatus.COMPLETED)))

        assertThat(service().mediaOffers(player.id!!, "t-autumn")).hasSize(2)
    }

    @Test
    fun `a winner of an event in no campaign is asked by no brand`() {
        placed("t-unsponsored", player, place = 1)

        assertThat(service().mediaOffers(player.id!!, "t-unsponsored")).isEmpty()
    }

    @Test
    fun `agreeing stores the sentence with the campaign it came through and pays nothing`() {
        event("t-autumn")
        placed("t-autumn", player, place = 2)

        val consent = service().grantMedia(player.id!!, campaign.id!!, "NAME_IN_MEDIA", "web:test-agent")

        assertThat(consent.purpose).isEqualTo("NAME_IN_MEDIA")
        assertThat(consent.shares).isEqualTo("nickname,placing")
        assertThat(consent.text).startsWith("You agree that NORDWING may name you, with your nickname and placing")
        assertThat(consent.textVersion).isEqualTo(MEDIA_TEXT_VERSION)
        assertThat(consent.sponsorSlug).isEqualTo("nordwing")
        assertThat(consent.campaignId).isEqualTo(campaign.id)
        assertThat(consent.withdrawnAt).isNull()

        val row = consents.all().single()

        assertThat(row.sponsorId).isEqualTo(sponsors.all().single().id)
        assertThat(row.campaignId).isEqualTo(campaign.id)
        assertThat(row.missionId).isNull()
        assertThat(row.text).isEqualTo(consent.text)
        assertThat(row.evidence).isEqualTo("web:test-agent")
        // No mission and no reward: nothing anywhere counts this as earned.
        assertThat(signals()).isEmpty()
    }

    @Test
    fun `agreeing again refreshes the time and the campaign on the brand's one row`() {
        // Per brand, not per campaign: the unique key is user, brand and
        // purpose, so the later campaign takes the row over.
        val spring = secondCampaign()

        event("t-autumn")
        placed("t-autumn", player, place = 1)
        event("t-spring", inCampaign = spring)
        placed("t-spring", player, place = 4)

        val service = service()
        val first = service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null)

        backdate(consents.all().single())

        val again = service.grantMedia(player.id!!, spring.id!!, "WINNER_BADGE", null)
        val row = consents.all().single()

        assertThat(again.id).isEqualTo(first.id)
        assertThat(row.campaignId).isEqualTo(spring.id)
        assertThat(row.grantedAt).isAfter(LONG_AGO)
        assertThat(again.grantedAt).isEqualTo(row.grantedAt.time)
    }

    @Test
    fun `agreeing twice, or again after withdrawing, keeps one row that stands`() {
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        val service = service()
        val first = service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null)

        service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null)
        service.withdraw(player.id!!, first.id)
        service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null)

        assertThat(consents.all()).hasSize(1)
        assertThat(consents.all().single().withdrawnAt).isNull()
    }

    @Test
    fun `only the two media purposes can be agreed to this way`() {
        // The newsletter is the paid mission's, behind its own switch; and a
        // purpose nobody wrote a sentence for is no purpose at all.
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        listOf("NEWSLETTER", "PRESS_KIT", "winner_badge", "").forEach { purpose ->
            assertThatThrownBy { service().grantMedia(player.id!!, campaign.id!!, purpose, null) }
                .`as`(purpose)
                .isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                }
        }

        assertThat(consents.all()).isEmpty()
    }

    @Test
    fun `nobody without a paid place on a settled event of that campaign can agree to it`() {
        val spring = secondCampaign()

        event("t-autumn")
        placed("t-autumn", owner, place = 1)
        // A paid place in another of the brand's campaigns is not this one.
        event("t-spring", inCampaign = spring)
        placed("t-spring", player, place = 1)

        listOf(campaign.id!!, 999L).forEach { campaignId ->
            assertThatThrownBy { service().grantMedia(player.id!!, campaignId, "WINNER_BADGE", null) }
                .isInstanceOfSatisfying(ApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
                }
        }

        assertThat(consents.all()).isEmpty()
    }

    @Test
    fun `a consent is the brand's, so its other events show it as given`() {
        val spring = secondCampaign()

        event("t-autumn")
        placed("t-autumn", player, place = 1)
        event("t-spring", inCampaign = spring)
        placed("t-spring", player, place = 2)

        val service = service()
        val given = service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null)

        val offers = service.mediaOffers(player.id!!, "t-spring").associateBy { it.purpose }

        assertThat(offers.getValue("WINNER_BADGE").granted).isTrue()
        assertThat(offers.getValue("WINNER_BADGE").consentId).isEqualTo(given.id)
        assertThat(offers.getValue("WINNER_BADGE").grantedAt).isEqualTo(given.grantedAt)
        assertThat(offers.getValue("WINNER_BADGE").campaignId).isEqualTo(spring.id)
        assertThat(offers.getValue("NAME_IN_MEDIA").granted).isFalse()
        assertThat(offers.getValue("NAME_IN_MEDIA").consentId).isNull()
    }

    @Test
    fun `a newsletter consent to the same brand is not a media one`() {
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        val service = service()

        service.grant(player.id!!, missionId, null)

        assertThat(service.mediaOffers(player.id!!, "t-autumn")).noneSatisfy { assertThat(it.granted).isTrue() }
    }

    @Test
    fun `the switch for paid consent does not hold back an unpaid one`() {
        // consent-missions-enabled exists for consent bought with a reward.
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        val service = service(isEnabled = false)

        assertThat(service.mediaOffers(player.id!!, "t-autumn")).hasSize(2)
        assertThat(service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null).withdrawnAt).isNull()
    }

    @Test
    fun `the brand's list names who agreed and through which campaign, and a withdrawal takes them off it`() {
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        val service = service()
        val given = service.grantMedia(player.id!!, campaign.id!!, "NAME_IN_MEDIA", null)
        val listed = service.forBrand("nordwing", owner.id!!).single()

        assertThat(listed.nickname).isEqualTo("a.holm")
        assertThat(listed.campaignId).isEqualTo(campaign.id)
        assertThat(listed.purpose).isEqualTo("NAME_IN_MEDIA")

        // Withdrawn the way every consent is: DELETE /missions/consents/{id}.
        val withdrawn = service.withdraw(player.id!!, given.id)

        assertThat(withdrawn.withdrawnAt).isNotNull()
        assertThat(service.forBrand("nordwing", owner.id!!)).isEmpty()
        assertThat(consents.all()).hasSize(1)
        assertThat(service.mediaOffers(player.id!!, "t-autumn").single { it.purpose == "NAME_IN_MEDIA" }.granted)
            .isFalse()
    }

    @Test
    fun `a player's own list carries the campaign and never a nickname`() {
        event("t-autumn")
        placed("t-autumn", player, place = 1)

        val service = service()

        service.grantMedia(player.id!!, campaign.id!!, "WINNER_BADGE", null)

        val mine = service.mine(player.id!!).single()

        assertThat(mine.campaignId).isEqualTo(campaign.id)
        assertThat(mine.nickname).isNull()
    }

    private fun service(isEnabled: Boolean = true) = SponsorConsentService(
        consentRepository = consents,
        missionRepository = missions,
        sponsorRepository = sponsors,
        missionService = missionService,
        resolver = resolver,
        guard = SponsorGuard(sponsors, members),
        // The text versions are the defaults, so the assertions on them pin
        // what ships.
        properties = SponsorProperties(consentMissionsEnabled = isEnabled),
        campaignEventRepository = campaignEvents,
        tournamentQueryService = tournamentQueries,
        userRepository = users,
    )

    /** One of [inCampaign]'s events: boosted, or attached at no boost (EG-605). */
    private fun event(
        tournamentId: String,
        inCampaign: SponsorCampaign = campaign,
        boost: BigDecimal = BigDecimal("100.00"),
    ): SponsorCampaignEvent = campaignEvents.save(
        SponsorCampaignEvent(campaign = inCampaign, tournamentId = tournamentId, boost = boost),
    )

    /** [user] finished the settled [tournamentId] in [place], and it paid. */
    private fun placed(tournamentId: String, user: User, place: Int) {
        prizePlaces[tournamentId to user.id!!] = TournamentPlayerPrize(place, BigDecimal("40.00"))
    }

    private fun secondCampaign(): SponsorCampaign = campaigns.save(
        SponsorCampaign(
            sponsor = sponsors.all().single(),
            name = "Spring",
            status = SponsorCampaignStatus.LIVE,
            fundedAt = Date(),
        ),
    )

    /** Moves a stored grant back in time, so a fresh one can be told from it. */
    private fun backdate(row: SponsorConsent) {
        consents.save(
            SponsorConsent(
                id = row.id,
                userId = row.userId,
                sponsorId = row.sponsorId,
                campaignId = row.campaignId,
                missionId = row.missionId,
                purpose = row.purpose,
                shares = row.shares,
                text = row.text,
                textVersion = row.textVersion,
                grantedAt = LONG_AGO,
                withdrawnAt = row.withdrawnAt,
                evidence = row.evidence,
            ),
        )
    }

    private fun signals(): List<MissionSignal> = mockingDetails(missionService)
        .invocations
        .filter { it.method.name == "record" }
        .map { it.arguments[0] as MissionSignal }

    private companion object {
        const val NEWSLETTER_TEXT_VERSION = "2026-10-17"
        const val MEDIA_TEXT_VERSION = "2026-10-17"

        /** The newsletter sentence before EG-604 reworded it, as a stored row still carries it. */
        const val EARLIER_NEWSLETTER_TEXT =
            "You agree that PlayChess2Earn may give NORDWING your email and nickname so it can e-mail you about " +
                "its own products. This is a paid mission: the reward is yours to keep, and withdrawing later does " +
                "not take it back. You can withdraw at any time from your consents, and NORDWING is told when you do."

        val LONG_AGO: Date = Date.from(Instant.parse("2026-01-01T00:00:00Z"))
    }
}
