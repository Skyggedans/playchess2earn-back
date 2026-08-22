package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorPublicDto
import org.springframework.stereotype.Service

/**
 * Assembles what the public brand page renders.
 *
 * Split from [SponsorService] because the read side and the write side answer
 * to different pressures: this one is unauthenticated, cacheable and fans out
 * across modules, while the other is transactional and guards every call. They
 * would only share a constructor.
 *
 * Today it returns the brand's own facts. The four headline numbers, the
 * live/upcoming/past event list and the person behind the brand join it once
 * the tournament read path exists — a brand with none of them still renders,
 * which is exactly what a freshly verified brand looks like.
 */
@Service
class SponsorQueryService(
    private val guard: SponsorGuard,
    private val mapper: SponsorMapper,
) {
    fun publicPage(slug: String): SponsorPublicDto = mapper.toPublicDto(guard.requirePublic(slug))
}
