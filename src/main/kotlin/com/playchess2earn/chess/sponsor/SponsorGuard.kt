package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

/** What a caller is trying to do to a brand. */
enum class SponsorCapability {
    /** Read the private brand profile: members, budget, dashboard. */
    VIEW,

    /** Change the brand kit or the company facts. */
    EDIT_BRAND,

    /** Commit the brand's money. */
    SPEND,

    /** Add, promote, demote or remove members, and move billing. */
    MANAGE_MEMBERS,

    /** Acts only an OWNER may take: submit for review, close the brand. */
    OWN,
}

/** A brand and the caller's standing in it, resolved together. */
data class SponsorAccess(
    val sponsor: Sponsor,
    val member: SponsorMember,
)

/**
 * The single place a request is checked against a brand.
 *
 * Every private endpoint goes through [require]. Scattering role checks across
 * the service would mean the next endpoint is one forgotten `if` away from
 * letting an ANALYST move money.
 *
 * A caller who is not a member gets **404, not 403**, for a brand that is not
 * public. 403 would confirm the brand exists, which turns the slug space into
 * an oracle for who is negotiating a sponsorship with us.
 */
@Component
class SponsorGuard(
    private val sponsorRepository: SponsorRepository,
    private val sponsorMemberRepository: SponsorMemberRepository,
) {
    fun require(slug: String, userId: Long, capability: SponsorCapability): SponsorAccess {
        val sponsor = sponsorRepository.findBySlug(slug)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such brand")

        val member = sponsorMemberRepository.findBySponsorIdAndUserId(sponsor.id!!, userId)
            ?: throw notFoundOrForbidden(sponsor)

        val allowed = when (capability) {
            SponsorCapability.VIEW -> true
            SponsorCapability.EDIT_BRAND -> member.role.canEditBrand
            SponsorCapability.SPEND -> member.role.canSpend
            SponsorCapability.MANAGE_MEMBERS -> member.role.canManageMembers
            SponsorCapability.OWN -> member.role == SponsorRole.OWNER
        }

        if (!allowed) {
            throw ApiException(HttpStatus.FORBIDDEN, "Your role on ${sponsor.name} does not allow this")
        }

        return SponsorAccess(sponsor, member)
    }

    /** The brand as the public sees it, or 404 when it is not public. */
    fun requirePublic(slug: String): Sponsor {
        val sponsor = sponsorRepository.findBySlug(slug)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such brand")

        if (!sponsor.status.isPublic) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such brand")
        }

        return sponsor
    }

    /**
     * A public brand may say "you are not on this team"; a private one must not
     * admit to existing at all.
     */
    private fun notFoundOrForbidden(sponsor: Sponsor): ApiException =
        if (sponsor.status.isPublic) {
            ApiException(HttpStatus.FORBIDDEN, "You are not a member of ${sponsor.name}")
        } else {
            ApiException(HttpStatus.NOT_FOUND, "No such brand")
        }
}
