package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.LocalDate

/**
 * Counts the two things about a brand page that genuinely happened.
 *
 * Not impressions and not a click-through rate: nothing here counts a render,
 * so a rate would have no denominator. Every figure this produces is a count of
 * a discrete event, deduplicated per device per day.
 */
@Service
class SponsorAnalyticsService(
    private val sponsorRepository: SponsorRepository,
    private val visitRepository: SponsorVisitRepository,
    private val properties: SponsorProperties,
) {
    /**
     * Records one open, or one code copy.
     *
     * Silent about an unknown brand: the endpoint answers 204 either way, so
     * the slug space cannot be probed for which brands exist.
     */
    @Transactional
    fun record(
        slug: String,
        kind: SponsorVisitKind,
        request: HttpServletRequest,
    ) {
        val sponsor = sponsorRepository.findBySlug(slug)?.takeIf { it.status.isPublic } ?: return
        val key = visitorKey(ClientIpUtil.resolve(request), request.getHeader("User-Agent"))

        // Two tabs can race the insert; the unique constraint settles it and a
        // lost race is a visit that was already counted, so the Result is dropped.
        val _ = runCatching {
            visitRepository.save(
                SponsorVisit(
                    sponsorId = sponsor.id!!,
                    kind = kind,
                    visitorKey = key,
                    day = LocalDate.now(),
                ),
            )
        }
    }

    @Transactional(readOnly = true)
    fun pageOpens(sponsorId: Long): Long =
        visitRepository.countBySponsorIdAndKind(sponsorId, SponsorVisitKind.PAGE)

    @Transactional(readOnly = true)
    fun perkCopies(sponsorId: Long): Long =
        visitRepository.countBySponsorIdAndKind(sponsorId, SponsorVisitKind.PERK_COPY)

    /**
     * Opens per day for the last [DAYS] days, oldest first, with the quiet days
     * filled in as zero.
     *
     * Filled here rather than in the client: a chart that silently skips a day
     * with nothing in it draws a lie about which day was which.
     */
    @Transactional(readOnly = true)
    fun dailyOpens(sponsorId: Long): List<Long> {
        val from = LocalDate.now().minusDays(DAYS - 1L)

        val counted = visitRepository
            .dailyCounts(sponsorId, SponsorVisitKind.PAGE, from)
            .associate { it.getDay() to it.getTotal() }

        return (0 until DAYS).map { counted[from.plusDays(it.toLong())] ?: 0L }
    }

    /**
     * Salted SHA-256 of IP + User-Agent — enough to collapse one device without
     * keeping either at rest. Not an identity: two people behind one NAT share
     * a key, which is the intended trade for a counter that gates nothing.
     */
    private fun visitorKey(
        ip: String?,
        userAgent: String?,
    ): String {
        val raw = "${properties.visitorKeySalt}|${ip.orEmpty()}|${userAgent.orEmpty()}"

        return MessageDigest
            .getInstance("SHA-256")
            .digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val DAYS = 7
    }
}
