package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorBeaconEventDto
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** A brand's impressions and clicks over its whole life, and the rate between them. */
data class SponsorBeaconTotals(
    val impressions: Long,
    val clicks: Long,
) {
    /** [clicks] over [impressions] to four places, or null before anything was drawn. */
    val clickThroughRate: BigDecimal?
        get() =
            if (impressions > 0) {
                BigDecimal(clicks).divide(BigDecimal(impressions), 4, RoundingMode.HALF_UP)
            } else {
                null
            }
}

/**
 * Counts where a brand was shown and where it was followed (EG-785).
 *
 * The client reports an impression once per placement per view and a click
 * when the viewer follows the brand's link; this collapses the same viewer's
 * repeats inside the repeat window and adds what is left to a daily aggregate
 * per brand, placement and kind. The viewer is the salted hash of IP +
 * User-Agent the page opens use, and it is never written to the database.
 */
@Service
class SponsorBeaconService(
    private val sponsorRepository: SponsorRepository,
    private val statRepository: SponsorPlacementStatRepository,
    private val gate: SponsorBeaconGate,
    private val properties: SponsorProperties,
) {
    /**
     * Records one batch. Silent about everything it drops — an unknown or
     * private brand, a placement or kind it does not know, a repeat, a batch
     * over the budget — so the endpoint can answer 204 whatever happens and
     * cannot be used to probe which brands exist.
     */
    @Transactional
    fun record(
        events: List<SponsorBeaconEventDto>,
        ip: String?,
        userAgent: String?,
    ) {
        val beacons =
            events
                .take(MAX_BATCH)
                .mapNotNull(::parse)
                .distinct()

        if (beacons.isEmpty()) return

        val viewer = sponsorVisitorKey(properties.visitorKeySalt, ip, userAgent)

        if (!gate.allow(viewer, beacons.size)) return

        val sponsorIds =
            beacons
                .map { it.slug }
                .distinct()
                .associateWith { slug -> sponsorRepository.findBySlug(slug)?.takeIf { it.status.isPublic }?.id }
        val today = LocalDate.now()

        for (beacon in beacons) {
            val sponsorId = sponsorIds[beacon.slug] ?: continue

            if (!gate.firstSighting("$viewer:$sponsorId:${beacon.placement.wire}:${beacon.kind.wire}")) continue

            statRepository.increment(sponsorId, beacon.placement.name, beacon.kind.name, today)
        }
    }

    @Transactional(readOnly = true)
    fun totals(sponsorId: Long): SponsorBeaconTotals =
        SponsorBeaconTotals(
            impressions = statRepository.totalOf(sponsorId, SponsorBeaconKind.IMPRESSION),
            clicks = statRepository.totalOf(sponsorId, SponsorBeaconKind.CLICK),
        )

    private fun parse(event: SponsorBeaconEventDto): Beacon? {
        val placement = SponsorBeaconPlacement.fromWire(event.placement) ?: return null
        val kind = SponsorBeaconKind.fromWire(event.kind) ?: return null
        val slug = event.brand.trim().takeIf { it.isNotEmpty() } ?: return null

        return Beacon(slug, placement, kind)
    }

    private data class Beacon(
        val slug: String,
        val placement: SponsorBeaconPlacement,
        val kind: SponsorBeaconKind,
    )

    private companion object {
        /** The DTO caps a batch at this too; the service holds without it. */
        const val MAX_BATCH = 20
    }
}
