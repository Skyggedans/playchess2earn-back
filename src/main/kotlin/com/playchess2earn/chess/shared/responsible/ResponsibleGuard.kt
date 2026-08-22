package com.playchess2earn.chess.shared.responsible

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.reputation.ReputationGuard
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.math.BigDecimal

/**
 * Throws on the limits a stake has to clear: the ones the player set for
 * themselves, and the one their reputation band imposes on them.
 *
 * It carries both because six staking paths call [requireStakeAllowed], and each
 * growing a second call to a second guard is how one of them ends up missing it.
 * Two different decisions, one throw site.
 *
 * The throw site, so every staking path is one call and the mapping from reason
 * to HTTP status lives in one place. Modelled on
 * [com.playchess2earn.chess.shared.geo.GeoGuard], down to the free-action early
 * return and the per-request memo.
 *
 * Statuses are deliberate. **409** for a limit: the refusal is about THIS
 * request, and a smaller amount or a later hour goes through — `crypto` already
 * answers 409 for "an intent for this network is already open". **423** for a
 * break: nothing about the request can fix it, and `LobbyService.requireUnlocked`
 * already answers `LOCKED` for the account-lock case, so the client's "the
 * account is barred" branch carries over unchanged. **403 is deliberately not
 * used** — it belongs to `GEO_BLOCKED` and means "not you, your country".
 */
@Component
class ResponsibleGuard(
    private val responsiblePlayPort: ResponsiblePlayPort,
    private val reputationGuard: ReputationGuard,
) {
    /**
     * Refuses a stake over the player's own cap, past their loss limit, or
     * during a break.
     *
     * A free game returns before any lookup, so casual chess and free puzzles
     * keep working through a timeout — which is exactly what the copy promises.
     *
     * A null [userId] returns too: a transient `User` built from a String
     * principal has no id, and `LobbyService.requireUnlocked` already treats
     * that as unblocked rather than throwing.
     */
    fun requireStakeAllowed(userId: Long?, betUsd: BigDecimal) {
        if (userId == null || betUsd <= BigDecimal.ZERO) return

        // The platform's rule outranks the player's own: a warned account is
        // capped at $10 whatever limit they set themselves, and being told about
        // their own limit first would be the less useful of two true answers.
        reputationGuard.requireStakeAllowed(userId, betUsd)

        responsiblePlayPort.stakeRefusal(userId, betUsd)?.let { throw it.toException() }
    }

    /**
     * Refuses a deposit that would pass a cap, or one made during a break.
     *
     * [alreadyPromisedUsd] is what the caller already has outstanding and
     * uncredited; see [ResponsiblePlayPort.depositRefusal].
     */
    fun requireDepositAllowed(
        userId: Long?,
        amountUsd: BigDecimal,
        alreadyPromisedUsd: BigDecimal = BigDecimal.ZERO,
    ) {
        if (userId == null) return

        responsiblePlayPort
            .depositRefusal(userId, amountUsd, alreadyPromisedUsd)
            ?.let { throw it.toException() }
    }

    /**
     * The standing break, memoised on the request so several guards in one
     * request cost one lookup.
     *
     * Off-request — schedulers, STOMP handlers, the matchmaking sweeper — there
     * is nothing to memoise on and the lookup simply runs, which is correct:
     * unlike geo, a break is a property of the player, not of where the call
     * came from.
     */
    fun currentBreak(userId: Long): ResponsibleBreakSnapshot? {
        val request =
            (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
                ?: return responsiblePlayPort.breakFor(userId)

        (request.getAttribute(ATTRIBUTE) as? Memo)
            ?.takeIf { it.userId == userId }
            ?.let { return it.snapshot }

        val snapshot = responsiblePlayPort.breakFor(userId)

        request.setAttribute(ATTRIBUTE, Memo(userId, snapshot))

        return snapshot
    }

    /** Holds a null snapshot too — "looked up, found nothing" is worth caching. */
    private data class Memo(val userId: Long, val snapshot: ResponsibleBreakSnapshot?)

    private companion object {
        const val ATTRIBUTE = "pc2e.responsible.break"

        fun ResponsibleRefusal.toException(): CodedApiException {
            val status = when (code) {
                ApiErrorCode.RG_TIMEOUT_ACTIVE, ApiErrorCode.RG_SELF_EXCLUDED -> HttpStatus.LOCKED
                else -> HttpStatus.CONFLICT
            }

            return CodedApiException(status, code, message)
        }
    }
}
