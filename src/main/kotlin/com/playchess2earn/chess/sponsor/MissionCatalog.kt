package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorMissionTemplateDto

/**
 * What a brand may buy, on the wire.
 *
 * An object rather than a service method: it reads a Kotlin enum and touches no
 * database at all, and a pure function sitting on a `@Transactional` service is
 * an invitation to assume it does.
 */
object MissionCatalog {
    fun templates(): List<SponsorMissionTemplateDto> = MissionTemplate.entries.map {
        SponsorMissionTemplateDto(
            template = it.name,
            category = it.category.name,
            integrity = it.integrity.name,
            verify = it.verify.name,
            eventScoped = it.isEventScoped,
            defaultThreshold = it.defaultThreshold,
            thresholdSettable = it.isThresholdSettable,
            // Every template in the enum today has a listener behind it. The
            // flag exists so a template can be added ahead of its signal
            // without a brand being able to buy a mission that never completes.
            available = true,
        )
    }
}
