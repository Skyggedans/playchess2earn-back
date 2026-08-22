package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The one compliance gate that ships, pinned.
 *
 * These are policy decisions, not incidental data — a category quietly
 * flipping to ALLOWED is how a tobacco brand ends up on a chess board, and it
 * would not show up in any other test.
 */
class SponsorCategoryTest {
    @Test
    fun `betting and alcohol need a human, tobacco and unverified crypto are never carried`() {
        assertThat(SponsorCategory.BETTING.policy).isEqualTo(SponsorCategoryPolicy.RESTRICTED)
        assertThat(SponsorCategory.ALCOHOL.policy).isEqualTo(SponsorCategoryPolicy.RESTRICTED)
        assertThat(SponsorCategory.TOBACCO.policy).isEqualTo(SponsorCategoryPolicy.BLOCKED)
        assertThat(SponsorCategory.CRYPTO_UNVERIFIED.policy).isEqualTo(SponsorCategoryPolicy.BLOCKED)
    }

    @Test
    fun `an ordinary category is open to every placement`() {
        assertThat(SponsorCategory.AVIATION_TRAVEL.policy).isEqualTo(SponsorCategoryPolicy.ALLOWED)
        assertThat(SponsorCategory.OTHER.policy).isEqualTo(SponsorCategoryPolicy.ALLOWED)
    }

    @Test
    fun `a blocked brand cannot spend even once somebody has verified it`() {
        val verifiedTobacco = Sponsor(
            slug = "smoke",
            name = "Smoke Co",
            category = SponsorCategory.TOBACCO,
            status = SponsorStatus.VERIFIED,
        )

        assertThat(verifiedTobacco.canSpend).isFalse()
        assertThat(verifiedTobacco.isCategoryRestricted).isTrue()
    }

    @Test
    fun `a restricted brand may spend once a human has verified it`() {
        val verifiedBetting = Sponsor(
            slug = "betwing",
            name = "Betwing",
            category = SponsorCategory.BETTING,
            status = SponsorStatus.VERIFIED,
        )

        assertThat(verifiedBetting.canSpend).isTrue()
    }

    @Test
    fun `a suspended brand keeps its page but stops spending`() {
        // The events it already funded are real and it is named on them, so
        // taking the page down would orphan every link on those tournaments.
        assertThat(SponsorStatus.RESTRICTED.isPublic).isTrue()
        assertThat(SponsorStatus.RESTRICTED.canSpend).isFalse()
    }

    @Test
    fun `only a verified brand is both public and able to spend`() {
        val both = SponsorStatus.entries.filter { it.isPublic && it.canSpend }

        assertThat(both).containsExactly(SponsorStatus.VERIFIED)
    }

    @Test
    fun `only the roles that may commit money may hold it`() {
        val billing = SponsorRole.entries.filter { it.canBeBilling }

        assertThat(billing).containsExactlyInAnyOrder(SponsorRole.OWNER, SponsorRole.FINANCE)
    }
}
