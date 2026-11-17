package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.user.UserSponsorProvider
import com.playchess2earn.chess.user.dto.UserSponsorDto
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Answers the `user` module's [UserSponsorProvider] from brand membership
 * (EG-756): the brand a player's public profile names.
 *
 * Only a brand whose page is public — the card links to `/sponsor/{slug}`,
 * which renders nothing else, and a draft or a rejected brand must not be
 * advertised on somebody's profile. A player acting for several is shown one:
 * a verified brand before a restricted one, then the oldest membership, so the
 * card does not change between two views of the same profile.
 *
 * Read-only transactional: `SponsorMember.sponsor` is a lazy proxy and
 * open-in-view is off.
 */
@Component
@Transactional(readOnly = true)
class UserSponsorAdapter(
    private val sponsorMemberRepository: SponsorMemberRepository,
) : UserSponsorProvider {
    override fun sponsorFor(userId: Long): UserSponsorDto? =
        sponsorMemberRepository
            .findAllByUserId(userId)
            .filter { it.sponsor.status.isPublic }
            .sortedWith(compareBy({ it.sponsor.status != SponsorStatus.VERIFIED }, { it.id }))
            .firstOrNull()
            ?.sponsor
            ?.let {
                UserSponsorDto(
                    id = it.id!!,
                    slug = it.slug,
                    name = it.name,
                    logoUrl = it.logoUrl,
                    accent = it.accent,
                    verified = it.status == SponsorStatus.VERIFIED,
                )
            }
}
