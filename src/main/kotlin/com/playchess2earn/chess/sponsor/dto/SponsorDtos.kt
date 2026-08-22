package com.playchess2earn.chess.sponsor.dto

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.math.BigDecimal

/**
 * The brand as the world sees it.
 *
 * Deliberately narrow. No member list, no e-mail, no budget, no billing member,
 * no audit — the public page shows a company and its events, and everything the
 * private side knows stays on the private side. [SponsorMapper] is hand-written
 * for exactly this reason.
 *
 * The event list, the four headline numbers and the person behind the brand are
 * filled by the query service; a brand with none of them still renders.
 */
data class SponsorPublicDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("about") val about: String?,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("verified") val verified: Boolean,
    /** "Aviation · travel" — the category, already humanised. */
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
    @param:JsonProperty("sponsorSince") val sponsorSince: Long?,
    @param:JsonProperty("company") val company: SponsorCompanyDto,
    @param:JsonProperty("perk") val perk: SponsorPerkDto?,
)

/** The company facts card. */
data class SponsorCompanyDto(
    @param:JsonProperty("legalName") val legalName: String?,
    @param:JsonProperty("industry") val industry: String,
    @param:JsonProperty("headquarters") val headquarters: String?,
    @param:JsonProperty("website") val website: String?,
    /** True only for a hand-verified brand. The badge says "Verified by
     *  PlayChess2Earn" — there is no KYB provider behind it. */
    @param:JsonProperty("verified") val verified: Boolean,
)

/**
 * The player perk.
 *
 * There is no `redemptions` field and there never will be one from here:
 * redemption happens at the merchant and we cannot observe it. What the brand
 * gets counted is copies of the code.
 */
data class SponsorPerkDto(
    @param:JsonProperty("code") val code: String,
    @param:JsonProperty("description") val description: String?,
    @param:JsonProperty("validUntil") val validUntil: Long?,
)

/** One row in the public brand directory. */
data class SponsorDirectoryEntryDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
)

/**
 * One partnership tier.
 *
 * [selfServe] is what the client branches on: a tier whose features are not
 * built cannot offer a purchase, so it renders "Talk to us" instead of "Start
 * now". Hardcoding which tier is real in the client would leave the two
 * disagreeing the day a feature ships.
 */
data class SponsorPackageDto(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("name") val name: String,
    /** Null means "Custom" — priced in a conversation. */
    @param:JsonProperty("fromUsd") val fromUsd: BigDecimal?,
    @param:JsonProperty("per") val per: String?,
    @param:JsonProperty("featured") val featured: Boolean,
    @param:JsonProperty("selfServe") val selfServe: Boolean,
    @param:JsonProperty("features") val features: List<String>,
)

/** A brand the caller acts for, as the `/brands` picker draws it. */
data class BrandSummaryDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("myRole") val myRole: String,
    /** Whether this brand may fund anything right now, status and category agreeing. */
    @param:JsonProperty("canSpend") val canSpend: Boolean,
)

/** The private brand profile. */
data class BrandDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("legalName") val legalName: String?,
    @param:JsonProperty("about") val about: String?,
    @param:JsonProperty("category") val category: String,
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
    /** ALLOWED / RESTRICTED / BLOCKED — the one compliance gate that ships. */
    @param:JsonProperty("categoryPolicy") val categoryPolicy: String,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("website") val website: String?,
    @param:JsonProperty("headquarters") val headquarters: String?,
    @param:JsonProperty("perkCode") val perkCode: String?,
    @param:JsonProperty("perkDescription") val perkDescription: String?,
    @param:JsonProperty("perkValidUntil") val perkValidUntil: Long?,
    @param:JsonProperty("verifiedAt") val verifiedAt: Long?,
    @param:JsonProperty("sponsorSince") val sponsorSince: Long?,
    @param:JsonProperty("canSpend") val canSpend: Boolean,
    @param:JsonProperty("myRole") val myRole: String,
    @param:JsonProperty("members") val members: List<BrandMemberDto>,
)

/**
 * One member.
 *
 * No e-mail. A brand's team list is not a directory of addresses, and the
 * nickname is enough to identify a teammate on a platform where the nickname is
 * the identity everywhere else.
 */
data class BrandMemberDto(
    @param:JsonProperty("userId") val userId: Long,
    @param:JsonProperty("nickname") val nickname: String,
    @param:JsonProperty("avatarUrl") val avatarUrl: String?,
    @param:JsonProperty("role") val role: String,
    @param:JsonProperty("isBilling") val isBilling: Boolean,
    @param:JsonProperty("acceptedAt") val acceptedAt: Long?,
)

/** Registering a brand. The slug is derived, never chosen — see [SponsorSlugGenerator]. */
data class SponsorCreateDto(
    @field:NotBlank
    @field:Size(min = 2, max = 80)
    val name: String,

    @field:Size(max = 160)
    val legalName: String? = null,

    @field:Size(max = 600)
    val about: String? = null,

    /** A [SponsorCategory] name. Unknown values are refused, not defaulted. */
    @field:NotBlank
    val category: String,

    @field:Size(max = 200)
    val website: String? = null,

    @field:Size(max = 120)
    val headquarters: String? = null,
)

/**
 * Editing a brand. Every field is optional; a null leaves the stored value
 * alone rather than clearing it, because a partial form must not wipe what it
 * did not show.
 */
data class SponsorUpdateDto(
    @field:Size(min = 2, max = 80)
    val name: String? = null,

    @field:Size(max = 160)
    val legalName: String? = null,

    @field:Size(max = 600)
    val about: String? = null,

    val category: String? = null,

    @field:Size(max = 200)
    val website: String? = null,

    @field:Size(max = 120)
    val headquarters: String? = null,

    /** `#rrggbb`. Anything else is refused — the client must not send a name. */
    @field:Pattern(regexp = "^#[0-9a-fA-F]{6}$", message = "must be a #rrggbb colour")
    val accent: String? = null,

    @field:Size(max = 40)
    val perkCode: String? = null,

    @field:Size(max = 300)
    val perkDescription: String? = null,

    val perkValidUntil: Long? = null,
)

/** Adding a teammate, by the nickname they are known by everywhere else. */
data class SponsorMemberAddDto(
    @field:NotBlank
    @field:Size(max = 64)
    val nickname: String,

    @field:NotBlank
    val role: String,
)

/** Promoting or demoting a teammate. */
data class SponsorMemberRoleDto(
    @field:NotBlank
    val role: String,
)

/** Why an application was turned down. Stored on the audit row, not shown publicly. */
data class SponsorRejectDto(
    @field:Size(max = 400)
    val reason: String? = null,
)
