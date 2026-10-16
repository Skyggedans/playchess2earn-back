package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.BrandDto
import com.playchess2earn.chess.sponsor.dto.BrandMemberDto
import com.playchess2earn.chess.sponsor.dto.BrandSummaryDto
import com.playchess2earn.chess.sponsor.dto.SponsorCompanyDto
import com.playchess2earn.chess.sponsor.dto.SponsorDirectoryEntryDto
import com.playchess2earn.chess.sponsor.dto.SponsorPackageDto
import com.playchess2earn.chess.sponsor.dto.SponsorPendingBrandDto
import com.playchess2earn.chess.sponsor.dto.SponsorPerkDto
import com.playchess2earn.chess.sponsor.dto.SponsorPlacementDto
import com.playchess2earn.chess.sponsor.dto.SponsorPublicDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatsDto
import com.playchess2earn.chess.sponsor.dto.SponsorTournamentRowDto
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import org.springframework.stereotype.Component

/**
 * Brand entities to wire shapes.
 *
 * **Written by hand rather than with MapStruct, and the withholding is the
 * point** — the same argument
 * [TournamentMapper][com.playchess2earn.chess.tournament.TournamentMapper] makes.
 * This module carries the billing member's user id, the team's nicknames,
 * campaign budgets and the escrow that sits on a real person's balance. A
 * generated field-by-field mapper would quietly start copying any of those the
 * moment somebody added a field, and the first place it would surface is the
 * *public* brand page. MapStruct is used elsewhere in this repo — `UserMapper`,
 * `GameMapper`, `LobbyMapper` — precisely where nothing is being held back.
 *
 * Timestamps go over the wire as epoch millis, as everywhere else here.
 */
@Component
class SponsorMapper {
    fun toPublicDto(sponsor: Sponsor): SponsorPublicDto = SponsorPublicDto(
        slug = sponsor.slug,
        name = sponsor.name,
        about = sponsor.about,
        logoUrl = sponsor.logoUrl,
        accent = sponsor.accent,
        verified = sponsor.status == SponsorStatus.VERIFIED,
        categoryLabel = label(sponsor.category),
        sponsorSince = sponsor.sponsorSince?.time,
        company = toCompanyDto(sponsor),
        perk = toPerkDto(sponsor),
        // The brand's own facts are all this mapper knows. Events, headline
        // numbers and the person behind it are joined on by the query service,
        // and a brand with none of them still renders — which is exactly what a
        // freshly verified brand looks like.
        stats = SponsorStatsDto(
            addedToPrizePools = java.math.BigDecimal.ZERO,
            tournamentsSponsored = 0,
            playersReached = 0,
            biggestPrizePool = java.math.BigDecimal.ZERO,
        ),
        live = emptyList(),
        upcoming = emptyList(),
        past = emptyList(),
        totalTournaments = 0,
        person = null,
    )

    fun toCompanyDto(sponsor: Sponsor): SponsorCompanyDto = SponsorCompanyDto(
        legalName = sponsor.legalName,
        industry = label(sponsor.category),
        headquarters = sponsor.headquarters,
        website = sponsor.website,
        verified = sponsor.status == SponsorStatus.VERIFIED,
    )

    /** Null when the brand has not written one — the card is then not drawn at all. */
    fun toPerkDto(sponsor: Sponsor): SponsorPerkDto? = sponsor.perkCode
        ?.takeIf { it.isNotBlank() }
        ?.let {
            SponsorPerkDto(
                code = it,
                description = sponsor.perkDescription,
                validUntil = sponsor.perkValidUntil?.time,
            )
        }

    fun toDirectoryEntryDto(sponsor: Sponsor): SponsorDirectoryEntryDto = SponsorDirectoryEntryDto(
        slug = sponsor.slug,
        name = sponsor.name,
        logoUrl = sponsor.logoUrl,
        accent = sponsor.accent,
        categoryLabel = label(sponsor.category),
    )

    fun toSummaryDto(sponsor: Sponsor, myRole: SponsorRole): BrandSummaryDto = BrandSummaryDto(
        id = sponsor.id!!,
        slug = sponsor.slug,
        name = sponsor.name,
        logoUrl = sponsor.logoUrl,
        accent = sponsor.accent,
        status = sponsor.status.name,
        myRole = myRole.name,
        canSpend = sponsor.canSpend,
    )

