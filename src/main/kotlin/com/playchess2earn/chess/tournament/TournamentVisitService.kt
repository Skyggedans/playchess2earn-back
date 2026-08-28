package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.LocalDate

/**
 * Counts who opened a tournament page, so a sponsor's reach panel can say
 * something true about audience rather than only about players.
 *
 * A direct copy of the shape `SponsorAnalyticsService` uses, deliberately: the
 * privacy trade, the dedup key and the "swallow the race" behaviour were all
 * argued out there, and a second set of answers to the same questions would be
 * a second set to keep in step.
 */
@Service
class TournamentVisitService(
    private val visitRepository: TournamentVisitRepository,
    private val properties: TournamentProperties,
) {
    /**
     * Records one open. Cheap and best-effort — a page read must never fail
     * because a counter did.
     */
    @Transactional
    fun record(
        tournamentId: String,
        request: HttpServletRequest,
    ) {
        val key = visitorKey(ClientIpUtil.resolve(request), request.getHeader("User-Agent"))

        // Two tabs can race the insert; the unique constraint settles it, and a
        // lost race is a visit that was already counted.
        runCatching {
            visitRepository.save(
                TournamentVisit(
                    tournamentId = tournamentId,
                    visitorKey = key,
                    day = LocalDate.now(),
                ),
            )
        }
    }

    @Transactional(readOnly = true)
    fun viewsToday(tournamentId: String): Long =
        visitRepository.countByTournamentIdAndDay(tournamentId, LocalDate.now())

    /**
     * Salted SHA-256 of IP + User-Agent — enough to collapse one device without
     * keeping either at rest.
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
}
