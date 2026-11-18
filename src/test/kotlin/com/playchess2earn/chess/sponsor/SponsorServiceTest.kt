package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.SponsorCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMemberAddDto
import com.playchess2earn.chess.sponsor.dto.SponsorUpdateDto
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.junit.jupiter.api.Test

/**
 * The invariants a brand has to keep, exercised through the service that keeps
 * them. The partial unique index backs the billing rule at the database level;
 * these are about the refusals a caller actually sees.
 */
class SponsorServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var audit: FakeSponsorAuditEventRepository
    private lateinit var users: FakeUserRepository
    private lateinit var service: SponsorService

    private val founder = testUser(1, "m.lindqvist")
    private val colleague = testUser(2, "j.berg")
    private val outsider = testUser(3, "a.holm")

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        audit = FakeSponsorAuditEventRepository()
        users = FakeUserRepository()

        listOf(founder, colleague, outsider).forEach(users::add)

        val properties = SponsorProperties()

        service = SponsorService(
            sponsorRepository = sponsors,
            sponsorMemberRepository = members,
            auditRepository = audit,
            userRepository = users,
            guard = SponsorGuard(sponsors, members),
            mapper = SponsorMapper(),
            properties = properties,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
        )
    }

    private fun register(name: String = "Nordwing Aviation") =
        service.register(founder.id!!, SponsorCreateDto(name = name, category = "AVIATION_TRAVEL"))

    @Test
    fun `registering makes the founder an owner who also holds the budget`() {
        val brand = register()

        assertThat(brand.slug).isEqualTo("nordwing-aviation")
        assertThat(brand.status).isEqualTo("DRAFT")
        assertThat(brand.members).singleElement().satisfies({
            assertThat(it.nickname).isEqualTo("m.lindqvist")
            assertThat(it.role).isEqualTo("OWNER")
            assertThat(it.isBilling).isTrue()
        })
    }

    @Test
    fun `an unconfirmed account cannot register a brand`() {
        val unconfirmed = users.add(testUser(9, "fresh", emailConfirmedAt = null))

        assertThatThrownBy {
            service.register(unconfirmed.id!!, SponsorCreateDto(name = "Fresh Co", category = "TECH"))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Confirm your e-mail")
    }

    @Test
    fun `a slug collision gets a suffix rather than a 500`() {
        val first = register()
        val second = register()

        assertThat(first.slug).isEqualTo("nordwing-aviation")
        assertThat(second.slug).startsWith("nordwing-aviation-")
        assertThat(second.slug).isNotEqualTo(first.slug)
    }

    @Test
    fun `a name that would collide with a route gets a suffix instead`() {
        val brand = service.register(founder.id!!, SponsorCreateDto(name = "Sponsors", category = "TECH"))

        assertThat(brand.slug).isNotEqualTo("sponsors")
        assertThat(brand.slug).startsWith("sponsors-")
    }

    @Test
    fun `a name that would collide with the placements route gets a suffix too`() {
        val brand = service.register(founder.id!!, SponsorCreateDto(name = "Placements", category = "TECH"))

        assertThat(brand.slug).isNotEqualTo("placements")
        assertThat(brand.slug).startsWith("placements-")
    }

    @Test
    fun `a name that would collide with the mission catalog route gets a suffix too`() {
        // `/sponsors/mission-templates` is the public catalog (EG-599). A brand
        // living at that address could never be opened, and would read as the
        // platform's own page while it lasted.
        val brand = service.register(founder.id!!, SponsorCreateDto(name = "Mission Templates", category = "TECH"))

        assertThat(brand.slug).isNotEqualTo("mission-templates")
        assertThat(brand.slug).startsWith("mission-templates-")
    }

    @Test
    fun `every mutation writes an audit row naming the actor`() {
        val brand = register()

        service.update(brand.slug, founder.id!!, SponsorUpdateDto(accent = "#C9D645"))
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "MANAGER"))

        assertThat(audit.actions()).containsExactly(
            SponsorAuditEvent.REGISTERED,
            SponsorAuditEvent.UPDATED,
            SponsorAuditEvent.MEMBER_ADDED,
        )
        assertThat(audit.all()).allSatisfy({ assertThat(it.actorUserId).isEqualTo(founder.id) })
    }

    @Test
    fun `an accent is stored lowercased so the header colour never depends on typing`() {
        val brand = register()

        val updated = service.update(brand.slug, founder.id!!, SponsorUpdateDto(accent = "#C9D645"))

        assertThat(updated.accent).isEqualTo("#c9d645")
    }

    @Test
    fun `a field the edit form did not carry is left alone rather than cleared`() {
        val brand = register()
        service.update(brand.slug, founder.id!!, SponsorUpdateDto(about = "Backing rapid chess."))

        val updated = service.update(brand.slug, founder.id!!, SponsorUpdateDto(accent = "#c9d645"))

        assertThat(updated.about).isEqualTo("Backing rapid chess.")
    }

    @Test
    fun `an analyst cannot edit the brand kit`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "ANALYST"))

        assertThatThrownBy {
            service.update(brand.slug, colleague.id!!, SponsorUpdateDto(accent = "#000000"))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("does not allow this")
    }

    @Test
    fun `somebody who is not on the brand cannot see it at all`() {
        val brand = register()

        assertThatThrownBy { service.brand(brand.slug, outsider.id!!) }
            .isInstanceOf(ApiException::class.java)
            // 404, not 403: a private brand must not confirm it exists.
            .hasMessageContaining("No such brand")
    }

    @Test
    fun `the last owner cannot be removed`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "FINANCE"))
        service.setBilling(brand.slug, founder.id!!, colleague.id!!)

        assertThatThrownBy { service.removeMember(brand.slug, founder.id!!, founder.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("needs an owner")
    }

    @Test
    fun `the last owner cannot be demoted either`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "FINANCE"))
        service.setBilling(brand.slug, founder.id!!, colleague.id!!)

        assertThatThrownBy { service.changeRole(brand.slug, founder.id!!, founder.id!!, "ANALYST") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("needs an owner")
    }

    @Test
    fun `promoting a colleague to owner lets the founder leave`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "OWNER"))
        service.setBilling(brand.slug, founder.id!!, colleague.id!!)

        val after = service.removeMember(brand.slug, founder.id!!, founder.id!!)

        assertThat(after.members).singleElement().satisfies({
            assertThat(it.nickname).isEqualTo("j.berg")
            assertThat(it.isBilling).isTrue()
        })
    }

    @Test
    fun `an owner with an unconfirmed e-mail does not count as the one who remains`() {
        // An owner we cannot reach is the same problem one step later.
        val unreachable = users.add(testUser(4, "ghost", emailConfirmedAt = null))
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("ghost", "OWNER"))
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "FINANCE"))
        service.setBilling(brand.slug, founder.id!!, colleague.id!!)

        assertThatThrownBy { service.removeMember(brand.slug, founder.id!!, founder.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("needs an owner")
        assertThat(unreachable.emailConfirmedAt).isNull()
    }

    @Test
    fun `the member holding the budget cannot be removed before billing moves`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "OWNER"))

        assertThatThrownBy { service.removeMember(brand.slug, founder.id!!, founder.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("holds this brand's budget")
    }

    @Test
    fun `moving billing leaves exactly one member holding it`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "FINANCE"))

        val after = service.setBilling(brand.slug, founder.id!!, colleague.id!!)

        assertThat(after.members.filter { it.isBilling }).singleElement().satisfies({
            assertThat(it.nickname).isEqualTo("j.berg")
        })
    }

    @Test
    fun `a manager cannot be made to hold the budget`() {
        // Billing sits on a balance, and a manager may not commit the brand's money.
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "MANAGER"))

        assertThatThrownBy { service.setBilling(brand.slug, founder.id!!, colleague.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("cannot hold the brand's budget")
    }

    @Test
    fun `the billing member cannot be demoted out of being able to pay`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "OWNER"))

        assertThatThrownBy { service.changeRole(brand.slug, founder.id!!, founder.id!!, "MANAGER") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Move billing")
    }

    @Test
    fun `a manager cannot add members`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "MANAGER"))

        assertThatThrownBy {
            service.addMember(brand.slug, colleague.id!!, SponsorMemberAddDto("a.holm", "ANALYST"))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("does not allow this")
    }

    @Test
    fun `the same person cannot be added twice`() {
        val brand = register()
        service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "MANAGER"))

        assertThatThrownBy {
            service.addMember(brand.slug, founder.id!!, SponsorMemberAddDto("j.berg", "ANALYST"))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already on this brand")
    }

    @Test
    fun `verifying makes the brand public and lets it spend`() {
        val brand = register()
        service.submitForReview(brand.slug, founder.id!!)

        val verified = service.verify(brand.slug, outsider.id!!)

        assertThat(verified.status).isEqualTo("VERIFIED")
        assertThat(verified.canSpend).isTrue()
        assertThat(verified.verifiedAt).isNotNull()
        assertThat(audit.actions()).contains(SponsorAuditEvent.VERIFIED)
    }

    @Test
    fun `a blocked category cannot be submitted or verified`() {
        val brand = service.register(
            founder.id!!,
            SponsorCreateDto(name = "Smoke Co", category = "TOBACCO"),
        )

        assertThatThrownBy { service.submitForReview(brand.slug, founder.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("do not carry")
        assertThatThrownBy { service.verify(brand.slug, outsider.id!!) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("cannot be verified")
    }

    @Test
    fun `a restricted category may still be verified, by a human`() {
        // RESTRICTED means "not self-serve", not "never" — the call is
        // jurisdictional and a reviewer makes it.
        val brand = service.register(founder.id!!, SponsorCreateDto(name = "Betwing", category = "BETTING"))

        val verified = service.verify(brand.slug, outsider.id!!)

        assertThat(verified.status).isEqualTo("VERIFIED")
        assertThat(verified.categoryPolicy).isEqualTo("RESTRICTED")
    }

    @Test
    fun `an unknown category is refused rather than defaulted to OTHER`() {
        assertThatThrownBy {
            service.register(founder.id!!, SponsorCreateDto(name = "Zeppelin Co", category = "ZEPPELIN"))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Unknown category")
    }

    @Test
    fun `a closed brand drops off its members' brand list`() {
        val brand = register()

        service.close(brand.slug, founder.id!!)

        assertThat(service.myBrands(founder.id!!)).isEmpty()
        assertThat(audit.actions()).contains(SponsorAuditEvent.CLOSED)
    }

    @Test
    fun `the tier catalog comes from config and Event and Series are sold self-serve`() {
        // Title Partner promises features that are not built; a working "Start
        // now" on it would be selling them. Series went self-serve (EG-606)
        // once its own list sold nothing planned.
        val tiers = service.packages()

        assertThat(tiers.filter { it.selfServe }.map { it.id }).containsExactly("event", "series")
        assertThat(tiers.first { it.id == "title" }.fromUsd).isNull()
    }

    @Test
    fun `each tier carries the floor a campaign on it launches with and its term`() {
        val tiers = service.packages().associateBy { it.id }

        assertThat(tiers.getValue("event").minBudget).isEqualByComparingTo("500")
        assertThat(tiers.getValue("event").periodDays).isNull()
        assertThat(tiers.getValue("series").minBudget).isEqualByComparingTo("2500")
        assertThat(tiers.getValue("series").periodDays).isEqualTo(30)
        assertThat(tiers.getValue("title").minBudget).isNull()
        assertThat(tiers.getValue("title").periodDays).isNull()
    }

    @Test
    fun `no self-serve tier sells a placement that is not built`() {
        // "Branded Puzzle of the Day" is a planned placement; Series sells
        // puzzle missions and its term in its place.
        val tiers = service.packages()
        val sold = tiers.filter { it.selfServe }.flatMap { it.features }

        assertThat(tiers.first { it.id == "series" }.features)
            .contains("Puzzle missions for your players", "30-day campaign term")
        assertThat(sold).noneMatch { feature -> PLANNED.any { feature.contains(it, ignoreCase = true) } }
    }

    @Test
    fun `the floor and the term travel next to the self-serve flag`() {
        val json = JacksonMapper().mapper().writeValueAsString(service.packages().first { it.id == "series" })

        assertThat(json).contains("\"selfServe\":true", "\"minBudget\":2500", "\"periodDays\":30")
    }

    @Test
    fun `the placement board comes from config, in order, and only built placements are live`() {
        // The client renders the list as sent, so order is contract: built
        // first, roadmap after, the row-wide dashboard last.
        val placements = service.placements()

        assertThat(placements.map { it.id }).containsExactly(
            "tournamentBranding", "tournamentSidebar", "sponsorPage", "promoCodes", "winnerBadge",
            "boardWatermark", "puzzle", "broadcast", "dashboard",
        )
        // The winner badge is built (EG-763), so it is live and sits with the
        // built placements (EG-779).
        assertThat(placements.filter { it.live }.map { it.id }).containsExactly(
            "tournamentBranding", "tournamentSidebar", "sponsorPage", "promoCodes", "winnerBadge", "dashboard",
        )
        assertThat(placements.map { it.id }).doesNotHaveDuplicates()
    }

    @Test
    fun `the placement board serialises to the shape the client pins`() {
        // The Dart contract test carries this exact string, produced by the
        // app's own ObjectMapper. Only the id and the flag travel.
        val json = JacksonMapper().mapper().writeValueAsString(service.placements())

        assertThat(json).isEqualTo(
            """[{"id":"tournamentBranding","live":true},{"id":"tournamentSidebar","live":true},""" +
                """{"id":"sponsorPage","live":true},{"id":"promoCodes","live":true},""" +
                """{"id":"winnerBadge","live":true},{"id":"boardWatermark","live":false},""" +
                """{"id":"puzzle","live":false},{"id":"broadcast","live":false},""" +
                """{"id":"dashboard","live":true}]""",
        )
    }

    private companion object {
        /** Words naming the placements that are planned, not built: board watermark, "Presented by", brand puzzle. */
        val PLANNED = listOf("watermark", "Presented by", "Branded Puzzle")
    }
}