    fun toPendingDto(sponsor: Sponsor, submittedAt: Long?, members: Int): SponsorPendingBrandDto =
        SponsorPendingBrandDto(
            slug = sponsor.slug,
            name = sponsor.name,
            logoUrl = sponsor.logoUrl,
            accent = sponsor.accent,
            website = sponsor.website,
            category = sponsor.category.name,
            categoryLabel = label(sponsor.category),
            categoryPolicy = sponsor.category.policy.name,
            submittedAt = submittedAt,
            members = members,
        )

    fun toBrandDto(
        sponsor: Sponsor,
        myRole: SponsorRole,
        members: List<SponsorMember>,
    ): BrandDto = BrandDto(
        id = sponsor.id!!,
        slug = sponsor.slug,
        name = sponsor.name,
        legalName = sponsor.legalName,
        about = sponsor.about,
        category = sponsor.category.name,
        categoryLabel = label(sponsor.category),
        categoryPolicy = sponsor.category.policy.name,
        status = sponsor.status.name,
        logoUrl = sponsor.logoUrl,
        accent = sponsor.accent,
        website = sponsor.website,
        headquarters = sponsor.headquarters,
        perkCode = sponsor.perkCode,
        perkDescription = sponsor.perkDescription,
        perkValidUntil = sponsor.perkValidUntil?.time,
        verifiedAt = sponsor.verifiedAt?.time,
        sponsorSince = sponsor.sponsorSince?.time,
        canSpend = sponsor.canSpend,
        myRole = myRole.name,
        members = members.map(::toMemberDto),
    )

    fun toMemberDto(member: SponsorMember): BrandMemberDto = BrandMemberDto(
        userId = member.user.id!!,
        nickname = member.user.nickname,
        avatarUrl = member.user.avatarUrl,
        role = member.role.name,
        isBilling = member.isBilling,
        acceptedAt = member.acceptedAt?.time,
    )

    fun toPackageDto(pkg: SponsorPackage): SponsorPackageDto = SponsorPackageDto(
        id = pkg.id,
        name = pkg.name,
        fromUsd = pkg.fromUsd,
        per = pkg.per,
        featured = pkg.featured,
        selfServe = pkg.selfServe,
        features = pkg.features,
        minBudget = pkg.minBudget,
        periodDays = pkg.periodDays,
    )

    fun toPlacementDto(placement: SponsorPlacement): SponsorPlacementDto = SponsorPlacementDto(
        id = placement.id,
        live = placement.live,
    )

    /**
     * `AVIATION_TRAVEL` reads as "Aviation · travel" on the page. Derived rather
     * than a hand-kept label map: a new category would otherwise ship with its
     * SCREAMING_CASE name showing until somebody noticed.
     */
    fun industryLabel(category: SponsorCategory): String = label(category)

    private fun label(category: SponsorCategory): String = category.name
        .split('_')
        .mapIndexed { index, word ->
            if (index == 0) word.lowercase().replaceFirstChar(Char::uppercase) else word.lowercase()
        }
        .joinToString(" · ")

    /**
     * One of the brand's events, on the wire.
     *
     * Shared by the public brand page and the campaign detail, so the two
     * cannot describe the same tournament differently. `entrants` becomes
     * `players`, the enums become their names and the instant becomes epoch
     * millis — the client owns the timezone.
     */
    fun toRowDto(row: SponsorTournamentRow) = SponsorTournamentRowDto(
        id = row.id,
        name = row.name,
        slug = row.slug,
        speed = row.speed.name,
        timeBaseMs = row.timeBaseMs,
        timeIncrementMs = row.timeIncrementMs,
        startsAt = row.startsAt.toEpochMilli(),
        endsAt = row.endsAt.toEpochMilli(),
        status = row.status.name,
        youth = row.youth,
        eventClass = row.eventClass.name,
        players = row.entrants,
        pool = row.pool,
        sponsorBoost = row.sponsorBoost,
        winnerNickname = row.winnerNickname,
        winnerAvatarUrl = row.winnerAvatarUrl,
    )
}
