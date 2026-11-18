package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.sponsor.dto.SponsorPersonDto
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.copy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * The person card on a brand's public page.
 *
 * It is the one place a visitor can reach a human behind the brand, so it has
 * to carry what the client needs to open a conversation — the account's id —
 * and to say honestly whether that conversation can happen. A "Message" button
 * that ends in "this player only accepts messages from friends" is worse than
 * no button, so [SponsorPersonDto.acceptsMessages] reads the same policy the
 * DM guard enforces, with the same default for an account that never opened
 * its settings.
 */
class SponsorPublicPageTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var settings: FakeUserSettingsRepository
    private lateinit var service: SponsorQueryService
    private lateinit var brand: Sponsor

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        settings = FakeUserSettingsRepository()
        brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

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
                userSettingsRepository = settings,
                beaconService = mock(SponsorBeaconService::class.java),
            )
    }

    @Test
    fun `the person carries the billing member's account id, nickname, avatar and role`() {
        bill(testUser(7, "m.lindqvist").copy(avatarUrl = "https://cdn.example.com/a/7.png"))

        val person = person()

        assertThat(person.userId).isEqualTo(7L)
        assertThat(person.nickname).isEqualTo("m.lindqvist")
        assertThat(person.avatarUrl).isEqualTo("https://cdn.example.com/a/7.png")
        assertThat(person.role).isEqualTo("OWNER")
    }

    @Test
    fun `the name is the first and last name joined by a space`() {
        bill(testUser(7).copy(firstName = "Maja", lastName = "Lindqvist"))

        assertThat(person().name).isEqualTo("Maja Lindqvist")
    }

    @Test
    fun `stray spaces around either name do not reach the card`() {
        bill(testUser(7).copy(firstName = "  Maja ", lastName = " Lindqvist  "))

        assertThat(person().name).isEqualTo("Maja Lindqvist")
    }

    @Test
    fun `a first name alone is the whole name, with no trailing space`() {
        bill(testUser(7).copy(firstName = "Maja", lastName = null))

        assertThat(person().name).isEqualTo("Maja")
    }

    @Test
    fun `a last name alone is the whole name, with no leading space`() {
        bill(testUser(7).copy(firstName = "   ", lastName = "Lindqvist"))

        assertThat(person().name).isEqualTo("Lindqvist")
    }

    @Test
    fun `no name at all is null, not an empty string`() {
        bill(testUser(7).copy(firstName = null, lastName = null))

        assertThat(person().name).isNull()
    }

    @Test
    fun `names that are only spaces are null, not a blank line`() {
        bill(testUser(7).copy(firstName = "  ", lastName = ""))

        assertThat(person().name).isNull()
    }

    @Test
    fun `a person who takes messages from everyone accepts messages`() {
        bill(testUser(7))
        settings.add(UserSettings(userId = 7, messagePolicy = AudiencePolicy.EVERYONE))

        assertThat(person().acceptsMessages).isTrue()
    }

    @Test
    fun `a person who takes messages from friends only does not, to a visitor`() {
        bill(testUser(7))
        settings.add(UserSettings(userId = 7, messagePolicy = AudiencePolicy.FRIENDS))

        assertThat(person().acceptsMessages).isFalse()
    }

    @Test
    fun `a person who takes messages from nobody does not`() {
        bill(testUser(7))
        settings.add(UserSettings(userId = 7, messagePolicy = AudiencePolicy.NOBODY))

        assertThat(person().acceptsMessages).isFalse()
    }

    @Test
    fun `a person who never opened settings does not, as the DM guard reads a missing row`() {
        // FRIENDS when the row is missing, as `DirectMessageAdapter` reads it:
        // a button the guard would then refuse is the bug this field prevents.
        bill(testUser(7))

        assertThat(person().acceptsMessages).isFalse()
    }

    @Test
    fun `another account's settings are not read as the person's`() {
        bill(testUser(7))
        settings.add(UserSettings(userId = 8, messagePolicy = AudiencePolicy.EVERYONE))

        assertThat(person().acceptsMessages).isFalse()
    }

    @Test
    fun `a brand nobody is billing for yet has no person`() {
        // A member, but not the billing one: the card is about whose balance
        // carries the brand's money, so somebody else on the team is not it.
        members.save(SponsorMember(sponsor = brand, user = testUser(7), role = SponsorRole.ANALYST))

        assertThat(service.publicPage(brand.slug).person).isNull()
    }

    private fun bill(user: User) {
        members.save(SponsorMember(sponsor = brand, user = user, role = SponsorRole.OWNER, isBilling = true))
    }

    private fun person(): SponsorPersonDto = service.publicPage(brand.slug).person!!
}
