package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionTemplateDto
import org.springframework.stereotype.Component

/**
 * What a brand may buy, on the wire — to a signed-in brand at
 * `/brands/mission-templates` and to anybody at `/sponsors/mission-templates`.
 *
 * A component rather than a service method: it reads a Kotlin enum and a
 * config flag, and touches no database at all — a pure read sitting on a
 * `@Transactional` service is an invitation to assume it does.
 */
@Component
class MissionCatalog(private val properties: SponsorProperties) {
    fun templates(): List<SponsorMissionTemplateDto> = MissionTemplate.entries.map {
        SponsorMissionTemplateDto(
            template = it.name,
            category = it.category.name,
            integrity = it.integrity.name,
            verify = it.verify.name,
            eventScoped = it.isEventScoped,
            defaultThreshold = it.defaultThreshold,
            thresholdSettable = it.isThresholdSettable,
            // A template a brand may not buy here is still listed, so the
            // catalog reads as the catalog — but `available` is what the
            // client disables the option on, and the service refuses it too.
            available = isAvailable(it),
            paysCode = it.paysCode,
            needsReview = it.needsReview,
            trigger = it.source.name,
            reward = it.rewardType.name,
            capPerPlayer = SponsorMissionCreateDto.DEFAULT_CAP_PER_PLAYER,
        )
    }

    /**
     * Whether this deployment will actually sell the template.
     *
     * Everything in the enum has a listener behind it, so the only thing that
     * can make one unavailable today is a deliberate switch —
     * [SponsorProperties.consentMissionsEnabled] for the one that trades in
     * personal data. The flag stays in the shape so a template can also be
     * added ahead of its signal without a brand being able to buy a mission
     * that could never complete.
     */
    fun isAvailable(template: MissionTemplate): Boolean = when (template) {
        MissionTemplate.NEWSLETTER_OPT_IN -> properties.consentMissionsEnabled
        else -> true
    }
}
