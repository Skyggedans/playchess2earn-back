package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.tournament.SponsorBlurbPort
import org.springframework.stereotype.Component

/**
 * Answers the arena's one question about a brand's words.
 *
 * Deliberately not part of [SponsorTournamentAdapter]: that bean carries the
 * campaign service, whose graph reaches back into the tournament reader, and
 * the reader is who asks here. This one depends on the repository alone.
 */
@Component
class SponsorBlurbAdapter(
    private val sponsorRepository: SponsorRepository,
) : SponsorBlurbPort {
    override fun aboutOf(sponsorId: Long): String? =
        sponsorRepository.findById(sponsorId).orElse(null)?.about?.takeIf { it.isNotBlank() }
}
