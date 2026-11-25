package com.playchess2earn.chess.shared.geo

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.AuthProvider
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.math.BigDecimal

/**
 * Refuses real-money actions from a jurisdiction we do not serve.
 *
 * Reads the decision ambiently from the request on this thread rather than
 * taking a country parameter: `LobbyService` and `MatchmakingService` have no
 * `HttpServletRequest`, and threading one down would change four signatures and
 * their tests. `LobbyController.getGames` already reads `SecurityContextHolder`
 * the same way.
 */
@Component
class GeoGuard(
    private val countryResolver: CountryResolver,
    private val policy: GeoPolicy,
) {
    /**
     * The decision for the request on this thread, memoised on it so several
     * guards in one request cost one lookup.
     *
     * **No bound request means ALLOWED, always.** Schedulers, STOMP handlers and
     * the matchmaking sweeper run off-request — and the sweeper in particular
     * COMPLETES a pairing whose stake was already cleared when the search
     * started. Denying here would strand paired players mid-flow with their
     * money reserved. Do not "harden" this branch.
     */
    fun currentDecision(): GeoDecision {
        val request =
            (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request
                ?: return GeoDecision.ALLOWED

        (request.getAttribute(ATTRIBUTE) as? GeoDecision)?.let { return it }

        val decision =
            if (isTelegramAccount()) {
                GeoDecision.FREE_PLAY_ONLY
            } else {
                policy.decide(countryResolver.countryOf(ClientIpUtil.resolve(request)))
            }

        request.setAttribute(ATTRIBUTE, decision)

        return decision
    }

    /**
     * Refuses a staked action outside a real-money jurisdiction.
     *
     * A free game returns before any lookup happens, so free play costs nothing
     * and keeps working everywhere it is offered at all.
     */
    fun requireStakesAllowed(bet: BigDecimal) {
        if (bet <= BigDecimal.ZERO) return

        requireRealMoneyAllowed()
    }

    /** Refuses deposits and other money-in actions. Withdrawals are NOT gated. */
    fun requireRealMoneyAllowed() {
        val decision = currentDecision()

        if (decision == GeoDecision.ALLOWED) return

        throw CodedApiException(
            HttpStatus.FORBIDDEN,
            if (decision == GeoDecision.FREE_PLAY_ONLY) {
                ApiErrorCode.GEO_FREE_PLAY_ONLY
            } else {
                ApiErrorCode.GEO_BLOCKED
            },
            "Real-money play is not available in your region",
        )
    }

    /**
     * A Telegram account plays free only, wherever it is (EG-848): Telegram
     * sells digital goods for Stars alone. The account has no password and
     * signs in only through the Mini App, so the account is the Mini App.
     */
    private fun isTelegramAccount(): Boolean =
        (SecurityContextHolder.getContext().authentication?.principal as? UserPrincipal)
            ?.user
            ?.provider == AuthProvider.TELEGRAM

    private companion object {
        const val ATTRIBUTE = "pc2e.geo.decision"
    }
}
