package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.UserWinnerBadgeProvider
import com.playchess2earn.chess.user.dto.UserWinnerBadgeDto
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Answers the `user` module's [UserWinnerBadgeProvider] (EG-763): the winner
 * badges a player's public profile shows.
 *
 * A badge is a paid place on an event one of a brand's campaigns holds, and
 * only for a brand the player has let put them on one — a standing
 * [SponsorConsentPurpose.WINNER_BADGE] consent, which is per brand, so one
 * agreement covers every event of that brand. A withdrawal takes every badge
 * of the brand off at once. Only a brand whose page is public, for the reason
 * [UserSponsorAdapter] gives: the badge names it and links to its page.
 *
 * The latest win first, then the better place.
 *
 * Read-only transactional: `SponsorCampaignEvent.campaign` is a lazy proxy
 * and open-in-view is off.
 */
@Component
@Transactional(readOnly = true)
class UserWinnerBadgeAdapter(
    private val consentRepository: SponsorConsentRepository,
    private val sponsorRepository: SponsorRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val tournamentQueryService: TournamentQueryService,
) : UserWinnerBadgeProvider {
    override fun winnerBadgesFor(userId: Long): List<UserWinnerBadgeDto> {
        val wins =
            consentRepository
                .findAllByUserIdAndPurposeAndWithdrawnAtIsNull(userId, SponsorConsentPurpose.WINNER_BADGE)
                .mapNotNull { sponsorRepository.findById(it.sponsorId).orElse(null) }
                .filter { it.status.isPublic }
                .distinctBy { it.id }
                .flatMap { sponsor ->
                    campaignEventRepository
                        .findAllByCampaignSponsorId(sponsor.id!!)
                        .mapNotNull { event ->
                            tournamentQueryService
                                .prizePlaceOf(event.tournamentId, userId)
                                ?.let { Win(sponsor, event.tournamentId, it.place) }
                        }
                }

        if (wins.isEmpty()) return emptyList()

        val endings =
            tournamentQueryService
                .rowsByIds(wins.map { it.tournamentId }.distinct())
                .associate { it.id to it.endsAt.toEpochMilli() }

        return wins
            .mapNotNull { win ->
                endings[win.tournamentId]?.let { wonAt ->
                    UserWinnerBadgeDto(
                        sponsorId = win.sponsor.id!!,
                        sponsorSlug = win.sponsor.slug,
                        sponsorName = win.sponsor.name,
                        logoUrl = win.sponsor.logoUrl,
                        accent = win.sponsor.accent,
                        place = win.place,
                        wonAt = wonAt,
                    )
                }
            }.sortedWith(compareByDescending<UserWinnerBadgeDto> { it.wonAt }.thenBy { it.place })
    }

    private data class Win(
        val sponsor: Sponsor,
        val tournamentId: String,
        val place: Int,
    )
}
