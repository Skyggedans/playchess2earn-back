package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Which brand a player's public profile names (EG-756).
 *
 * Only a brand the world may already see: `/sponsor/{slug}` renders a VERIFIED
 * or RESTRICTED brand and nothing else, so a draft, a brand waiting on review,
 * a rejected or a closed one must not surface on a profile either — the card's
 * "Page" link would lead to a 404, and a rejected brand would be advertised.
 */
class UserSponsorAdapterTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var adapter: UserSponsorAdapter

    private val player = testUser(7L)

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        adapter = UserSponsorAdapter(members)
    }

    private fun brand(
        slug: String,
        status: SponsorStatus,
    ): Sponsor = sponsors.save(
        Sponsor(
            slug = slug,
            name = slug.uppercase(),
            status = status,
            logoUrl = "https://cdn.example.com/$slug.png",
            accent = "#c9d645",
        ),
    )

    private fun join(
        sponsor: Sponsor,
        role: SponsorRole = SponsorRole.OWNER,
    ) {
        members.save(SponsorMember(sponsor = sponsor, user = player, role = role))
    }

    @Test
    fun `a member of a verified brand must be named as acting for it`() {
        val nordwing = brand("nordwing", SponsorStatus.VERIFIED)

        join(nordwing, SponsorRole.ANALYST)

        val sponsor = adapter.sponsorFor(7L)

        assertThat(sponsor).isNotNull
        assertThat(sponsor!!.id).isEqualTo(nordwing.id)
        assertThat(sponsor.slug).isEqualTo("nordwing")
        assertThat(sponsor.name).isEqualTo("NORDWING")
        assertThat(sponsor.logoUrl).isEqualTo("https://cdn.example.com/nordwing.png")
        assertThat(sponsor.accent).isEqualTo("#c9d645")
        assertThat(sponsor.verified).isTrue()
    }

    @Test
    fun `a restricted brand must still be named, without the verified mark`() {
        join(brand("nordwing", SponsorStatus.RESTRICTED))

        val sponsor = adapter.sponsorFor(7L)

        assertThat(sponsor?.slug).isEqualTo("nordwing")
        assertThat(sponsor?.verified).isFalse()
    }

    @Test
    fun `a brand the world cannot see must never be named on a profile`() {
        listOf(
            SponsorStatus.DRAFT,
            SponsorStatus.PENDING_REVIEW,
            SponsorStatus.REJECTED,
            SponsorStatus.CLOSED,
        ).forEach { join(brand(it.name.lowercase(), it)) }

        assertThat(adapter.sponsorFor(7L)).isNull()
    }

    @Test
    fun `a player who acts for no brand must have no sponsor`() {
        assertThat(adapter.sponsorFor(7L)).isNull()
    }

    @Test
    fun `a verified brand must win over a restricted one, and the older membership over a newer one`() {
        join(brand("older-restricted", SponsorStatus.RESTRICTED))
        join(brand("first-verified", SponsorStatus.VERIFIED))
        join(brand("second-verified", SponsorStatus.VERIFIED))

        assertThat(adapter.sponsorFor(7L)?.slug).isEqualTo("first-verified")
    }
}
