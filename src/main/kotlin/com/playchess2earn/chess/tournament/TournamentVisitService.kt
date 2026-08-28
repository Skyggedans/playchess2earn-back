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
 * The privacy trade and the dedup key follow `SponsorAnalyticsService`, whose
 * answers to those questions were already argued out. The write does not: that
 * one saves and catches, which leaves the transaction unable to commit, so here
 * the database does the deduplicating and nothing is thrown to catch.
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

        // Idempotent in the database, so a second open today is a no-op rather
        // than a caught exception: catching one still poisons the persistence
        // context, and the commit then failed the read it was attached to.
        visitRepository.recordVisit(tournamentId, key, LocalDate.now())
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
