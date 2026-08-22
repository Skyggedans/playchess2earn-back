package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.seo.SeoSponsor
import com.playchess2earn.chess.seo.SeoSponsorEvent
import com.playchess2earn.chess.seo.SeoSponsorProvider
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Feeds the SEO shell a brand page.
 *
 * The nginx-SSI fragment is the authoritative head for `/sponsor/{slug}`: the
 * client-side resolver is pure and has no brand name to work with, so without
 * this a crawler would get a generic title and an empty body for every brand.
 */
@Component
@Transactional(readOnly = true)
class SeoSponsorAdapter(
    private val sponsorRepository: SponsorRepository,
    private val tournamentQueryService: TournamentQueryService,
    private val mapper: SponsorMapper,
) : SeoSponsorProvider {
    override fun sponsorBySlug(slug: String): SeoSponsor? {
        val sponsor = sponsorRepository.findBySlug(slug)?.takeIf { it.status.isPublic } ?: return null
        val sponsorId = sponsor.id!!
        val rows = tournamentQueryService.sponsorRows(sponsorId, EVENT_LIMIT)

        return SeoSponsor(
            slug = sponsor.slug,
            name = sponsor.name,
            about = sponsor.about,
            logoUrl = sponsor.logoUrl,
            website = sponsor.website,
            industry = mapper.industryLabel(sponsor.category),
            verified = sponsor.status == SponsorStatus.VERIFIED,
            tournamentsSponsored = rows.size,
            playersReached = tournamentQueryService.sponsorPlayersReached(sponsorId),
            events = rows.map { SeoSponsorEvent(name = it.name, startsAt = it.startsAt) },
        )
    }

    override fun publicSlugs(page: Int, size: Int): List<String> =
        sponsorRepository
            .findAllByStatusOrderByNameAsc(SponsorStatus.VERIFIED, PageRequest.of(page, size))
            .content
            .map { it.slug }

    override fun countPublic(): Long = sponsorRepository.countByStatus(SponsorStatus.VERIFIED)

    private companion object {
        /** Enough to be worth crawling; a brand page's own list is longer. */
        const val EVENT_LIMIT = 50
    }
}
